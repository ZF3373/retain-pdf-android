package com.retainpdf.android

import com.retainpdf.android.core.sync.GitHubBackend
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.core.sync.SyncEngine
import com.retainpdf.android.data.BookNotes
import com.retainpdf.android.fixtures.GitHubFixture
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.ui.PageExcerpt
import com.retainpdf.android.ui.QuestionPages
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Rust 原版引擎(上游已发布版 v2026.12.26,格式 7)↔ Kotlin 移植引擎互通:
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
        if (::base.isInitialized) base.deleteRecursively()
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
    fun githubTreeExchangesFormatSevenWithRustFolder() {
        GitHubFixture().use { remote ->
            val tablet = kt("tablet")
            val source = PaperSource(remote.repository, remote.branch, "books")
            val backend = GitHubBackend(source, remote.token, File(tablet.root, "sync-work"), remote.api)
            val engine = SyncEngine(tablet.db, tablet.root, backend, "tablet")
            tablet.addBook(doc, job, upload, "succeeded")
            tablet.addNote("note-1", doc, "from tablet")
            assertTrue(engine.runCycle().exported > 0)
            // 模拟电脑将同一个仓库子目录更新到本地，Rust 直接读取原文件，不做协议转换。
            remote.files.forEach { (path, bytes) ->
                assertTrue(path.startsWith("books/"))
                val file = File(folder, path.removePrefix("books/"))
                file.parentFile!!.mkdirs()
                file.writeBytes(bytes)
            }
            val pc = rustRoot("pc").absolutePath
            rust("init", pc)
            assertEquals(0, rustSync("pc").getInt("pending"))
            assertEquals("from tablet", JSONObject(rust("dump", pc)).getJSONArray("item_notes").getJSONObject(0).getString("body"))
            assertEquals("%PDF translated", File(pc, "jobs/$job/rendered/book-translated.pdf").readText())
            rust("edit-note", pc, "note-1", "from desktop")
            rustSync("pc")
            folder.walkTopDown().filter { it.isFile }.forEach {
                remote.files["books/${it.relativeTo(folder).invariantSeparatorsPath}"] = it.readBytes()
            }
            assertEquals(0, engine.runCycle().pending)
            assertEquals("from desktop", tablet.text("SELECT body FROM item_notes WHERE item_id = 'note-1'"))
        }
    }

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
        assertEquals("Book", tablet.text("SELECT title FROM item_references WHERE item_id = ?", doc))
        assertEquals("Author A", tablet.text("SELECT literal FROM item_creators WHERE item_id = ?", doc))
        assertEquals("succeeded", tablet.text("SELECT status FROM jobs WHERE job_id = ?", job))
        assertEquals(1, tablet.count("SELECT COUNT(*) FROM job_stage_history WHERE job_id = ?", job).toInt())
        assertNull(tablet.text("SELECT CAST(pid AS TEXT) FROM jobs WHERE job_id = ?", job))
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
            "jobs/$job/phone/pages/page-001.png",
            "documents/$doc/merged/joined.pdf",
            "documents/$doc/pages/page-001.png",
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
        val references = dump.getJSONArray("item_references")
        assertEquals(1, references.length())
        assertEquals("Book", references.getJSONObject(0).getString("title"))
        assertEquals("succeeded", dump.getJSONArray("jobs").getJSONObject(0).getString("status"))
        assertEquals(1, dump.getJSONArray("job_stage_history").length())
        assertTrue(
            File(rustRoot("pc"), "jobs/$job/rendered/book-translated.pdf").readText() == "%PDF translated",
        )
        assertFalse(File(rustRoot("pc"), "jobs/$job/rendered/typst/cache/scratch.bin").exists())
        assertFalse(File(rustRoot("pc"), "documents/$doc/merged/joined.pdf").exists())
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
        tablet.exec("UPDATE item_files SET reading_status = 'reading' WHERE file_id = ?", doc)
        rustSync("pc")
        tablet.sync()
        rustSync("pc")
        assertEquals("Quantum Chemistry", tablet.text("SELECT title FROM item_references WHERE item_id = ?", doc))
        assertEquals("reading", tablet.text("SELECT reading_status FROM item_files WHERE file_id = ?", doc))
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals("Quantum Chemistry", dump.getJSONArray("item_references").getJSONObject(0).getString("title"))
        assertEquals("reading", dump.getJSONArray("item_files").getJSONObject(0).getString("reading_status"))
        // 同一字段后改的为准:安卓版改标题(更晚),电脑版收。
        Thread.sleep(5)
        tablet.exec("UPDATE item_references SET title = 'Tablet Title' WHERE item_id = ?", doc)
        tablet.sync()
        rustSync("pc")
        val dump2 = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals("Tablet Title", dump2.getJSONArray("item_references").getJSONObject(0).getString("title"))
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
        assertEquals(0, tablet.count("SELECT COUNT(*) FROM library_items").toInt())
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
        tablet.exec("DELETE FROM jobs WHERE job_id = ?", job)
        tablet.exec("DELETE FROM library_items WHERE item_id = ?", doc)
        tablet.sync()
        rustSync("pc")
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals(0, dump.getJSONArray("library_items").length())
        assertEquals(0, dump.getJSONArray("jobs").length())
    }

    @Test
    fun androidEditAfterRustDeleteRevives() {
        val collection = "col-1"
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
            tablet.exec("UPDATE item_references SET title = 'Title $index' WHERE item_id = ?", doc)
            eager.runCycle()
        }
        val got = rustSync("pc")
        assertTrue("applied=${got.getInt("applied")} pending=${got.getInt("pending")}", got.getInt("pending") == 0)
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals("Title 8", dump.getJSONArray("item_references").getJSONObject(0).getString("title"))
        // 反向:电脑版整理,安卓版读。
        val pcEagerRoot = rustRoot("pc")
        for (index in 9..16) {
            rust("edit-title", pcEagerRoot.absolutePath, doc, "Title $index")
            rustSyncEager("pc")
        }
        val gotTablet = tablet.watchfulEngine(folder).runCycle()
        assertEquals(0, gotTablet.pending)
        assertEquals("Title 16", tablet.text("SELECT title FROM item_references WHERE item_id = ?", doc))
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

    @Test
    fun rustNotesHighlightsTagsArriveOnAndroid() {
        rust("init", rustRoot("pc").absolutePath)
        rust("add-book", rustRoot("pc").absolutePath, doc, job, upload, "succeeded")
        rust("add-note", rustRoot("pc").absolutePath, "note-1", doc, "a note from the pc", "2")
        rust("add-highlight", rustRoot("pc").absolutePath, "hl-1", doc)
        rust("add-tag", rustRoot("pc").absolutePath, "tag-1", "important", doc)
        rustSync("pc")
        val tablet = kt("tablet")
        val got = tablet.sync()
        assertEquals(0, got.pending)
        assertEquals("a note from the pc", tablet.text("SELECT body FROM item_notes WHERE item_id = 'note-1'"))
        assertEquals("highlighted words", tablet.text("SELECT quote_exact FROM item_annotations WHERE item_id = 'hl-1'"))
        assertEquals("important", tablet.text("SELECT name FROM tags WHERE tag_id = 'tag-1'"))
        assertEquals(1, tablet.count("SELECT COUNT(*) FROM item_tags WHERE item_id = ? AND tag_id = 'tag-1'", doc).toInt())
        // 走收藏编辑的实际写入路径，核对桌面端收到的正文、重要标记及原有定位。
        val notes = BookNotes(JdbcSql(tablet.connection))
        val before = notes.list(doc).single()
        assertTrue(notes.edit(before, "平板批注", important = true, now = "2026-10-01T12:00:00Z"))
        tablet.sync()
        assertEquals(0, rustSync("pc").getInt("pending"))
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        val saved = dump.getJSONArray("item_notes").getJSONObject(0)
        assertEquals("平板批注", saved.getString("body"))
        assertEquals(1, saved.getInt("important"))
        assertEquals("quoted text", saved.getString("quote_exact"))
        assertEquals("translated", saved.getString("pane"))
        assertEquals(2, saved.getInt("page"))
        // 电脑版把笔记放进回收站,安卓版跟着进回收站。
        val draft = notes.list(doc).single()
        rust("trash-note", rustRoot("pc").absolutePath, "note-1")
        rustSync("pc")
        assertEquals(0, tablet.sync().pending)
        assertNotNull(tablet.text("SELECT deleted_at FROM library_items WHERE item_id = 'note-1'"))
        assertTrue(notes.list(doc).isEmpty())
        assertFalse(notes.edit(draft, "旧草稿", important = false, now = "2026-10-03T00:00:00Z"))
    }

    @Test
    fun androidNotesAndConversationsArriveOnRust() {
        rust("init", rustRoot("pc").absolutePath)
        rust("add-book", rustRoot("pc").absolutePath, doc, job, upload, "succeeded")
        rustSync("pc")
        val tablet = kt("tablet")
        tablet.sync()
        tablet.addNote("note-t1", doc, "tablet note", page = 1)
        tablet.addConversation("conv-main-t", doc)
        val pages = checkNotNull(QuestionPages.parse(BookPane.SOURCE, "2", "3", 3))
        val question = PageExcerpt(pages, mapOf(2 to "样本 A", 3 to "样本 B")).question("有什么区别？")
        tablet.addMessage("mt1", "conv-main-t", 1, "user", question, "0001")
        tablet.addMemory("mem-t1", doc, "tablet memory")
        tablet.sync()
        val got = rustSync("pc")
        assertEquals(0, got.getInt("pending"))
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals("tablet note", dump.getJSONArray("item_notes").getJSONObject(0).getString("body"))
        val received = dump.getJSONArray("ask_conversation_messages").getJSONObject(0).getString("text")
        assertEquals(question, received)
        assertEquals("tablet memory", dump.getJSONArray("ask_memories").getJSONObject(0).getString("text"))
        assertEquals("open", dump.getJSONArray("ask_conversations").getJSONObject(0).getString("status"))
        // 桌面端回复同步回来，只有本轮所选栏位和页码的引用允许回跳。
        val answer = "见【原文第 3 页】，另有【译文第 2 页】和【原文第 1 页】。"
        rust("add-message", rustRoot("pc").absolutePath, "mp2", "conv-main-t", "2", "assistant", answer, "0002")
        rustSync("pc")
        assertEquals(0, tablet.sync().pending)
        assertEquals(2, tablet.count("SELECT COUNT(*) FROM ask_conversation_messages").toInt())
        val reply = checkNotNull(tablet.text("SELECT text FROM ask_conversation_messages WHERE message_id = 'mp2'"))
        assertEquals(answer, reply)
        assertEquals(listOf(3), QuestionPages.fromQuestion(received)?.citedIn(reply))
    }

    @Test
    fun concurrentNoteEditsAcrossEnginesKeepBothBodies() {
        rust("init", rustRoot("pc").absolutePath)
        rust("add-book", rustRoot("pc").absolutePath, doc, job, upload, "succeeded")
        rust("add-note", rustRoot("pc").absolutePath, "note-1", doc, "original body", "1")
        rustSync("pc")
        val tablet = kt("tablet")
        tablet.sync()
        rust("edit-note", rustRoot("pc").absolutePath, "note-1", "edit from pc")
        Thread.sleep(5)
        tablet.exec("UPDATE item_notes SET body = 'edit from tablet' WHERE item_id = 'note-1'")
        rustSync("pc")
        tablet.sync()
        rustSync("pc")
        tablet.sync()
        assertEquals(2, tablet.count("SELECT COUNT(*) FROM item_notes").toInt())
        assertEquals("edit from tablet", tablet.text("SELECT body FROM item_notes WHERE item_id = 'note-1'"))
        val copy = tablet.text("SELECT body FROM item_notes WHERE item_id <> 'note-1'")!!
        assertTrue(copy.contains("edit from pc"))
        val dump = JSONObject(rust("dump", rustRoot("pc").absolutePath))
        assertEquals(2, dump.getJSONArray("item_notes").length())
        assertEquals("edit from tablet", dump.getJSONArray("item_notes").getJSONObject(0).getString("body"))
        assertTrue(dump.getJSONArray("item_notes").getJSONObject(1).getString("body").contains("edit from pc"))
    }
}
