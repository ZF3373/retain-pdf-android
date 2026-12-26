package com.retainpdf.android

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Rust 原版引擎 ↔ Kotlin 移植引擎互通:
 * 一台「电脑版」(编译自仓库源码的 interop-check)与一台「安卓版」(本仓库 Kotlin 引擎)
 * 通过同一个同步文件夹交换书库,双向验证合并结果。
 */
class InteropTest {
    private lateinit var base: File
    private lateinit var folder: File
    private val devices = mutableListOf<TestDevice>()
    private val exe = InteropTool.find()

    private val doc = "d0c0000000000000000000000000000000000000000000000000000000000001"
    private val job = "20261001000000-aaaaaa"
    private val upload = "20261001000000-bbbbbb"

    @Before
    fun setUp() {
        assumeTrue("跳过:未找到 interop-check(设置 RETAINPDF_INTEROP_EXE 或先构建 tools/interop-check)", exe != null)
        base = Files.createTempDirectory("retain-interop").toFile()
        folder = File(base, "cloud/RetainPDF").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        devices.forEach { runCatching { it.close() } }
        devices.clear()
        base.deleteRecursively()
    }

    private fun rust(vararg args: String): String {
        val process = ProcessBuilder(listOf(exe!!.absolutePath) + args)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        assertEquals("interop-check ${args.joinToString(" ")} 失败:\n$output", 0, code)
        return output.trim()
    }

    private fun rustRoot(name: String): File = File(base, name)

    private fun kt(name: String): TestDevice = TestDevice(base, name, folder).also { devices += it }

    private fun rustSync(name: String): JSONObject =
        JSONObject(rust("sync", rustRoot(name).absolutePath, folder.absolutePath, name))

    private fun rustSyncEager(name: String): JSONObject =
        JSONObject(rust("sync-eager", rustRoot(name).absolutePath, folder.absolutePath, name))

    @Test
    fun rustBookArrivesOnAndroid() {
        rust("init", rustRoot("pc").absolutePath)
        rust("add-book", rustRoot("pc").absolutePath, doc, job, upload, "succeeded")
        val sent = rustSync("pc")
        assertEquals(3, sent.getInt("exported"))
        val tablet = kt("tablet")
        val got = tablet.sync()
        assertEquals(3, got.applied)
        assertEquals(0, got.pending)
        assertEquals("Book", tablet.text("SELECT title FROM documents WHERE document_id = ?", doc))
        assertNull2(tablet.text("SELECT CAST(pid AS TEXT) FROM jobs WHERE job_id = ?", job))
        val command = tablet.text("SELECT command_json FROM jobs WHERE job_id = ?", job)!!
        assertTrue(command.contains("${tablet.root.absolutePath}/jobs/$job/specs"))
        assertFalse(command.contains(rustRoot("pc").canonicalPath))
        for (path in listOf(
            "uploads/$upload/book.pdf",
            "documents/$doc/thumbnail.jpg",
            "jobs/$job/rendered/book-translated.pdf",
            "jobs/$job/rendered/typst/book-overlays/book-overlay.pdf",
            "jobs/$job/artifacts/render_prewarm/render_source_prewarm_manifest.json",
        )) {
            assertEquals(
                path,
                File(rustRoot("pc"), path).readBytes().toList(),
                File(tablet.root, path).readBytes().toList(),
            )
        }
        for (path in listOf(
            "jobs/$job/rendered/typst/cache/scratch.bin",
            "jobs/$job/artifacts/render_prewarm/prewarm.json",
            "jobs/$job/artifacts/$job-layout.docx",
        )) {
            assertFalse(path, File(tablet.root, path).exists())
        }
        assertEquals(0, tablet.count("SELECT COUNT(*) FROM sync_dirty").toInt())
        assertEquals(0, tablet.sync().exported)
    }

    @Test
    fun androidBookArrivesOnRust() {
        val tablet = kt("tablet")
        rust("init", rustRoot("pc").absolutePath)
        tablet.addBook(doc, job, upload, "succeeded")
        val sent = tablet.sync()
        assertEquals(3, sent.exported)
        val got = rustSync("pc")
        assertEquals(3, got.getInt("applied"))
        assertEquals(0, got.getInt("pending"))
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        val documents = dump.getJSONArray("documents")
        assertEquals(1, documents.length())
        assertEquals("Book", documents.getJSONObject(0).getString("title"))
        assertTrue(
            File(rustRoot("pc"), "jobs/$job/rendered/book-translated.pdf").readText() == "%PDF translated",
        )
        assertFalse(File(rustRoot("pc"), "jobs/$job/rendered/typst/cache/scratch.bin").exists())
        // 电脑版收到的内容不会再发回来。
        assertEquals(0, rustSync("pc").getInt("exported"))
    }

    @Test
    fun fieldEditsMergeBothDirections() {
        rust("init", rustRoot("pc").absolutePath)
        rust("add-book", rustRoot("pc").absolutePath, doc, job, upload, "succeeded")
        rustSync("pc")
        val tablet = kt("tablet")
        tablet.sync()
        // 电脑版改标题,安卓版改阅读状态:两边都保留。
        rust("edit-title", rustRoot("pc").absolutePath, doc, "Quantum Chemistry")
        Thread.sleep(5)
        tablet.exec("UPDATE documents SET reading_status = 'reading' WHERE document_id = ?", doc)
        rustSync("pc")
        tablet.sync()
        rustSync("pc")
        assertEquals("Quantum Chemistry", tablet.text("SELECT title FROM documents WHERE document_id = ?", doc))
        assertEquals("reading", tablet.text("SELECT reading_status FROM documents WHERE document_id = ?", doc))
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        val row = dump.getJSONArray("documents").getJSONObject(0)
        assertEquals("Quantum Chemistry", row.getString("title"))
        assertEquals("reading", row.getString("reading_status"))
        // 同一字段后改的为准:安卓版改标题(更晚),电脑版收。
        Thread.sleep(5)
        tablet.exec("UPDATE documents SET title = 'Tablet Title' WHERE document_id = ?", doc)
        tablet.sync()
        rustSync("pc")
        val dump2 = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals("Tablet Title", dump2.getJSONArray("documents").getJSONObject(0).getString("title"))
    }

    @Test
    fun deleteFromRustRemovesOnAndroidAndStays() {
        rust("init", rustRoot("pc").absolutePath)
        rust("add-book", rustRoot("pc").absolutePath, doc, job, upload, "succeeded")
        rustSync("pc")
        val tablet = kt("tablet")
        tablet.sync()
        rust("delete-doc", rustRoot("pc").absolutePath, doc)
        rustSync("pc")
        tablet.sync()
        assertEquals(0, tablet.count("SELECT COUNT(*) FROM documents").toInt())
        assertEquals(0, tablet.count("SELECT COUNT(*) FROM jobs").toInt())
        assertFalse(File(tablet.root, "jobs/$job").exists())
        assertFalse(File(tablet.root, "documents/$doc").exists())
    }

    @Test
    fun deleteFromAndroidRemovesOnRust() {
        rust("init", rustRoot("pc").absolutePath)
        rust("add-book", rustRoot("pc").absolutePath, doc, job, upload, "succeeded")
        rustSync("pc")
        val tablet = kt("tablet")
        tablet.sync()
        tablet.exec("DELETE FROM favorites WHERE job_id = ?", job)
        tablet.exec("DELETE FROM jobs WHERE job_id = ?", job)
        tablet.exec("DELETE FROM documents WHERE document_id = ?", doc)
        tablet.sync()
        rustSync("pc")
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals(0, dump.getJSONArray("documents").length())
        assertEquals(0, dump.getJSONArray("jobs").length())
    }

    @Test
    fun androidEditAfterRustDeleteRevives() {
        rust("init", rustRoot("pc").absolutePath)
        val collection = "col-1"
        // 直接用 SQL 建合集:电脑版引擎发出去。
        val pcRoot = rustRoot("pc")
        rust("init", pcRoot.absolutePath)
        java.sql.DriverManager.getConnection("jdbc:sqlite:${File(pcRoot, "db/jobs.db").absolutePath}").use { conn ->
            conn.createStatement().use {
                it.execute("INSERT INTO collections(collection_id, name, created_at) VALUES('$collection', 'Reading list', 't')")
            }
        }
        rustSync("pc")
        val tablet = kt("tablet")
        tablet.sync()
        java.sql.DriverManager.getConnection("jdbc:sqlite:${File(pcRoot, "db/jobs.db").absolutePath}").use { conn ->
            conn.createStatement().use { it.execute("DELETE FROM collections WHERE collection_id = '$collection'") }
        }
        rustSync("pc")
        tablet.sync()
        assertEquals(0, tablet.count("SELECT COUNT(*) FROM collections").toInt())
        Thread.sleep(5)
        tablet.exec("INSERT INTO collections(collection_id, name, created_at) VALUES(?, 'Reading list', 't')", collection)
        tablet.sync()
        rustSync("pc")
        val dump = JSONObject(rust("dump", pcRoot.absolutePath))
        assertEquals(1, dump.getJSONArray("collections").length())
        assertEquals(1, tablet.count("SELECT COUNT(*) FROM collections").toInt())
    }

    @Test
    fun maintenanceCompactionIsReadableByBoth() {
        // 安卓版用激进整理策略连发多段,电脑版(默认策略)要能跳过被整理的段读到最新状态。
        val tablet = kt("tablet")
        rust("init", rustRoot("pc").absolutePath)
        val eager = tablet.withPolicy(
            folder,
            com.retainpdf.android.core.sync.MaintenancePolicy(
                everyMs = 0, compactAfterSegments = 4, retireGraceMs = 0, refreshStatesMs = 0,
            ),
        )
        tablet.addBook(doc, job, upload, "succeeded")
        eager.runCycle()
        for (index in 1..8) {
            tablet.exec("UPDATE documents SET title = 'Title $index' WHERE document_id = ?", doc)
            eager.runCycle()
        }
        val got = rustSync("pc")
        assertTrue("applied=${got.getInt("applied")} pending=${got.getInt("pending")}", got.getInt("pending") == 0)
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals("Title 8", dump.getJSONArray("documents").getJSONObject(0).getString("title"))
        // 反向:电脑版整理,安卓版读。
        val pcEagerRoot = rustRoot("pc")
        for (index in 9..16) {
            rust("edit-title", pcEagerRoot.absolutePath, doc, "Title $index")
            rustSyncEager("pc")
        }
        // 默认策略下整理状态十分钟才重读一次;这里用「每轮重读」的引擎(与电脑版 watchful 一致)。
        val gotTablet = tablet.watchfulEngine(folder).runCycle()
        assertEquals(0, gotTablet.pending)
        assertEquals("Title 16", tablet.text("SELECT title FROM documents WHERE document_id = ?", doc))
    }

    @Test
    fun glossaryRoundTrip() {
        val tablet = kt("tablet")
        rust("init", rustRoot("pc").absolutePath)
        rust("add-glossary", rustRoot("pc").absolutePath, "g1")
        rustSync("pc")
        tablet.sync()
        assertEquals("Terms", tablet.text("SELECT name FROM glossaries WHERE glossary_id = 'g1'"))
        tablet.exec("UPDATE glossaries SET name = 'Terms v2' WHERE glossary_id = 'g1'")
        tablet.sync()
        rustSync("pc")
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals("Terms v2", dump.getJSONArray("glossaries").getJSONObject(0).getString("name"))
    }

    private fun assertNull2(value: String?) {
        assertTrue("expected null, got $value", value == null)
    }
}
