package com.retainpdf.android.core.sync

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

internal const val GITHUB_BLOB_LIMIT = 100L * 1024 * 1024
internal val githubEndpoint = "https://api.github.com/".toHttpUrl()

internal fun JSONObject.objectId(): String = getString("sha").also {
    if (!it.matches(Regex("[0-9a-f]{40}"))) throw PaperSyncException("GitHub 返回的文件编号无效")
}

internal fun gitBlobDigest(size: Long): MessageDigest = MessageDigest.getInstance("SHA-1").apply {
    update("blob $size\u0000".toByteArray())
}

internal fun MessageDigest.hexDigest(): String = digest().joinToString("") { "%02x".format(it) }

/** 不跟随重定向，也不使用响应中的 URL。回环地址只供本机测试注入。 */
internal class GitHubApi(private val api: HttpUrl = githubEndpoint) {
    init {
        require(api == githubEndpoint || (api.scheme == "http" && api.host == "127.0.0.1"))
    }

    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).callTimeout(5, TimeUnit.MINUTES).build()
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        client.dispatcher.cancelAll()
    }

    fun checkActive() {
        if (cancelled) throw CancellationException()
    }

    inner class Repo(source: PaperSource, private val token: String, private val writable: Boolean = false) {
        init {
            if (token.isBlank() || token.any { it.code !in 33..126 }) throw PaperSyncException("请填写有效的 GitHub 访问令牌")
        }
        val root = api.newBuilder().addPathSegment("repos").addPathSegments(source.normalized().repository).build()

        private fun <T> request(
            url: HttpUrl, method: String = "GET", body: RequestBody? = null,
            raw: Boolean = false, read: (ResponseBody) -> T,
        ): T {
            checkActive()
            require(url.scheme == root.scheme && url.host == root.host && url.port == root.port)
            require(writable || method == "GET")
            val request = Request.Builder().url(url).method(method, body)
                .header("Authorization", "Bearer $token")
                .header("X-GitHub-Api-Version", "2026-03-10")
                .header("Accept", if (raw) "application/vnd.github.raw+json" else "application/vnd.github+json")
                .header("User-Agent", "RetainPDF-Android").build()
            try {
                return client.newCall(request).execute().use { response ->
                    checkActive()
                    if (!response.isSuccessful) {
                        if (raw && response.code == 404 && !writable) throw IOException("文件不存在")
                        throw PaperSyncException(when {
                            response.code == 401 -> "令牌无效或已过期，请重新填写"
                            response.code == 429 || response.header("X-RateLimit-Remaining") == "0" ||
                                response.header("Retry-After") != null -> "GitHub 已限流，请稍后重试"
                            response.code == 403 -> if (writable) "请检查 Contents 读写权限、分支保护和组织授权"
                                else "无权读取仓库，请检查 Contents 只读权限和组织授权"
                            response.code == 404 -> "未找到仓库、分支或文件，请检查名称和访问权限"
                            response.code == 409 && method == "GET" -> "仓库尚无提交，请先创建 README"
                            response.code == 409 || response.code == 422 -> "写入冲突或分支受保护，请检查分支后重新同步"
                            response.code == 413 -> "同步文件过大，GitHub 无法接收"
                            else -> "GitHub 请求失败（HTTP ${response.code}）"
                        })
                    }
                    read(checkNotNull(response.body))
                }
            } catch (e: IOException) {
                checkActive()
                throw e
            }
        }

        fun json(url: HttpUrl = root, method: String = "GET", data: RequestBody? = null): JSONObject =
            request(url, method, data) { body ->
                val limit = 8L * 1024 * 1024
                val stream = body.source()
                if (body.contentLength() > limit || stream.request(limit + 1)) {
                    throw PaperSyncException("文件列表过大，请缩小同步目录")
                }
                checkActive()
                try {
                    JSONObject(stream.readUtf8())
                } catch (_: org.json.JSONException) {
                    throw PaperSyncException("GitHub 返回的数据无法识别")
                }
            }

        fun tree(ref: String, recursive: Boolean): List<JSONObject> {
            val url = root.newBuilder().addPathSegments("git/trees").addPathSegment(ref)
            if (recursive) url.addQueryParameter("recursive", "1")
            val response = json(url.build())
            if (response.getBoolean("truncated")) throw PaperSyncException("GitHub 截断了文件列表，请缩小同步目录")
            val rows = response.getJSONArray("tree")
            return List(rows.length()) { rows.getJSONObject(it) }
        }

        fun download(sha: String, bytes: Long, output: OutputStream): Boolean {
            val url = root.newBuilder().addPathSegments("git/blobs").addPathSegment(sha).build()
            return request(url, raw = true) { body ->
                val digest = gitBlobDigest(bytes)
                var received = 0L
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    received += size
                    if (received > bytes) return@request false
                    digest.update(buffer, 0, size)
                    output.write(buffer, 0, size)
                }
                received == bytes && digest.hexDigest() == sha
            }
        }
    }
}
