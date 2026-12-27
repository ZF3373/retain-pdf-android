package com.retainpdf.android.core.sync

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class WebDavConfig(val url: String, val username: String, val password: String)

/**
 * WebDAV 后端:GET / HEAD / PUT / MKCOL / MOVE / DELETE + PROPFIND Depth:1。
 * 与电脑版 webdav.rs 一致:改动记录段先 PUT 临时名再 MOVE;坚果云会拒绝点开头的
 * 隐藏文件名,遇到就改用不带点的临时名重试,再不行退回直接 PUT(本后端此后不再试 MOVE)。
 * 包整个下载到缓存,断点续传(Range),下了一半的部分跨轮保留;这一轮下不下来的不再反复试。
 */
class WebDavBackend private constructor(
    config: WebDavConfig,
    cacheRoot: File,
    private val client: OkHttpClient,
    private val retries: Int,
) : SyncBackend {
    private val base: String = config.url.trim().trimEnd('/') + "/"
    private val username = config.username
    private val password = config.password
    private val cacheDir = File(cacheRoot, "webdav-cache-${FolderBackend.randomHex16()}")
    private val partialDir = File(cacheRoot, "webdav-partial")
    private val cache = HashMap<String, File>()
    private val failed = HashSet<String>()
    private val made = HashSet<String>()
    private var hideTemps = true
    private var directWrite = false

    override fun describe(): String = base

    private fun url(path: String): String =
        base + path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun requestBuilder(method: String, url: String): Request.Builder {
        val builder = Request.Builder().url(url).method(method, null)
        if (username.isNotEmpty()) {
            builder.header("Authorization", okhttp3.Credentials.basic(username, password))
        }
        return builder
    }

    private fun send(request: Request, action: String): okhttp3.Response {
        var attempt = 0
        while (true) {
            try {
                return client.newCall(request).execute()
            } catch (e: IOException) {
                if (attempt < retries) {
                    attempt += 1
                    Thread.sleep(500L * attempt)
                } else {
                    throw IOException("连不上 WebDAV 服务($action ${request.url})", e)
                }
            }
        }
    }

    private fun statusError(status: Int, action: String, url: String): IOException {
        val reason = when (status) {
            401 -> "WebDAV 账号或密码不对"
            403 -> "没有权限访问这个 WebDAV 目录"
            405 -> "WebDAV 服务不允许这个操作"
            409 -> "WebDAV 上的上级目录不存在"
            423 -> "WebDAV 上的文件被锁住了"
            507 -> "WebDAV 空间不足"
            else -> "WebDAV 返回 $status"
        }
        return IOException("$reason($action $url)")
    }

    private fun ensureDirs(path: String) {
        val dirs = mutableListOf("")
        val parts = path.split('/')
        for (index in 1 until parts.size) dirs += parts.subList(0, index).joinToString("/") + "/"
        for (dir in dirs) {
            if (dir in made) continue
            val target = url(dir)
            send(requestBuilder("MKCOL", target).build(), "MKCOL").use { response ->
                val status = response.code
                if (!(status in 200..299 || status == 405 || status in 300..399)) {
                    throw statusError(status, "MKCOL", target)
                }
            }
            made += dir
        }
    }

    private fun put(url: String, body: okhttp3.RequestBody) {
        send(Request.Builder().url(url).put(body).also { authorize(it) }.build(), "PUT").use { response ->
            if (response.code !in 200..299) throw statusError(response.code, "PUT", url)
        }
    }

    private fun authorize(builder: Request.Builder) {
        if (username.isNotEmpty()) {
            builder.header("Authorization", okhttp3.Credentials.basic(username, password))
        }
    }

    private fun delete(url: String) {
        send(requestBuilder("DELETE", url).build(), "DELETE").use { response ->
            if (!(response.code in 200..299 || response.code == 404)) {
                throw statusError(response.code, "DELETE", url)
            }
        }
    }

    override fun read(path: String): Fetched {
        val target = url(path)
        send(requestBuilder("GET", target).build(), "GET").use { response ->
            return when {
                response.code == 404 -> Fetched.Missing
                response.code in 200..299 -> Fetched.Bytes(response.body?.bytes() ?: ByteArray(0))
                else -> throw statusError(response.code, "GET", target)
            }
        }
    }

    override fun exists(path: String): Boolean {
        val target = url(path)
        send(requestBuilder("HEAD", target).build(), "HEAD").use { response ->
            return when {
                response.code == 404 -> false
                response.code in 200..299 -> true
                else -> throw statusError(response.code, "HEAD", target)
            }
        }
    }

    override fun writeAtomic(path: String, bytes: ByteArray) {
        ensureDirs(path)
        val target = url(path)
        if (directWrite) {
            put(target, bytes.toRequestBody("application/octet-stream".toMediaType()))
            return
        }
        val dir = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val body = bytes.toRequestBody("application/octet-stream".toMediaType())
        while (true) {
            val prefix = if (hideTemps) "." else ""
            val tempName = "$prefix$name.tmp-${FolderBackend.randomHex16()}"
            val tempPath = if (dir.isEmpty()) tempName else "$dir/$tempName"
            val temp = url(tempPath)
            val putStatus = send(
                Request.Builder().url(temp).put(body).also { authorize(it) }.build(),
                "PUT",
            ).use { it.code }
            val moved = when {
                putStatus == 409 -> false
                putStatus !in 200..299 -> throw statusError(putStatus, "PUT", temp)
                else -> send(
                    requestBuilder("MOVE", temp)
                        .header("Destination", target)
                        .header("Overwrite", "T")
                        .build(),
                    "MOVE",
                ).use { response ->
                    when {
                        response.code in 200..299 -> true
                        response.code == 409 -> false
                        else -> throw statusError(response.code, "MOVE", temp)
                    }
                }
            }
            if (moved) return
            runCatching { delete(temp) }
            if (hideTemps) {
                hideTemps = false
                continue
            }
            directWrite = true
            put(target, body)
            return
        }
    }

    override fun writeProbe(path: String, bytes: ByteArray) {
        val target = url(path)
        fun probeRequest() = Request.Builder().url(target).put(bytes.toRequestBody()).also { authorize(it) }.build()
        var response = send(probeRequest(), "PUT")
        if (response.code == 409) {
            response.close()
            ensureDirs(path)
            response = send(probeRequest(), "PUT")
        }
        response.use {
            if (it.code !in 200..299) throw statusError(it.code, "PUT", target)
        }
    }

    override fun upload(path: String, source: File) {
        ensureDirs(path)
        val target = url(path)
        var last: Exception? = null
        for (attempt in 0 until 3) {
            if (attempt > 0) Thread.sleep(2000L * attempt)
            try {
                val body = object : okhttp3.RequestBody() {
                    override fun contentType() = "application/octet-stream".toMediaType()
                    override fun contentLength() = source.length()
                    override fun writeTo(sink: okio.BufferedSink) {
                        source.inputStream().use { input ->
                            val buffer = ByteArray(1 shl 20)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                sink.write(buffer, 0, read)
                            }
                        }
                    }
                }
                put(target, body)
                return
            } catch (e: Exception) {
                last = e
            }
        }
        throw IOException("上传 $target 失败(已重试)", last)
    }

    override fun list(dir: String): List<String> {
        val trimmed = dir.trimEnd('/') + "/"
        val target = url(trimmed)
        val body = """<?xml version="1.0" encoding="utf-8"?><propfind xmlns="DAV:"><prop><resourcetype/></prop></propfind>"""
            .toRequestBody("application/xml".toMediaType())
        val request = requestBuilder("PROPFIND", target)
            .method("PROPFIND", body)
            .header("Depth", "1")
            .header("Content-Type", "application/xml")
            .build()
        send(request, "PROPFIND").use { response ->
            when {
                response.code == 404 -> return emptyList()
                response.code in 200..299 -> {}
                else -> throw statusError(response.code, "PROPFIND", target)
            }
            val xml = response.body?.string() ?: ""
            val own = percentDecode(URI(target).path.trimEnd('/'))
            val out = mutableListOf<String>()
            for (href in hrefs(xml)) {
                val path = try {
                    URI(href).path ?: href
                } catch (e: Exception) {
                    href
                }
                val decoded = percentDecode(path.trimEnd('/'))
                if (decoded == own || decoded.isEmpty()) continue
                val name = decoded.substringAfterLast('/')
                if (name.isNotEmpty()) out += name
            }
            return out
        }
    }

    override fun localCopy(path: String): File? {
        cache[path]?.let { return it }
        if (path in failed) return null
        val target = url(path)
        partialDir.mkdirs()
        cacheDir.mkdirs()
        val partial = File(partialDir, path.replace('/', '_'))
        var complete = false
        for (attempt in 0 until 4) {
            if (attempt > 0) Thread.sleep(2000L * attempt)
            try {
                when (downloadResuming(target, partial)) {
                    Download.COMPLETE -> {
                        complete = true
                        break
                    }
                    Download.MISSING -> {
                        partial.delete()
                        return null
                    }
                    Download.INCOMPLETE -> {}
                }
            } catch (e: Exception) {
            }
        }
        if (!complete) {
            failed += path
            return null
        }
        val local = File(cacheDir, path.replace('/', '_'))
        if (!partial.renameTo(local)) {
            partial.copyTo(local, overwrite = true)
            partial.delete()
        }
        cache[path] = local
        return local
    }

    private enum class Download { COMPLETE, INCOMPLETE, MISSING }

    private fun downloadResuming(url: String, partial: File): Download {
        val have = if (partial.exists()) partial.length() else 0
        val builder = requestBuilder("GET", url)
        if (have > 0) builder.header("Range", "bytes=$have-")
        send(builder.build(), "GET").use { response ->
            val status = response.code
            val append: Boolean
            when {
                status == 404 -> return Download.MISSING
                status == 206 -> append = true
                status == 416 -> return Download.COMPLETE
                status in 200..299 -> append = false
                else -> throw statusError(status, "GET", url)
            }
            val total: Long? = if (status == 206) {
                response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
            } else {
                response.body?.contentLength()?.takeIf { it >= 0 }
            }
            val body = response.body ?: throw IOException("empty body")
            if (append) {
                java.io.FileOutputStream(partial, true).use { output -> body.byteStream().copyTo(output) }
            } else {
                java.io.FileOutputStream(partial, false).use { output -> body.byteStream().copyTo(output) }
            }
            val got = partial.length()
            return if (total == null || got >= total) Download.COMPLETE else Download.INCOMPLETE
        }
    }

    override fun remove(path: String) = delete(url(path))

    override fun endCycle() {
        cache.clear()
        failed.clear()
        cacheDir.deleteRecursively()
        partialDir.delete()
    }

    companion object {
        fun create(config: WebDavConfig, cacheRoot: File): WebDavBackend {
            val client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.MINUTES)
                .writeTimeout(30, TimeUnit.MINUTES)
                .callTimeout(30, TimeUnit.MINUTES)
                .build()
            return WebDavBackend(config, cacheRoot, client, 3)
        }

        fun forProbe(config: WebDavConfig, cacheRoot: File): WebDavBackend {
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
            return WebDavBackend(config, cacheRoot, client, 0)
        }

        /** PROPFIND 回复里所有 <…:href> 的内容(不管命名空间前缀)。 */
        fun hrefs(xml: String): List<String> {
            val out = mutableListOf<String>()
            val regex = Regex("<(?:[A-Za-z0-9_]+:)?href\\s*>(.*?)</(?:[A-Za-z0-9_]+:)?href\\s*>", RegexOption.DOT_MATCHES_ALL)
            for (match in regex.findAll(xml)) {
                out += match.groupValues[1].trim().replace("&amp;", "&")
            }
            return out
        }

        fun percentDecode(text: String): String = try {
            URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
        } catch (e: Exception) {
            text
        }
    }
}
