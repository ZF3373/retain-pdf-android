package com.retainpdf.android

import com.retainpdf.android.core.sync.SyncFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 两台 Kotlin 设备通过普通目录同步(对照电脑版 sync/tests.rs、reading_tests.rs 的场景,格式 7)。 */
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
        assertEquals(7, org.json.JSONObject(File(folder, "format.json").readText()).getInt("version"))

        val got = b.sync()
        assertEquals(3, got.applied)
        assertEquals(0, got.pending)
        assertEquals("Book", b.text("SELECT title FROM item_references WHERE item_id = ?", doc))
        assertEquals("user", b.text("SELECT title_source FROM item_references WHERE item_id = ?", doc))
        assertEquals("Author A", b.text("SELECT literal FROM item_creators WHERE item_id = ?", doc))
        assertEquals(1, b.count("SELECT COUNT(*) FROM pipeline_units").toInt())
        assertEquals(4, b.count("SELECT COUNT(*) FROM job_artifact_entries").toInt())
        assertEquals(1, b.count("SELECT COUNT(*) FROM job_stage_history").toInt())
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
            "jobs/$job/phone/pages/page-001.png",
            "documents/$doc/merged/joined.pdf",
            "documents/$doc/pages/page-001.png",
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
    fun syncedPdfFilesSurviveDatabaseReopen() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.exec("INSERT INTO collections(collection_id, name, created_at) VALUES('c', 'Offline', 't')")
        a.exec("INSERT INTO collection_items(collection_id, item_id, added_at) VALUES('c', ?, 't')", doc)
        // 明确排到书前面，触发提交时外键失败、等待和重试。
        a.exec("UPDATE sync_dirty SET changed_at = '2020-01-01T00:00:00Z' WHERE kind = 'collection_member'")
        val sender = a.sync().deviceId
        val report = b.sync()
        assertEquals(1, report.parked)
        assertEquals(0, report.pending)
        assertEquals(5, report.applied)
        val source = File(b.root, "uploads/$upload/book.pdf")
        val translated = File(b.root, "jobs/$job/rendered/book-translated.pdf")
        assertTrue(source.isFile)
        assertTrue(translated.isFile)
        b.close()
        devices.remove(b)
        val reopened = device("b")
        // 在再次联网前校验书架、两份 PDF 的索引及同步进度，避免只检查到遗留的文件。
        assertEquals("Book", reopened.text("""
            SELECT r.title FROM library_items i JOIN item_files f ON f.item_id = i.item_id
            JOIN item_references r ON r.item_id = i.item_id JOIN collection_items c ON c.item_id = i.item_id
            WHERE i.deleted_at IS NULL AND f.file_id = ? AND c.collection_id = 'c'
        """.trimIndent(), doc))
        val stored = reopened.text("SELECT stored_path FROM uploads WHERE content_hash = ?", doc)!!
        val rendered = reopened.text("""
            SELECT a.relative_path FROM jobs j JOIN job_artifact_entries a ON a.job_id = j.job_id
            WHERE j.document_id = ? AND j.status = 'succeeded' AND a.artifact_key = 'translated_pdf' AND a.ready = 1
        """.trimIndent(), doc)!!
        assertEquals(source, SyncFiles.resolveStored(reopened.root, stored))
        assertEquals(translated, SyncFiles.resolveStored(reopened.root, rendered))
        assertEquals("%PDF source", source.readText())
        assertEquals("%PDF translated", translated.readText())
        assertEquals(1L, reopened.db.cursor(sender))
        val again = reopened.sync()
        assertEquals(0, again.applied)
        assertEquals(0, again.filesWritten)
        assertTrue(source.isFile)
        assertTrue(translated.isFile)
    }

    @Test
    fun emptyVersion8FolderIsDowngradedTo7() {
        // 早期版本抢跑标了 8、还没写任何设备数据的文件夹:降回 7,电脑版(已发布版)能用。
        folder.mkdirs()
        File(folder, "format.json").writeText(
            """{"format":"retain-pdf-sync","version":8,"folder_id":"abcd1234abcd1234"}""",
        )
        val a = device("a")
        a.sync()
        assertEquals(7, org.json.JSONObject(File(folder, "format.json").readText()).getInt("version"))
        assertEquals("abcd1234abcd1234", org.json.JSONObject(File(folder, "format.json").readText()).getString("folder_id"))
    }

    @Test
    fun version8FolderWithDevicesIsRejected() {
        folder.mkdirs()
        File(folder, "format.json").writeText(
            """{"format":"retain-pdf-sync","version":8,"folder_id":"abcd1234abcd1234"}""",
        )
        File(folder, "devices/0123456789abcdef").mkdirs()
        val a = device("a")
        val error = runCatching { a.sync() }.exceptionOrNull()
        assertTrue("应当提示格式太新: $error", error?.message?.contains("比这个版本新") == true)
    }

    @Test
    fun editsToDifferentFieldsOnTwoDevicesBothSurvive() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        b.sync()
        a.exec("UPDATE item_references SET title = 'Quantum Chemistry' WHERE item_id = ?", doc)
        Thread.sleep(5)
        b.exec("UPDATE item_files SET reading_status = 'reading' WHERE file_id = ?", doc)
        a.sync()
        b.sync()
        a.sync()
        for (d in listOf(a, b)) {
            assertEquals("Quantum Chemistry", d.text("SELECT title FROM item_references WHERE item_id = ?", doc))
            assertEquals("reading", d.text("SELECT reading_status FROM item_files WHERE file_id = ?", doc))
        }
    }

    @Test
    fun aiConversationAndMessagesSyncBetweenDevices() {
        val a = device("a")
        val b = device("b")
        // 平板上开全局主对话、问一句、答一句(与 AiChat 落库相同的行)。
        a.exec(
            "INSERT INTO ask_conversations(conversation_id, kind, status, title, created_at, updated_at) VALUES('conv-main-global-0001', 'main', 'open', '全局对话', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        )
        a.exec(
            "INSERT INTO ask_conversation_messages(message_id, conversation_id, seq, role, text, agent_id, created_at, status) VALUES('msg-20261001000000-aaaa01', 'conv-main-global-0001', 1, 'user', '什么是 PSO?', 'retainpdf', '2026-10-01T00:00:01Z', 'complete')",
        )
        a.exec(
            "INSERT INTO ask_conversation_messages(message_id, conversation_id, seq, role, text, agent_id, created_at, status) VALUES('msg-20261001000000-aaaa02', 'conv-main-global-0001', 2, 'assistant', '粒子群优化。', 'retainpdf', '2026-10-01T00:00:02Z', 'complete')",
        )
        val sent = a.sync()
        assertEquals(3, sent.exported)
        val got = b.sync()
        assertEquals(3, got.applied)
        assertEquals(0, got.pending)
        assertEquals("全局对话", b.text("SELECT title FROM ask_conversations WHERE conversation_id = 'conv-main-global-0001'"))
        assertEquals("什么是 PSO?", b.text("SELECT text FROM ask_conversation_messages WHERE seq = 1"))
        assertEquals("粒子群优化。", b.text("SELECT text FROM ask_conversation_messages WHERE seq = 2"))
        // 电脑版接着聊,平板收到。
        b.exec(
            "INSERT INTO ask_conversation_messages(message_id, conversation_id, seq, role, text, created_at, status) VALUES('msg-20261001000000-bbbb01', 'conv-main-global-0001', 3, 'user', '再讲讲', '2026-10-01T00:01:00Z', 'complete')",
        )
        b.sync()
        a.sync()
        assertEquals("再讲讲", a.text("SELECT text FROM ask_conversation_messages WHERE seq = 3"))
        // streaming 的消息不发,定稿后才发。
        a.exec(
            "INSERT INTO ask_conversation_messages(message_id, conversation_id, seq, role, text, created_at, status) VALUES('msg-20261001000000-aaaa03', 'conv-main-global-0001', 4, 'assistant', '答到一半', '2026-10-01T00:02:00Z', 'streaming')",
        )
        a.sync()
        b.sync()
        assertEquals(0, b.count("SELECT COUNT(*) FROM ask_conversation_messages WHERE message_id = 'msg-20261001000000-aaaa03'").toInt())
        a.exec("UPDATE ask_conversation_messages SET status = 'complete', text = '答完了' WHERE message_id = 'msg-20261001000000-aaaa03'")
        a.sync()
        b.sync()
        assertEquals("答完了", b.text("SELECT text FROM ask_conversation_messages WHERE message_id = 'msg-20261001000000-aaaa03'"))
        // 删除对话:两边级联删。
        a.exec("DELETE FROM ask_conversations WHERE conversation_id = 'conv-main-global-0001'")
        a.sync()
        b.sync()
        assertEquals(0, b.count("SELECT COUNT(*) FROM ask_conversations").toInt())
        assertEquals(0, b.count("SELECT COUNT(*) FROM ask_conversation_messages").toInt())
    }

    @Test
    fun laterEditOfSameFieldWinsEverywhere() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        b.sync()
        a.exec("UPDATE item_references SET title = 'First' WHERE item_id = ?", doc)
        a.sync()
        b.sync()
        Thread.sleep(5)
        b.exec("UPDATE item_references SET title = 'Second' WHERE item_id = ?", doc)
        b.sync()
        a.sync()
        assertEquals("Second", a.text("SELECT title FROM item_references WHERE item_id = ?", doc))
        assertEquals("Second", b.text("SELECT title FROM item_references WHERE item_id = ?", doc))
    }

    @Test
    fun deletedBookGoesAwayEverywhereAndStaysAway() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        b.sync()
        a.exec("DELETE FROM jobs WHERE job_id = ?", job)
        a.exec("DELETE FROM library_items WHERE item_id = ?", doc)
        a.sync()
        b.sync()
        assertEquals(0, b.count("SELECT COUNT(*) FROM library_items").toInt())
        assertEquals(0, b.count("SELECT COUNT(*) FROM item_files").toInt())
        assertEquals(0, b.count("SELECT COUNT(*) FROM jobs").toInt())
        assertFalse(File(b.root, "jobs/$job").exists())
        assertFalse(File(b.root, "documents/$doc").exists())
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
        a.exec("UPDATE jobs SET status = 'succeeded' WHERE job_id = ?", job)
        a.sync()
        b.sync()
        assertEquals(1, b.count("SELECT COUNT(*) FROM jobs").toInt())
        assertEquals("succeeded", b.text("SELECT status FROM jobs WHERE job_id = ?", job))
    }

    @Test
    fun noteWaitsForItsBookFromAnotherDevice() {
        val a = device("a")
        val b = device("b")
        val c = device("c")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        c.sync()
        // c 记了笔记;b 先读到 c 的笔记、后读到 a 的书。
        c.addNote("note-1", doc, "interesting paragraph")
        c.sync()
        val aDir = File(folder, "devices/${a.db.stateGet("device_id")}")
        val hidden = File(base, "a-hidden")
        assertTrue(aDir.renameTo(hidden))
        val first = b.sync()
        assertEquals(1, first.pending)
        assertEquals(0, b.count("SELECT COUNT(*) FROM item_notes").toInt())
        assertTrue(hidden.renameTo(aDir))
        val second = b.sync()
        assertEquals(0, second.pending)
        assertEquals(1, b.count("SELECT COUNT(*) FROM item_notes").toInt())
        assertEquals("interesting paragraph", b.text("SELECT body FROM item_notes WHERE item_id = 'note-1'"))
        assertEquals("note", b.text("SELECT item_type FROM library_items WHERE item_id = 'note-1'"))
    }

    @Test
    fun noteAndHighlightAndTagsSync() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.addNote("note-1", doc, "body text", page = 2)
        a.addHighlight("hl-1", doc)
        a.exec(
            "INSERT INTO tags(tag_id, name, color, created_at, updated_at) VALUES('tag-1', 'to-read', '#ff8800', 't', 't')",
        )
        a.exec("INSERT INTO item_tags(item_id, tag_id, added_at) VALUES(?, 'tag-1', 't')", doc)
        a.sync()
        b.sync()
        assertEquals("body text", b.text("SELECT body FROM item_notes WHERE item_id = 'note-1'"))
        assertEquals(2, (b.text("SELECT page FROM item_notes WHERE item_id = 'note-1'"))!!.toInt())
        assertEquals("highlighted words", b.text("SELECT quote_exact FROM item_annotations WHERE item_id = 'hl-1'"))
        assertEquals("to-read", b.text("SELECT name FROM tags WHERE tag_id = 'tag-1'"))
        assertEquals(1, b.count("SELECT COUNT(*) FROM item_tags WHERE item_id = ?", doc).toInt())
        // 书在书架查询里不混入笔记、高亮。
        assertEquals(1, b.count("SELECT COUNT(*) FROM library_items WHERE item_type NOT IN ('note','annotation')").toInt())
        assertEquals(0, b.sync().exported)
    }

    @Test
    fun trashedNoteSyncsAndEditedNoteSurvivesDelete() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.addNote("note-1", doc, "original body")
        a.sync()
        b.sync()
        // b 先改正文(还没发出去),a 删(进回收站,删的时候没看到 b 的新正文):笔记留着。
        b.exec("UPDATE item_notes SET body = 'edited before seeing the delete' WHERE item_id = 'note-1'")
        Thread.sleep(5)
        a.exec("UPDATE library_items SET deleted_at = '2026-10-02T00:00:00Z' WHERE item_id = 'note-1'")
        a.sync()
        b.sync()
        a.sync()
        for (d in listOf(a, b)) {
            assertNull(d.text("SELECT deleted_at FROM library_items WHERE item_id = 'note-1'"))
            assertEquals("edited before seeing the delete", d.text("SELECT body FROM item_notes WHERE item_id = 'note-1'"))
        }
    }

    @Test
    fun trashedNoteStaysTrashedWhenNobodyEdited() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.addNote("note-1", doc, "original body")
        a.sync()
        b.sync()
        a.exec("UPDATE library_items SET deleted_at = '2026-10-02T00:00:00Z' WHERE item_id = 'note-1'")
        a.sync()
        b.sync()
        for (d in listOf(a, b)) {
            assertNotNull(d.text("SELECT deleted_at FROM library_items WHERE item_id = 'note-1'"))
            assertEquals(1, d.count("SELECT COUNT(*) FROM item_notes").toInt())
        }
    }

    @Test
    fun concurrentlyEditedNoteKeepsBothBodies() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.addNote("note-1", doc, "original body")
        a.sync()
        b.sync()
        // 两台设备各自改正文,谁也没看过谁的:两份都留。
        a.exec("UPDATE item_notes SET body = 'edit from a' WHERE item_id = 'note-1'")
        Thread.sleep(5)
        b.exec("UPDATE item_notes SET body = 'edit from b' WHERE item_id = 'note-1'")
        a.sync()
        b.sync()
        a.sync()
        b.sync()
        for (d in listOf(a, b)) {
            assertEquals(2, d.count("SELECT COUNT(*) FROM item_notes").toInt())
            assertEquals("edit from b", d.text("SELECT body FROM item_notes WHERE item_id = 'note-1'"))
            val copy = d.text("SELECT body FROM item_notes WHERE item_id <> 'note-1'")!!
            assertTrue(copy.contains("同步冲突副本"))
            assertTrue(copy.contains("edit from a"))
        }
        val copyIdA = a.text("SELECT item_id FROM item_notes WHERE item_id <> 'note-1'")
        val copyIdB = b.text("SELECT item_id FROM item_notes WHERE item_id <> 'note-1'")
        assertEquals(copyIdA, copyIdB)
    }

    @Test
    fun conversationMessagesAndMemoriesSync() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.addConversation("conv-main-1", doc)
        a.addMessage("m1", "conv-main-1", 1, "user", "what is this paper about?", "0001")
        a.addMessage("m2", "conv-main-1", 2, "assistant", "It is about quantum chemistry.", "0002")
        a.addMemory("mem-1", doc, "user prefers concise answers")
        a.sync()
        b.sync()
        assertEquals("Chat about the book", b.text("SELECT title FROM ask_conversations WHERE conversation_id = 'conv-main-1'"))
        assertEquals("open", b.text("SELECT status FROM ask_conversations WHERE conversation_id = 'conv-main-1'"))
        assertEquals(2, b.count("SELECT COUNT(*) FROM ask_conversation_messages").toInt())
        assertEquals("what is this paper about?", b.text("SELECT text FROM ask_conversation_messages WHERE message_id = 'm1'"))
        assertEquals("user prefers concise answers", b.text("SELECT text FROM ask_memories WHERE memory_id = 'mem-1'"))
        assertEquals(0, b.sync().exported)
        // 两台设备各自追加消息:都留下,seq 由 order_key 在本机排。
        a.addMessage("m3", "conv-main-1", 3, "user", "thanks", "0003")
        Thread.sleep(5)
        b.addMessage("m4", "conv-main-1", 3, "user", "one more question", "0004")
        a.sync()
        b.sync()
        a.sync()
        for (d in listOf(a, b)) {
            assertEquals(4, d.count("SELECT COUNT(*) FROM ask_conversation_messages").toInt())
            val order = d.text(
                "SELECT group_concat(message_id, ',') FROM (SELECT message_id FROM ask_conversation_messages ORDER BY seq)",
            )
            assertEquals("m1,m2,m3,m4", order)
        }
    }

    @Test
    fun deletedConversationComesBackWhenChatContinues() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.addConversation("conv-main-1", doc)
        a.addMessage("m1", "conv-main-1", 1, "user", "hello", "0001")
        a.sync()
        b.sync()
        // a 删了对话;b 在删除之后又接着聊:整个对话连同以前的消息回来。
        a.exec("DELETE FROM ask_conversations WHERE conversation_id = 'conv-main-1'")
        a.sync()
        b.sync()
        assertEquals(0, b.count("SELECT COUNT(*) FROM ask_conversations").toInt())
        assertEquals(0, b.count("SELECT COUNT(*) FROM ask_conversation_messages").toInt())
        Thread.sleep(5)
        b.addConversation("conv-main-1", doc)
        b.addMessage("m2", "conv-main-1", 2, "user", "hello again", "0002")
        b.sync()
        a.sync()
        b.sync()
        for (d in listOf(a, b)) {
            assertEquals(1, d.count("SELECT COUNT(*) FROM ask_conversations").toInt())
            assertEquals(2, d.count("SELECT COUNT(*) FROM ask_conversation_messages").toInt())
        }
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
    fun joiningDeviceKeepsItsOwnBooksAndMerges() {
        val a = device("a")
        val b = device("b")
        a.addBook(doc, job, upload, "succeeded")
        a.sync()
        // b 加入之前就有同一本书(本机导入):不因为对方而丢,内容合并。
        b.addBook(doc, "20261001000000-cccccc", "20261001000000-dddddd", "succeeded")
        b.exec("UPDATE item_files SET reading_status = 'reading' WHERE file_id = ?", doc)
        b.sync()
        a.sync()
        for (d in listOf(a, b)) {
            assertEquals("Book", d.text("SELECT title FROM item_references WHERE item_id = ?", doc))
            assertEquals("reading", d.text("SELECT reading_status FROM item_files WHERE file_id = ?", doc))
        }
        assertEquals(0, b.sync().pending)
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
