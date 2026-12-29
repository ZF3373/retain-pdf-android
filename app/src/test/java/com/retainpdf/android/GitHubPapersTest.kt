package com.retainpdf.android

import com.retainpdf.android.core.sync.GitHubPapers
import com.retainpdf.android.core.sync.PaperLibrary
import com.retainpdf.android.core.sync.PaperReport
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.core.sync.PaperSyncException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class GitHubPapersTest {
    private val cache = Files.createTempDirectory("papers").toFile()
    private val server = MockWebServer()
    private val source = PaperSource("org/papers", "main", "")
    private val credential = UUID.randomUUID().toString()
    private lateinit var client: GitHubPapers
    private val pdf = "%PDF-1.7 test"
    private val books = mutableMapOf<String, String>()
    private val library = object : PaperLibrary {
        override fun hasBlob(sha: String) = sha in books
        override fun add(file: File, filename: String, sha: String): Boolean {
            check(file.parentFile == cache && file.readText() == pdf)
            return books.put(sha, filename) == null
        }
    }

    @Before fun start() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        client = GitHubPapers(cache, "http://127.0.0.1:${server.port}/".toHttpUrl())
    }

    @After fun finish() {
        server.shutdown()
        assertTrue(cache.delete())
    }

    private fun id(body: String): String {
        val bytes = body.encodeToByteArray()
        val git = "blob ${bytes.size}\u0000".encodeToByteArray() + bytes
        return MessageDigest.getInstance("SHA-1").digest(git).joinToString("") { "%02x".format(it) }
    }

    private fun blob(path: String, body: String = pdf) = JSONObject()
        .put("path", path).put("type", "blob").put("mode", "100644").put("sha", id(body))
        .put("size", body.encodeToByteArray().size).put("url", "https://example.invalid/ignored")

    private fun tree(vararg entries: JSONObject, truncated: Boolean = false) {
        val response = JSONObject().put("tree", JSONArray(entries.toList())).put("truncated", truncated)
        server.enqueue(MockResponse().setBody(response.toString()))
    }

    private fun request(path: String, raw: Boolean = false) {
        val req = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("GET", req.method)
        assertEquals("/repos/org/papers$path", req.path)
        assertTrue(req.getHeader("Authorization") == "Bearer $credential")
        assertEquals(if (raw) "application/vnd.github.raw+json" else "application/vnd.github+json", req.getHeader("Accept"))
    }

    @Test fun defaultBranchNestedDirectoryAndRecursivePdfsOnly() {
        val directory = "a".repeat(40)
        server.enqueue(MockResponse().setBody("""{"default_branch":"papers/2026"}"""))
        tree(JSONObject().put("type", "tree").put("path", "文章").put("sha", directory))
        tree(blob("topic/文章.PDF"), blob("text.txt"), blob("link.pdf").put("mode", "120000"),
            blob("module.pdf").put("type", "commit"), blob("sub/renamed.pdf"))
        server.enqueue(MockResponse().setBody(pdf))
        val config = PaperSource(" https://github.com/org/papers.git/ ", " ", " /文章/ ")
        val steps = mutableListOf<Pair<Int, Int>>()
        val result = client.sync(config, credential, library, {
            assertEquals(PaperSource("org/papers", "", "文章"), it)
        }) { current, total -> steps += current to total }
        assertEquals(PaperReport(1, 1, 0), result)
        assertEquals("文章.pdf", books.values.single())
        assertEquals(listOf(1 to 2, 2 to 2), steps)
        request("")
        request("/git/trees/papers%2F2026")
        request("/git/trees/$directory?recursive=1")
        request("/git/blobs/${id(pdf)}", raw = true)
        tree(blob("again.pdf"))
        assertEquals(PaperReport(0, 1, 0), client.sync(source, credential, library))
        request("/git/trees/main?recursive=1")
        assertEquals(5, server.requestCount)
    }

    @Test fun invalidSourcesCredentialsAndAlternateHostsMakeNoRequests() {
        for (bad in listOf(source.copy(repository = "org/.."), source.copy(repository = "https://example.org/org/project"),
            source.copy(branch = "../main"), source.copy(folder = "a/../b"), source.copy(folder = "a//b"))) {
            assertThrows(PaperSyncException::class.java) { client.sync(bad, credential, library) }
        }
        for (invalid in listOf("", "a\nb", "a b")) {
            assertThrows(PaperSyncException::class.java) { client.sync(source, invalid, library) }
        }
        for (url in listOf("https://example.org", "http://api.github.com", "https://api.github.com/other/")) {
            assertThrows(IllegalArgumentException::class.java) { GitHubPapers(cache, url.toHttpUrl()) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun errorsNeverSaveSettingsLeakDetailsOrFollowRedirects() {
        for ((code, hint) in listOf(401 to "令牌", 403 to "权限", 404 to "仓库", 409 to "提交", 429 to "限流", 302 to "302")) {
            server.enqueue(MockResponse().setResponseCode(code).setHeader("Location", "/hidden").setBody(credential))
            val e = assertThrows(PaperSyncException::class.java) {
                client.sync(source, credential, library, onListed = { fail() })
            }
            assertTrue(e.message.orEmpty().contains(hint))
            assertFalse(e.message.orEmpty().contains(credential))
        }
        assertEquals(6, server.requestCount)
    }

    @Test fun truncatedOrMissingTreesAndBadObjectIdsStopBeforeImport() {
        tree(blob("one.pdf"), truncated = true)
        tree()
        tree(blob("two.pdf").put("sha", ".."))
        for (config in listOf(source, source.copy(folder = "missing"), source)) {
            assertThrows(PaperSyncException::class.java) {
                client.sync(config, credential, library, onListed = { fail() })
            }
        }
        assertTrue(books.isEmpty())
        assertEquals(3, server.requestCount)
    }

    @Test fun badBlobsAreSkippedAndValidPaperStillArrives() {
        val pointer = "version https://git-lfs.github.com/spec/v1"
        tree(blob("large.pdf").put("size", 100L * 1024 * 1024 + 1),
            blob("broken.pdf"), blob("short.pdf"), blob("long.pdf"), blob("lfs.pdf", pointer),
            blob("gone.pdf"), blob("ok.pdf"))
        for (body in listOf(pdf.replace('7', '6'), pdf.dropLast(1), "$pdf!", pointer)) {
            server.enqueue(MockResponse().setBody(body))
        }
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody(pdf))
        assertEquals(PaperReport(1, 0, 6), client.sync(source, credential, library))
        assertEquals("ok.pdf", books.values.single())
        assertEquals(7, server.requestCount)
    }

    @Test fun stopsAnActiveDownloadAndRemovesTemporaryFile() {
        tree(blob("cancel.pdf"))
        server.enqueue(MockResponse().setBody(pdf).setBodyDelay(2, TimeUnit.SECONDS))
        val task = FutureTask { runCatching { client.sync(source, credential, library) }.exceptionOrNull() }
        thread(isDaemon = true) { task.run() }
        request("/git/trees/main?recursive=1")
        request("/git/blobs/${id(pdf)}", raw = true)
        client.cancel()
        assertTrue(task.get(2, TimeUnit.SECONDS) is CancellationException)
        assertTrue(books.isEmpty())
        assertTrue(cache.listFiles()!!.isEmpty())
    }
}
