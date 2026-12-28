package com.retainpdf.android

import com.retainpdf.android.data.BookHighlights
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.HighlightRect
import com.retainpdf.android.data.decodeHighlightRects
import com.retainpdf.android.data.TranslationIssue
import com.retainpdf.android.data.translationPdf
import com.retainpdf.android.ui.ReaderHighlights
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BookHighlightsTest {
    private val base = Files.createTempDirectory("retain-highlights").toFile()
    private val folder = File(base, "shared").apply { mkdirs() }
    private val a = TestDevice(base, "a", folder)
    private val b = TestDevice(base, "b", folder)
    private val id = "a".repeat(64)
    private val job = "20261001000000-aaaaaa"
    private val store = BookHighlights(JdbcSql(b.connection))
    private val primary = "jobs/$job/rendered/book-translated.pdf"
    private val previous = "jobs/$job/rendered/old.pdf"

    private fun output(device: TestDevice = b) = checkNotNull(JdbcSql(device.connection).translationPdf(device.root, job))

    private fun withTranslation() {
        b.addBook(id, job, "20261001000000-bbbbbb", "succeeded")
        b.addHighlight("translated", id)
        b.write(previous, "%PDF previous".toByteArray())
    }

    private fun manifest(json: String) {
        b.exec("INSERT OR REPLACE INTO artifacts(job_id, artifacts_json) VALUES(?,?)", job, json)
    }

    @After fun close() {
        a.close()
        b.close()
        base.deleteRecursively()
    }

    @Test fun readsOnlyUsableNormalizedRectangles() {
        val valid = """{"x":0.125,"y":0.25,"w":0.75,"h":0.125}"""
        val bad = listOf("null", "{}", "42", valid.replace("0.125", "-0.1"),
            valid.replace("0.75", "0"), valid.replace("0.75", "0.91"), valid.replace("0.25", "1"),
            valid.replace("0.75", "\"0.75\""), valid.replace("0.75", "1e99"))
        assertEquals(listOf(HighlightRect(0.125f, 0.25f, 0.75f, 0.125f)),
            decodeHighlightRects("[${bad.joinToString()},$valid]"))
        for (input in listOf("[]", "", "oops", "[{", "$valid", " ".repeat(140000) + "[$valid]")) {
            assertTrue(decodeHighlightRects(input).isEmpty())
        }
    }

    @Test fun syncedHighlightsStayInTheirOwnPaneAndDisappearAfterDeletion() {
        a.addBook(id, job, "20261001000000-bbbbbb", "succeeded")
        a.addHighlight("h1", id)
        a.addHighlight("h2", id)
        a.exec("UPDATE item_annotations SET pane='source', page=3 WHERE item_id='h2'")
        a.sync()
        assertEquals(0, b.sync().pending)
        val dirty = b.count("SELECT count(*) FROM sync_dirty")
        assertTrue(store.list("other", b.root, output()).isEmpty())
        val loaded = ReaderHighlights(store.list(id, b.root, output()))
        assertEquals(listOf("h1", "h2"), loaded.items.map { it.id })
        assertEquals("highlighted words", loaded.page(BookPane.TRANSLATED, 0).single().quote)
        assertEquals(HighlightRect(0.1f, 0.2f, 0.5f, 0.03f), loaded.page(BookPane.SOURCE, 2).single().rects.single())
        assertTrue(loaded.page(BookPane.SOURCE, 0).isEmpty())
        assertTrue(loaded.page(BookPane.TRANSLATED, 2).isEmpty())
        assertEquals(dirty, b.count("SELECT count(*) FROM sync_dirty"))
        a.exec("UPDATE library_items SET deleted_at='t' WHERE item_id='h1'")
        a.sync()
        b.sync()
        assertEquals("h2", store.list(id, b.root, null).single().id)
    }

    @Test fun versionForeignKeyMissingAfterSyncNeverActsAsUnversioned() {
        a.addBook(id, job, "20261001000000-bbbbbb", "succeeded")
        a.addHighlight("versioned", id)
        a.exec("INSERT INTO translation_versions(version_id, document_id, created_at) VALUES('v1', ?, 't')", id)
        a.exec("UPDATE item_annotations SET translation_version_id='v1'")
        assertTrue(BookHighlights(JdbcSql(a.connection)).list(id, a.root, output(a)).single().unknownVersion)
        a.sync()
        assertEquals(0, b.sync().pending)
        assertNull(b.text("SELECT translation_version_id FROM item_annotations"))
        assertEquals("v1", b.text("SELECT target FROM sync_missing_refs WHERE row_id='versioned'"))
        val item = store.list(id, b.root, output()).single()
        assertTrue(item.unknownVersion)
        assertTrue(item.rects.isEmpty())
        assertEquals("highlighted words", item.quote)
    }

    @Test fun multipleOrMismatchedTranslationJobsBlockOnlyTranslatedRectangles() {
        b.addBook(id, job, "20261001000000-bbbbbb", "succeeded")
        b.addHighlight("translated", id)
        b.addHighlight("source", id)
        b.exec("UPDATE item_annotations SET pane='source' WHERE item_id='source'")
        fun blocked(opened: String?) {
            val list = ReaderHighlights(store.list(id, b.root, opened?.let { output().copy(jobId = it) }))
            assertTrue(list.page(BookPane.TRANSLATED, 0).isEmpty())
            assertEquals("source", list.page(BookPane.SOURCE, 0).single().id)
        }
        blocked(null)
        blocked("different")
        b.exec("UPDATE item_files SET active_job_id='different'")
        blocked(job)
        b.exec("UPDATE item_files SET active_job_id=NULL")
        assertFalse(store.list(id, b.root, output()).any { it.unknownVersion })
        b.exec("""INSERT INTO jobs(job_id,document_id,status,created_at,updated_at,command_json,request_json,log_tail_json)
            VALUES('other',?,'succeeded','t','t','[]','{}','[]')""", id)
        blocked(job)
        blocked("other")
    }

    @Test fun fallbackPdfRemainsReadableButCannotReceiveOrJumpToTranslatedMarks() {
        withTranslation()
        b.addHighlight("source", id)
        b.exec("UPDATE item_annotations SET pane='source' WHERE item_id='source'")
        manifest("""{"output_pdf":"$primary","previous_output_pdf":"$previous"}""")
        val current = output()
        assertEquals(File(b.root, primary), current.file)
        assertNull(current.issue)
        assertTrue(current.file.delete())
        val fallback = output()
        assertEquals(File(b.root, previous), fallback.file)
        assertEquals(TranslationIssue.PREVIOUS_PDF, fallback.issue)
        for (opened in listOf(current, fallback, null)) {
            val loaded = ReaderHighlights(store.list(id, b.root, opened))
            val blocked = loaded.items.single { it.id == "translated" }
            assertTrue(blocked.unknownVersion && blocked.rects.isEmpty())
            assertEquals("highlighted words", blocked.quote)
            assertTrue(loaded.page(BookPane.TRANSLATED, 0).isEmpty())
            assertEquals("source", loaded.page(BookPane.SOURCE, 0).single().id)
        }
        // 旧文件后来被登记成当前文件，也不能给已打开的旧窗口补画坐标。
        b.exec("DELETE FROM job_artifact_entries WHERE artifact_key='translated_pdf'")
        manifest("""{"output_pdf":"$previous"}""")
        assertTrue(store.list(id, b.root, fallback).single { it.id == "translated" }.unknownVersion)
        assertTrue(store.list(id, b.root, output()).none { it.unknownVersion })
    }

    @Test fun registeredAndManifestOutputsMustAgreeAndBeReady() {
        withTranslation()
        val registered = output()
        assertFalse(store.list(id, b.root, registered).single().unknownVersion)
        manifest("""{"output_pdf":"{{data_root}}/$primary","previous_output_pdf":"$previous"}""")
        assertEquals(registered, output())
        for (json in listOf(
            """{"output_pdf":"$previous"}""", """{"previous_output_pdf":"$primary"}""",
            """{"output_pdf":"../missing.pdf"}""", """{"output_pdf":"bad\u0000path"}""", "{",
        )) {
            manifest(json)
            val ambiguous = output()
            assertEquals(registered.file, ambiguous.file)
            assertTrue(store.list(id, b.root, ambiguous).single().unknownVersion)
            assertTrue(store.list(id, b.root, registered).single().unknownVersion)
        }
        manifest("""{"output_pdf":"$primary"}""")
        b.exec("UPDATE job_artifact_entries SET ready=0 WHERE artifact_key='translated_pdf'")
        assertEquals(TranslationIssue.UNKNOWN_VERSION, output().issue)
        b.exec("DELETE FROM job_artifact_entries WHERE artifact_key='translated_pdf'")
        assertEquals(registered, output())
        assertFalse(store.list(id, b.root, output()).single().unknownVersion)
    }

    @Test fun refreshRejectsNewGenerationOrChangedPathInSameJob() {
        withTranslation()
        val opened = output()
        b.exec("UPDATE jobs SET run_generation=run_generation+1 WHERE job_id=?", job)
        assertEquals(TranslationIssue.FILE_CHANGED, store.list(id, b.root, opened).single().translationIssue)
        val next = output()
        assertFalse(store.list(id, b.root, next).single().unknownVersion)
        b.exec("UPDATE job_artifact_entries SET relative_path=? WHERE artifact_key='translated_pdf'", previous)
        assertTrue(store.list(id, b.root, next).single().unknownVersion)
        assertFalse(store.list(id, b.root, output()).single().unknownVersion)
    }

    @Test fun chosenVersionAndMessageMetadataAreNotProofOfRenderedVersion() {
        withTranslation()
        b.exec("INSERT INTO translation_versions(version_id, document_id, created_at) VALUES('v1', ?, 't')", id)
        b.exec("UPDATE item_files SET chosen_version_id='v1'")
        b.addConversation("chat", id)
        b.addMessage("m", "chat", 1, "user", "sample", "1")
        b.exec("UPDATE ask_conversation_messages SET document_id=?,job_id=?,version_id='v1',pane='translated'", id, job)
        assertTrue(store.list(id, b.root, output()).single().unknownVersion)
        b.exec("UPDATE item_annotations SET translation_version_id='v1'")
        val dirty = b.count("SELECT count(*) FROM sync_dirty")
        val mark = store.list(id, b.root, output()).single()
        assertTrue(mark.unknownVersion && mark.rects.isEmpty())
        assertEquals(dirty, b.count("SELECT count(*) FROM sync_dirty"))
    }

    @Test fun tabletCreationAndSoftDeleteRoundTripWithoutChangingDesktopRows() {
        a.addBook(id, job, "20261001000000-bbbbbb", "succeeded")
        a.addHighlight("desktop", id)
        a.exec("UPDATE item_annotations SET pane='source'")
        a.sync()
        b.sync()
        val desktop = store.list(id, b.root, output()).single()
        assertFalse(desktop.removable)
        assertThrows(IllegalArgumentException::class.java) { store.removeSource(id, desktop, "t") }
        assertFalse(store.addSource(id, 0, desktop.quote, desktop.rects, "duplicate", "t"))
        val boxes = listOf(HighlightRect(0.2f, 0.24f, 0.5f, 0.02f), HighlightRect(0.2f, 0.32f, 0.1f, 0.02f))
        assertTrue(store.addSource(id, 1, "First line and second line", boxes, "sample", "t"))
        assertFalse(store.addSource(id, 1, "First line and second line", boxes, "again", "t"))
        val mark = store.list(id, b.root, output()).single { it.removable }
        assertEquals(1, mark.page)
        assertEquals(boxes, mark.rects)
        assertEquals(1L, b.count("SELECT count(*) FROM sync_dirty WHERE kind='book_highlight'"))
        b.sync()
        assertEquals(0, a.sync().pending)
        val other = BookHighlights(JdbcSql(a.connection))
        assertEquals(listOf(desktop, mark), other.list(id, a.root, output(a)))
        store.removeSource("wrong-book", mark, "t")
        assertEquals(2, store.list(id, b.root, output()).size)
        store.removeSource(id, mark, "later")
        b.sync()
        a.sync()
        assertEquals(listOf(desktop), other.list(id, a.root, output(a)))
        assertEquals(1L, a.count("SELECT count(*) FROM item_annotations WHERE item_id=?", mark.id))
    }

    @Test fun invalidDraftCannotLeaveOrphanItems() {
        b.addBook(id, job, "20261001000000-bbbbbb", "succeeded")
        val rect = HighlightRect(0.05f, 0.2f, 0.3f, 0.02f)
        for (boxes in listOf(emptyList(), listOf(rect, rect.copy(w = -1f)), listOf(rect.copy(y = 1.5f)))) {
            assertThrows(IllegalArgumentException::class.java) { store.addSource(id, 0, "quote", boxes, "bad", "t") }
        }
        assertEquals(0L, b.count("SELECT count(*) FROM library_items WHERE item_type='annotation'"))
        assertEquals(0L, b.count("SELECT count(*) FROM sync_dirty WHERE kind='book_highlight'"))
    }
}
