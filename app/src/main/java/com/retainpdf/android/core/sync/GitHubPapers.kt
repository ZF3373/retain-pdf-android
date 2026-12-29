package com.retainpdf.android.core.sync

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

internal data class PaperSource(val repository: String, val branch: String, val folder: String) {
    fun normalized(): PaperSource {
        val repo = repository.trim().removePrefix("https://github.com/").trimEnd('/').removeSuffix(".git")
        val ref = branch.trim()
        val path = folder.trim().trim('/')
        if (!repo.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")) || repo.substringAfter('/') in listOf(".", "..")) {
            throw PaperSyncException("请填写 GitHub 仓库名，格式为 owner/repo")
        }
        if (ref.isNotEmpty() && (ref.contains("..") || ref.endsWith('.') || ref.contains("@{") ||
                ref.any { it <= ' ' || it.isISOControl() || it in "~^:?*[\\" } ||
                ref.split('/').any { it.isBlank() || it.startsWith('.') || it.endsWith(".lock") })) {
            throw PaperSyncException("请检查分支名称，留空使用默认分支")
        }
        if (path.isNotEmpty() && (path.any { it.isISOControl() || it == '\\' } ||
                path.split('/').any { it.isBlank() || it == "." || it == ".." })) {
            throw PaperSyncException("请填写仓库内的相对目录")
        }
        return PaperSource(repo, ref, path)
    }
}

internal class PaperSyncException(message: String) : IOException(message)

internal data class PaperReport(val imported: Int, val existing: Int, val failed: Int) {
    val summary get() = "新增 $imported 篇，已有 $existing 篇，失败 $failed 篇"
}

internal interface PaperLibrary {
    fun hasBlob(sha: String): Boolean
    fun add(file: File, filename: String, sha: String): Boolean
}

/** 仅从固定的 GitHub API 读取树和原始 blob。忽略响应里的 URL，远端路径不参与本机文件寻址。 */
internal class GitHubPapers(
    private val cache: File,
    private val api: HttpUrl = "https://api.github.com/".toHttpUrl(),
) {
    init {
        require(api == "https://api.github.com/".toHttpUrl() || (api.scheme == "http" && api.host == "127.0.0.1"))
    }

    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES).build()
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        client.dispatcher.cancelAll()
    }

    private fun checkActive() {
        if (cancelled) throw CancellationException()
    }

    private data class Paper(val filename: String, val sha: String, val bytes: Long)

    fun sync(
        settings: PaperSource, token: String, library: PaperLibrary,
        onListed: (PaperSource) -> Unit = {}, progress: (Int, Int) -> Unit = { _, _ -> },
    ): PaperReport {
        val source = settings.normalized()
        if (token.isBlank() || token.any { it.code !in 33..126 }) throw PaperSyncException("请填写有效的 GitHub 访问令牌")
        val root = api.newBuilder().addPathSegment("repos").addPathSegments(source.repository).build()
        fun <T> get(url: HttpUrl, raw: Boolean = false, read: (ResponseBody) -> T): T {
            checkActive()
            val request = Request.Builder().url(url)
                .header("Authorization", "Bearer $token")
                .header("X-GitHub-Api-Version", "2026-03-10")
                .header("Accept", if (raw) "application/vnd.github.raw+json" else "application/vnd.github+json")
                .header("User-Agent", "RetainPDF-Android").build()
            try {
                return client.newCall(request).execute().use { response ->
                    checkActive()
                    if (!response.isSuccessful) {
                        if (raw && response.code == 404) throw IOException("文件不存在")
                        throw PaperSyncException(when {
                            response.code == 401 -> "令牌无效或已过期，请重新填写"
                            response.code == 429 || response.header("X-RateLimit-Remaining") == "0" ||
                                response.header("Retry-After") != null -> "GitHub 已限流，请稍后重试"
                            response.code == 403 -> "无权读取仓库，请检查 Contents 只读权限和组织授权"
                            response.code == 404 -> "未找到仓库或分支，请检查名称和访问权限"
                            response.code == 409 -> "仓库尚无提交"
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
        fun json(url: HttpUrl): JSONObject = get(url) { body ->
            val limit = 8L * 1024 * 1024
            val stream = body.source()
            if (body.contentLength() > limit || stream.request(limit + 1)) {
                throw PaperSyncException("文件列表过大，请缩小同步目录")
            }
            checkActive()
            JSONObject(stream.readUtf8())
        }
        fun tree(ref: String, recursive: Boolean): List<JSONObject> {
            val url = root.newBuilder().addPathSegments("git/trees").addPathSegment(ref)
            if (recursive) url.addQueryParameter("recursive", "1")
            val response = json(url.build())
            if (response.getBoolean("truncated")) throw PaperSyncException("GitHub 截断了文件列表，请缩小同步目录")
            val rows = response.getJSONArray("tree")
            return List(rows.length()) { rows.getJSONObject(it) }
        }

        fun JSONObject.objectId(): String = getString("sha").also {
            if (!it.matches(Regex("[0-9a-f]{40}"))) throw PaperSyncException("GitHub 返回的文件编号无效")
        }
        var ref = source.branch.ifEmpty { json(root).getString("default_branch") }
        if (ref.isBlank() || ref == "." || ref == "..") throw PaperSyncException("找不到默认分支")
        for (name in source.folder.split('/').filter { it.isNotEmpty() }) {
            val entry = tree(ref, false).firstOrNull { it.getString("type") == "tree" && it.getString("path") == name }
                ?: throw PaperSyncException("找不到指定目录，请检查路径和大小写")
            ref = entry.objectId()
        }
        val papers = tree(ref, true).mapNotNull { item ->
            val path = item.getString("path")
            if (!path.endsWith(".pdf", true) || item.getString("type") != "blob" ||
                item.getString("mode") !in listOf("100644", "100755")) return@mapNotNull null
            Paper(path.substringAfterLast('/').dropLast(4) + ".pdf", item.objectId(), item.getLong("size"))
        }
        checkActive()
        onListed(source)
        var imported = 0
        var existing = 0
        var failed = 0
        for ((index, paper) in papers.withIndex()) {
            checkActive()
            progress(index + 1, papers.size)
            if (library.hasBlob(paper.sha)) {
                existing++
                continue
            }
            if (paper.bytes !in 5L..100L * 1024 * 1024) {
                failed++
                continue
            }
            val tmp = File.createTempFile("github-paper-", ".pdf", cache)
            try {
                val url = root.newBuilder().addPathSegments("git/blobs").addPathSegment(paper.sha).build()
                val valid = get(url, raw = true) { body ->
                    val digest = MessageDigest.getInstance("SHA-1")
                    digest.update("blob ${paper.bytes}\u0000".toByteArray())
                    var received = 0L
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    tmp.outputStream().use { output ->
                        while (true) {
                            checkActive()
                            val size = input.read(buffer)
                            if (size < 0) break
                            received += size
                            if (received > paper.bytes) return@get false
                            digest.update(buffer, 0, size)
                            output.write(buffer, 0, size)
                        }
                    }
                    received == paper.bytes && digest.digest().joinToString("") { "%02x".format(it) } == paper.sha
                }
                checkActive()
                // Git LFS 指针、错误页、截断或不可读的文件均不能加入书库。
                if (!valid || !tmp.inputStream().use { it.buffered().readBytesPrefixIsPdf() }) failed++
                else if (library.add(tmp, paper.filename, paper.sha)) imported++ else existing++
            } catch (e: CancellationException) {
                throw e
            } catch (e: PaperSyncException) {
                throw e
            } catch (_: Exception) {
                checkActive()
                failed++
            } finally {
                tmp.delete()
            }
        }
        checkActive()
        return PaperReport(imported, existing, failed)
    }

    private fun java.io.BufferedInputStream.readBytesPrefixIsPdf(): Boolean =
        "%PDF-".all { read() == it.code }
}
