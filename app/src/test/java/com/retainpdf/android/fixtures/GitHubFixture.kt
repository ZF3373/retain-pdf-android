package com.retainpdf.android.fixtures

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 本机模拟仓库。按路径、分支、旧对象号检查 Contents 写入，读取只能按 Git 对象号寻址。 */
class GitHubFixture(val token: String = UUID.randomUUID().toString()) : Closeable {
    val files = ConcurrentHashMap<String, ByteArray>()
    val branch = "books/tablet"
    val repository = "sample/library"
    var privateRepo = true
    var denyWrite = false
    var truncated = false
    var corrupt: String? = null
    var conflictSuffix: String? = null
    var commits = 0
    var downloads = 0
    private val directories = mutableMapOf<String, String>()
    private val probes = mutableMapOf<String, ByteArray>()
    private val server = MockWebServer()
    val requests get() = server.requestCount

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                try { respond(request) } catch (_: Exception) { MockResponse().setResponseCode(400) }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val api = "http://127.0.0.1:${server.port}/".toHttpUrl()
    override fun close() = server.shutdown()

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-1")
        .digest("blob ${bytes.size}\u0000".encodeToByteArray() + bytes).joinToString("") { "%02x".format(it) }

    private fun treeId(dir: String) = hash(dir.encodeToByteArray()).also { directories[it] = dir }

    private fun tree(dir: String, recursive: Boolean): JSONObject {
        val rows = JSONArray()
        val seen = mutableSetOf<String>()
        for ((full, data) in files) {
            if (!full.startsWith(dir)) continue
            val relative = full.removePrefix(dir)
            val name = if (recursive) relative else relative.substringBefore('/')
            if (!seen.add(name)) continue
            val entry = JSONObject().put("path", name)
            if (name != relative) {
                entry.put("type", "tree").put("mode", "040000").put("sha", treeId("$dir$name/"))
            } else {
                entry.put("type", "blob").put("mode", "100644").put("sha", hash(data)).put("size", data.size)
            }
            rows.put(entry)
        }
        return JSONObject().put("tree", rows).put("truncated", truncated)
    }

    @Synchronized private fun respond(req: RecordedRequest): MockResponse {
        fun error(code: Int) = MockResponse().setResponseCode(code)
        fun json(data: JSONObject) = MockResponse().setBody(data.toString())
        val url = req.requestUrl!!
        val path = url.pathSegments.joinToString("/")
        val root = "repos/$repository"
        if (req.getHeader("Authorization") != "Bearer $token") return error(401)
        if (req.method == "GET") {
            return when {
                path == root -> json(JSONObject().put("private", privateRepo).put("default_branch", branch))
                path == "$root/branches/$branch" -> json(JSONObject(
                    """{"name":"$branch","commit":{"commit":{"tree":{"sha":"${treeId("")}"}}}}"""))
                path.startsWith("$root/git/trees/") -> {
                    val dir = directories[path.substringAfterLast('/')] ?: return error(404)
                    json(tree(dir, url.queryParameter("recursive") != null))
                }
                path.startsWith("$root/git/blobs/") -> {
                    if (req.getHeader("Accept") != "application/vnd.github.raw+json") return error(400)
                    val sha = path.substringAfterLast('/')
                    val data = probes[sha] ?: files.values.firstOrNull { hash(it) == sha } ?: return error(404)
                    downloads++
                    val bytes = if (corrupt != null && files[corrupt] === data) ByteArray(data.size) else data
                    MockResponse().setBody(Buffer().write(bytes))
                }
                else -> error(404)
            }
        }
        if (denyWrite) return error(403)
        val fields = JSONObject(req.body.readUtf8())
        fun decode() = Base64.getDecoder().decode(fields.getString("content"))
        if (req.method == "POST" && path == "$root/git/blobs") {
            val bytes = decode()
            probes[hash(bytes)] = bytes
            return json(JSONObject().put("sha", hash(bytes))).setResponseCode(201)
        }
        if (!path.startsWith("$root/contents/") || fields.getString("branch") != branch) return error(404)
        val name = path.removePrefix("$root/contents/")
        val current = files[name]?.let { hash(it) }
        if (current != (if (fields.has("sha")) fields.getString("sha") else null) ||
            conflictSuffix?.let { name.endsWith(it) } == true) return error(409)
        when (req.method) {
            "DELETE" -> {
                if (files.remove(name) == null) return error(404)
                commits++
                return json(JSONObject().put("content", JSONObject.NULL))
            }
            "PUT" -> {
                val data = decode()
                files[name] = data
                commits++
                return json(JSONObject().put("content", JSONObject().put("sha", hash(data))))
                    .setResponseCode(if (current == null) 201 else 200)
            }
            else -> return error(405)
        }
    }
}
