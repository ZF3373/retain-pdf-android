package com.retainpdf.android.core.sync

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val GITHUB_SYNC_FOLDER = "RetainPDF-Sync"

internal fun PaperSource.syncTarget(): PaperSource {
    val target = normalized()
    val folder = target.folder.ifEmpty { GITHUB_SYNC_FOLDER }
    if (folder.split('/').any { it.equals(".git", true) || it.equals(".github", true) }) {
        throw PaperSyncException("请选择专用的书库同步目录")
    }
    return target.copy(folder = folder)
}

/** 每轮固定一份分支快照。逐文件提交成功后才返回，让引擎按原有顺序确认包、段和本地进度。 */
internal class GitHubBackend(
    settings: PaperSource, token: String, private val workDir: File, api: HttpUrl = githubEndpoint,
) : SyncBackend {
    private val target = settings.syncTarget()
    private val repo = GitHubApi(api).Repo(target, token, writable = true)
    private data class Blob(val sha: String, val size: Long)
    private var branch = ""
    private var snapshot: MutableMap<String, Blob>? = null
    private val copies = mutableMapOf<String, File>()
    private var lastWrite: Long? = null

    override fun describe() = "GitHub 书库"

    private fun files(): MutableMap<String, Blob> = snapshot ?: loadTree().also { snapshot = it }

    private fun loadTree(): MutableMap<String, Blob> {
        val metadata = repo.json()
        if (!metadata.optBoolean("private", false)) throw PaperSyncException("书库同步只能使用 GitHub 私有仓库")
        branch = target.branch.ifEmpty { metadata.optString("default_branch", "") }
        if (branch.isBlank() || branch == "." || branch == "..") throw PaperSyncException("找不到默认分支，请先创建 README")
        val url = repo.root.newBuilder().addPathSegment("branches").addPathSegment(branch).build()
        val head = repo.json(url)
        if (head.getString("name") != branch) throw PaperSyncException("分支名称已变更，请检查同步位置")
        var ref = head.getJSONObject("commit").getJSONObject("commit").getJSONObject("tree").objectId()
        for (name in target.folder.split('/')) {
            val entry = repo.tree(ref, false).firstOrNull { it.getString("path") == name } ?: return mutableMapOf()
            if (entry.getString("type") != "tree") throw PaperSyncException("同步目录被同名文件占用")
            ref = entry.objectId()
        }
        val result = mutableMapOf<String, Blob>()
        for (entry in repo.tree(ref, true)) {
            if (entry.getString("type") == "tree") continue
            if (entry.getString("type") != "blob" || entry.getString("mode") !in listOf("100644", "100755")) {
                throw PaperSyncException("同步目录含链接或子模块，请使用专用目录")
            }
            val path = entry.getString("path")
            result[path] = Blob(entry.objectId(), entry.getLong("size"))
        }
        if (result.isNotEmpty() && "format.json" !in result) {
            throw PaperSyncException("所选目录已有其它文件，请使用空目录或已有的 RetainPDF 同步目录")
        }
        return result
    }

    override fun list(dir: String): List<String> {
        val prefix = if (dir.isEmpty()) "" else "$dir/"
        return files().keys.filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix).substringBefore('/') }.distinct()
    }

    override fun exists(path: String) = path in files()

    private fun download(blob: Blob, output: OutputStream) {
        if (blob.size !in 0..GITHUB_BLOB_LIMIT) throw PaperSyncException("GitHub 单个同步文件不能超过 100 MiB")
        if (!repo.download(blob.sha, blob.size, output)) throw PaperSyncException("GitHub 文件校验失败，请重新同步")
    }

    override fun read(path: String): Fetched {
        val blob = files()[path] ?: return Fetched.Missing
        if (blob.size !in 0..METADATA_LIMIT) throw PaperSyncException("同步记录过大，无法在本机读取")
        val bytes = ByteArrayOutputStream(blob.size.toInt())
        download(blob, bytes)
        return Fetched.Bytes(bytes.toByteArray())
    }

    override fun localCopy(path: String): File? {
        val blob = files()[path] ?: return null
        copies[blob.sha]?.let { return it }
        workDir.mkdirs()
        val temp = File.createTempFile("github-", ".pack", workDir)
        try {
            temp.outputStream().use { download(blob, it) }
            copies[blob.sha] = temp
            return temp
        } finally {
            if (copies[blob.sha] == null) temp.delete()
        }
    }

    private fun contents(path: String): HttpUrl {
        require(path == "format.json" || DEVICE_FILE.matches(path)) { "无效的书库同步路径" }
        return repo.root.newBuilder().addPathSegment("contents").addPathSegments(target.folder).addPathSegments(path).build()
    }

    private fun write(url: HttpUrl, method: String, body: RequestBody): JSONObject {
        // GitHub 建议连续写操作间隔至少一秒。
        lastWrite?.let {
            val wait = 1000L - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - it)
            if (wait > 0) Thread.sleep(wait)
        }
        lastWrite = System.nanoTime()
        return repo.json(url, method, body)
    }

    /** 只创建不挂到分支的测试对象。探针可回读，测试不会在书库提交历史里留下文件。 */
    override fun writeProbe(path: String, bytes: ByteArray) {
        require(PROBE.matches(path))
        // 测试和保存配置都先核对已有书库，不在验证期间初始化或迁移目录。
        try {
            readSyncFormat()
        } catch (e: SyncFormatException) {
            throw PaperSyncException(e.message.orEmpty())
        }
        val body = JSONObject().put("content", Base64.getEncoder().encodeToString(bytes)).put("encoding", "base64")
        val url = repo.root.newBuilder().addPathSegments("git/blobs").build()
        val sha = write(url, "POST", body.toString().toRequestBody(JSON)).objectId()
        files()[path] = Blob(sha, bytes.size.toLong())
    }

    override fun writeAtomic(path: String, bytes: ByteArray) {
        if (bytes.size > METADATA_LIMIT) throw PaperSyncException("同步记录过大，无法写入 GitHub")
        put(path, bytes.size.toLong()) { bytes.inputStream() }
    }

    override fun upload(path: String, source: File) = put(path, source.length()) { source.inputStream() }

    private fun put(path: String, size: Long, open: () -> InputStream) {
        val url = contents(path)
        if (size !in 0..GITHUB_BLOB_LIMIT) throw PaperSyncException("GitHub 单个同步文件不能超过 100 MiB")
        val entries = files()
        val fields = JSONObject().put("message", "RetainPDF sync").put("branch", branch)
        entries[path]?.let { fields.put("sha", it.sha) }
        val body = BlobRequest(fields, size, open)
        val sha = write(url, "PUT", body).getJSONObject("content").objectId()
        if (sha != body.sentId) throw PaperSyncException("GitHub 上传校验失败，请重新同步")
        entries[path] = Blob(sha, size)
    }

    override fun remove(path: String) {
        if (PROBE.matches(path)) {
            files().remove(path)
            return
        }
        require(path.contains("/packs/") || path.contains("/changes/")) { "只能移除已整理的同步文件" }
        val url = contents(path)
        val blob = files()[path] ?: return
        val body = JSONObject().put("message", "RetainPDF cleanup").put("branch", branch).put("sha", blob.sha)
        write(url, "DELETE", body.toString().toRequestBody(JSON))
        files().remove(path)
    }

    override fun endCycle() {
        copies.values.forEach { it.delete() }
        copies.clear()
        snapshot = null
    }

    /** 使用固定长度的流式 Base64，避免把整个 pack 和编码结果同时放在 Android 堆里。 */
    private class BlobRequest(fields: JSONObject, val size: Long, val open: () -> InputStream) : RequestBody() {
        private val prefix = (fields.toString().dropLast(1) + ",\"content\":\"").encodeToByteArray()
        var sentId: String? = null
            private set

        override fun contentType() = JSON
        override fun contentLength() = prefix.size + (size + 2) / 3 * 4 + 2
        override fun writeTo(sink: BufferedSink) {
            sink.write(prefix)
            val digest = gitBlobDigest(size)
            val destination = object : OutputStream() {
                override fun write(b: Int) { sink.writeByte(b) }
                override fun write(b: ByteArray, off: Int, len: Int) { sink.write(b, off, len) }
            }
            Base64.getEncoder().wrap(destination).use { encoder ->
                DigestInputStream(open(), digest).use {
                    if (it.copyTo(encoder, 64 * 1024) != size) throw PaperSyncException("文件在上传时发生变化")
                }
            }
            sink.writeUtf8("\"}")
            sentId = digest.hexDigest()
        }
    }

    private companion object {
        const val METADATA_LIMIT = 16L * 1024 * 1024
        val JSON = "application/json; charset=utf-8".toMediaType()
        val PROBE = Regex("""\.probe-[0-9a-f]{16}""")
        val DEVICE_FILE = Regex("""devices/[0-9a-f]{16}/(device\.json|state\.json|changes/[0-9]{8,}\.jsonl|packs/[0-9]{8,}\.pack)""")
    }
}
