package com.retainpdf.android

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** WebDAV 互通:Kotlin 安卓端 ↔ Rust 电脑版,经同一个 WebDAV 目录同步。 */
class WebDavInteropTest {
    private lateinit var base: File
    private lateinit var davRoot: File
    private lateinit var dav: MiniWebDavServer
    private lateinit var url: String
    private val devices = mutableListOf<TestDevice>()
    private val exe = InteropTool.find()

    private val doc = "d0c0000000000000000000000000000000000000000000000000000000000001"
    private val job = "20261001000000-aaaaaa"
    private val upload = "20261001000000-bbbbbb"

    @Before
    fun setUp() {
        assumeTrue("跳过:未找到 interop-check(设置 RETAINPDF_INTEROP_EXE 或先构建 tools/interop-check)", exe != null)
        base = Files.createTempDirectory("retain-dav").toFile()
        davRoot = File(base, "dav-root").apply { mkdirs() }
        dav = MiniWebDavServer(davRoot, "nas-user", "secret")
        url = dav.start()
    }

    @After
    fun tearDown() {
        devices.forEach { runCatching { it.close() } }
        devices.clear()
        if (::dav.isInitialized) runCatching { dav.stop() }
        if (::base.isInitialized) base.deleteRecursively()
    }

    private fun rust(vararg args: String): String {
        val process = ProcessBuilder(listOf(exe!!.absolutePath) + args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals("interop-check ${args.joinToString(" ")}:\n$output", 0, process.waitFor())
        return output.trim()
    }

    private fun rustSync(name: String): JSONObject = JSONObject(
        rust("sync-webdav", File(base, name).absolutePath, url, "nas-user", "secret", name),
    )

    @Test
    fun bookTravelsOverWebDavBothWays() {
        rust("init", File(base, "pc").absolutePath)
        rust("add-book", File(base, "pc").absolutePath, doc, job, upload, "succeeded")
        val sent = rustSync("pc")
        assertEquals(3, sent.getInt("exported"))

        val tablet = TestDevice(base, "tablet", File(base, "unused")).also { devices += it }
        val engine = tablet.webdavEngine(url, "nas-user", "secret")
        val got = engine.runCycle()
        assertEquals(3, got.applied)
        assertEquals(0, got.pending)
        assertEquals("Book", tablet.text("SELECT title FROM item_references WHERE item_id = ?", doc))
        assertEquals(
            "%PDF translated",
            File(tablet.root, "jobs/$job/rendered/book-translated.pdf").readText(),
        )

        // 平板改阅读状态,电脑版经 WebDAV 收到。
        tablet.exec("UPDATE item_files SET reading_status = 'done' WHERE file_id = ?", doc)
        engine.runCycle()
        rustSync("pc")
        val dump = JSONObject(rust("dump", File(base, "pc").absolutePath))
        assertEquals("done", dump.getJSONArray("item_files").getJSONObject(0).getString("reading_status"))

        // 电脑版删书,平板经 WebDAV 收到删除。
        rust("delete-doc", File(base, "pc").absolutePath, doc)
        rustSync("pc")
        engine.runCycle()
        assertEquals(0, tablet.count("SELECT COUNT(*) FROM library_items").toInt())
    }

    @Test
    fun wrongPasswordIsReported() {
        val tablet = TestDevice(base, "tablet", File(base, "unused")).also { devices += it }
        val engine = tablet.webdavEngine(url, "nas-user", "wrong-password")
        val error = runCatching { engine.runCycle() }.exceptionOrNull()
        assertTrue("应当报账号或密码不对: $error", error?.message?.contains("账号或密码") == true)
    }
}
