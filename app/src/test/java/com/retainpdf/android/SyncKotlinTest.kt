package com.retainpdf.android

import com.retainpdf.android.core.sync.SyncFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 两台 Kotlin 设备通过普通目录同步(对照电脑版 sync/tests.rs 的场景)。 */
class SyncKotlinTest {
    private lateinit var base: File
    private lateinit var folder: File
    private val devices = mutableListOf<TestDevice>()

    private val doc = "d0c0000000000000000000000000000000000000000000000000000000000001"
    private val job = "20261001000000-aaaaaa"
    private val upload = "20261001000000-bbbbbb"

    @Before
    fun setUp() {
        base = Files.createTempDirectory("retain-kt-sync").toFile()
        folder = File(base, "cloud/RetainPDF").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        devices.forEach { runCatching { it.close() } }
        devices.clear()
        base.deleteRecursively()
    }

    private fun device(name: String): TestDevice =
        TestDevice(base, name, folder).also { devices += it }

    @Test
    fun bookArrivesWholeWithPathsRewrittenAndCachesLeftBehind() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        val sent = a.sync()
        assertEquals(3, sent.exported)
        assertTrue(File(folder, "format.json").isFile)

        val got = b.sync()
        assertEquals(3, got.applied)
        assertEquals(0, got.pending)
        assertEquals("Book", b.text("SELECT title FROM documents WHERE document_id = ?", doc))
        assertEquals(1, b.count("SELECT COUNT(*) FROM document_title_state").toInt())
        assertEquals(1, b.count("SELECT COUNT(*) FROM pipeline_units").toInt())
        assertEquals(4, b.count("SELECT COUNT(*) FROM job_artifact_entries").toInt())
        assertNull(b.text("SELECT CAST(pid AS TEXT) FROM jobs WHERE job_id = ?", job))
        val command = b.text("SELECT command_json FROM jobs WHERE job_id = ?", job)!!
        assertTrue(command.contains("${b.root.absolutePath}/jobs/$job/specs"))
        assertFalse(command.contains(a.root.absolutePath))
        for (path in listOf(
            "uploads/$upload/book.pdf",
            "documents/$doc/thumbnail.jpg",
            "jobs/$job/source/book.pdf",
            "jobs/$job/ocr/normalized/document.v1.json",
            "jobs/$job/translated/page-001.json",
            "jobs/$job/rendered/book-translated.pdf",
            "jobs/$job/rendered/typst/book-overlays/book-overlay.pdf",
            "jobs/$job/artifacts/render_prewarm/render_source_prewarm_manifest.json",
        )) {
            assertEquals(path, File(a.root, path).readBytes().toList(), File(b.root, path).readBytes().toList())
        }
        for (path in listOf(
            "jobs/$job/rendered/typst/cache/scratch.bin",
            "jobs/$job/artifacts/render_prewarm/prewarm.json",
            "jobs/$job/artifacts/$job-layout.docx",
        )) {
            assertFalse(path, File(b.root, path).exists())
        }
        assertEquals(0, b.count("SELECT COUNT(*) FROM sync_dirty").toInt())
        assertEquals(0, b.sync().exported)
        val again = a.sync()
        assertEquals(0, again.exported)
        assertEquals(0, again.applied)
    }

    @Test
    fun editsToDifferentFieldsOnTwoDevicesBothSurvive() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        b.sync()
        a.exec("UPDATE documents SET title = 'Quantum Chemistry' WHERE document_id = ?", doc)
        Thread.sleep(5)
        b.exec("UPDATE documents SET reading_status = 'reading' WHERE document_id = ?", doc)
        a.sync()
        b.sync()
        a.sync()
        for (d in listOf(a, b)) {
            assertEquals("Quantum Chemistry", d.text("SELECT title FROM documents WHERE document_id = ?", doc))
            assertEquals("reading", d.text("SELECT reading_status FROM documents WHERE document_id = ?", doc))
        }
    }

    @Test
    fun laterEditOfSameFieldWinsEverywhere() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        b.sync()
        a.exec("UPDATE documents SET title = 'First' WHERE document_id = ?", doc)
        a.sync()
        b.sync()
        Thread.sleep(5)
        b.exec("UPDATE documents SET title = 'Second' WHERE document_id = ?", doc)
        b.sync()
        a.sync()
        assertEquals("Second", a.text("SELECT title FROM documents WHERE document_id = ?", doc))
        assertEquals("Second", b.text("SELECT title FROM documents WHERE document_id = ?", doc))
    }

    @Test
    fun deletedBookGoesAwayEverywhereAndStaysAway() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        b.sync()
        a.exec("DELETE FROM favorites WHERE job_id = ?", job)
        a.exec("DELETE FROM jobs WHERE job_id = ?", job)
        a.exec("DELETE FROM documents WHERE document_id = ?", doc)
        a.sync()
        b.sync()
        assertEquals(0, b.count("SELECT COUNT(*) FROM documents").toInt())
        assertEquals(0, b.count("SELECT COUNT(*) FROM jobs").toInt())
        assertFalse(File(b.root, "jobs/$job").exists())
        // 旧的改动不会让实体复活。
        b.exec("UPDATE documents SET title = 'x' WHERE document_id = ?", doc)
        val again = b.sync()
        assertEquals(0, again.applied)
    }

    @Test
    fun runningJobsAreSentOnceTheyEnd() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "running")
        val sent = a.sync()
        // upload、document 发出,job 还没结束不发。
        assertEquals(2, sent.exported)
        b.sync()
        assertEquals(0, b.count("SELECT COUNT(*) FROM jobs").toInt())
        a.exec("UPDATE jobs SET status_json = '\"succeeded\"' WHERE job_id = ?", job)
        a.sync()
        b.sync()
        assertEquals(1, b.count("SELECT COUNT(*) FROM jobs").toInt())
    }

    @Test
    fun favoriteWaitsForItsJobFromAnotherDevice() {
        val a = device("a")
        val b = device("b")
        val c = device("c")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        c.sync()
        // c 收藏了 a 的任务;b 先读到 c 的收藏、后读到 a 的任务。
        c.exec(
            "INSERT INTO favorites(favorite_id, document_id, job_id, page_idx, block_id, kind, quote_text, created_at, updated_at) VALUES('f1', ?, ?, 0, 'b1', 'sentence', 'quote', 't', 't')",
            doc, job,
        )
        c.sync()
        val aDir = File(folder, "devices/${a.db.stateGet("device_id")}")
        val hidden = File(base, "a-hidden")
        assertTrue(aDir.renameTo(hidden))
        val first = b.sync()
        assertEquals(1, first.pending)
        assertEquals(0, b.count("SELECT COUNT(*) FROM favorites").toInt())
        assertTrue(hidden.renameTo(aDir))
        val second = b.sync()
        assertEquals(0, second.pending)
        assertEquals(1, b.count("SELECT COUNT(*) FROM favorites").toInt())
        assertEquals("quote", b.text("SELECT quote_text FROM favorites WHERE favorite_id = 'f1'"))
    }

    @Test
    fun maliciousPathsAreNotApplied() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        // 手工往 a 的下一段塞一条带越界文件的记录。
        val device = a.db.stateGet("device_id")!!
        val segment = (a.db.stateGet("segment")?.toLongOrNull() ?: 0) + 1
        val record = org.json.JSONObject()
            .put("kind", "upload").put("key", "evil-upload").put("device", device)
            .put("clock", "%013d-000000-%s".format(System.currentTimeMillis() + 60_000, device))
            .put("rows", org.json.JSONObject().put("uploads", org.json.JSONArray().put(
                org.json.JSONObject()
                    .put("upload_id", "evil-upload").put("filename", "evil.pdf")
                    .put("stored_path", "../outside.pdf").put("bytes", 1).put("page_count", 1)
                    .put("uploaded_at", "t").put("developer_mode", 0),
            )))
            .put("files", org.json.JSONArray().put(
                org.json.JSONObject().put("path", "../outside.pdf")
                    .put("sha256", "a".repeat(64)).put("size", 1),
            ))
        val bytes = record.toString() + "\n" + org.json.JSONObject().put("segment_end", 1) + "\n"
        val segmentFile = File(folder, "devices/$device/changes/%08d.jsonl".format(segment))
        segmentFile.parentFile.mkdirs()
        segmentFile.writeText(bytes.toString())
        val got = b.sync()
        assertEquals(1, got.rejected)
        assertEquals(0, b.count("SELECT COUNT(*) FROM uploads WHERE upload_id = 'evil-upload'").toInt())
    }

    @Test
    fun rerenderedJobReplacesItsFilesOnTheOtherDevice() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        b.sync()
        a.write("jobs/$job/rendered/book-translated.pdf", "%PDF translated v2".toByteArray())
        a.exec("UPDATE jobs SET updated_at = '2026-10-03T00:00:00Z' WHERE job_id = ?", job)
        a.sync()
        b.sync()
        assertEquals("%PDF translated v2", File(b.root, "jobs/$job/rendered/book-translated.pdf").readText())
    }

    @Test
    fun editAfterDeleteRevivesOlderDoesNot() {
        val a = device("a")
        val b = device("b")
        val collection = "col-1"
        a.exec("INSERT INTO collections(collection_id, name, created_at) VALUES(?, 'Reading list', 't')", collection)
        a.sync()
        b.sync()
        // b 先改名,a 后删:删除更晚,改名被删除盖过。
        b.exec("UPDATE collections SET name = 'Old edit' WHERE collection_id = ?", collection)
        Thread.sleep(5)
        a.exec("DELETE FROM collections WHERE collection_id = ?", collection)
        b.sync()
        a.sync()
        b.sync()
        for (d in listOf(a, b)) assertEquals(0, d.count("SELECT COUNT(*) FROM collections").toInt())
        // 删除之后 b 又建了回来(同一个编号):更晚,保留。
        Thread.sleep(5)
        b.exec("INSERT INTO collections(collection_id, name, created_at) VALUES(?, 'Reading list', 't')", collection)
        b.sync()
        a.sync()
        for (d in listOf(a, b)) assertEquals(1, d.count("SELECT COUNT(*) FROM collections").toInt())
    }

    @Test
    fun glossarySyncs() {
        val a = device("a")
        val b = device("b")
        a.exec(
            "INSERT INTO glossaries(glossary_id, name, description, source_lang, target_lang, enabled, entries_json, created_at, updated_at) VALUES('g1', 'Terms', '', 'en', 'zh', 1, ?, 't', 't')",
            """[{"source":"quantum","target":"量子","note":"","level":"","match_mode":"","context":""}]""",
        )
        a.sync()
        b.sync()
        assertEquals("Terms", b.text("SELECT name FROM glossaries WHERE glossary_id = 'g1'"))
        a.exec("UPDATE glossaries SET name = 'Terms v2' WHERE glossary_id = 'g1'")
        a.sync()
        b.sync()
        assertEquals("Terms v2", b.text("SELECT name FROM glossaries WHERE glossary_id = 'g1'"))
    }

    @Test
    fun checkedRelativeRejectsTraversal() {
        assertNull(SyncFiles.checkedRelative("../jobs/x"))
        assertNull(SyncFiles.checkedRelative("/etc/passwd"))
        assertNull(SyncFiles.checkedRelative("C:/x/y"))
        assertNull(SyncFiles.checkedRelative("jobs/../uploads/x"))
        assertNull(SyncFiles.checkedRelative("db/jobs.db"))
        assertNull(SyncFiles.checkedRelative("jobs"))
        assertEquals("jobs/x/y.pdf", SyncFiles.checkedRelative("jobs/x/y.pdf"))
    }
}
