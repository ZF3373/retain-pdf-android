package com.retainpdf.android

import com.retainpdf.android.data.BookNotes
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.ui.NoteFilter
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BookNotesTest {
    private val base = Files.createTempDirectory("retain-notes").toFile()
    private val folder = File(base, "shared").apply { mkdirs() }
    private val a = TestDevice(base, "a", folder)
    private val b = TestDevice(base, "b", folder)
    private val id = "a".repeat(64)
    private val notes = BookNotes(JdbcSql(a.connection))
    private val other = BookNotes(JdbcSql(b.connection))

    init {
        a.addBook(id, "20261001000000-aaaaaa", "20261001000000-bbbbbb", "succeeded")
        a.addNote("n", id, "读后思考", 3)
    }

    @After fun close() {
        a.close()
        b.close()
        base.deleteRecursively()
    }

    @Test fun searchDistinguishesQuotesNotesAndBookTitles() {
        val row = notes.list(id).single().copy(bookTitle = "Paper Title")
        assertEquals(BookPane.TRANSLATED, row.pane)
        assertEquals(2, row.pageIdx)
        assertTrue(NoteFilter.NOTES.matches(row, " 思考 ", false))
        assertTrue(NoteFilter.ALL.matches(row, "QUOTED", false))
        assertTrue(NoteFilter.ALL.matches(row, "title", true))
        assertFalse(NoteFilter.ALL.matches(row, "title", false))
        assertFalse(NoteFilter.NOTES.matches(row.copy(note = "  "), "", true))
        assertFalse(NoteFilter.IMPORTANT.matches(row, "", true))
        assertTrue(NoteFilter.IMPORTANT.matches(row.copy(important = true), "思考", false))
        assertTrue(notes.list("other").isEmpty())
        a.exec("UPDATE library_items SET deleted_at='t' WHERE item_id=?", id)
        assertTrue(notes.list().isEmpty())
        assertFalse(notes.trash(row, "now"))
    }

    @Test fun editsAndTrashRoundTripWithUnchangedLocationAndExcerpt() {
        a.sync()
        assertEquals(0, b.sync().pending)
        val before = notes.list().single()
        assertTrue(notes.edit(before, "Recheck", true, "2026-10-02T10:00:00Z"))
        assertEquals(1L, a.count("SELECT count(*) FROM sync_dirty WHERE kind='book_note'"))
        a.sync()
        assertEquals(0, b.sync().pending)
        val saved = other.list().single()
        assertEquals(before.copy(important = true, note = "Recheck"), saved)
        assertTrue(other.edit(saved, "", false, "2026-10-03T10:00:00Z"))
        b.sync()
        a.sync()
        val cleared = notes.list().single()
        assertEquals(before.copy(note = ""), cleared)
        assertTrue(notes.trash(cleared, "2026-10-04T10:00:00Z"))
        a.sync()
        b.sync()
        assertTrue(other.list().isEmpty())
        assertEquals(1L, b.count("SELECT count(*) FROM item_notes WHERE item_id='n'"))
    }

    @Test fun staleEditsAndDeletionDoNotOverwriteIncomingChanges() {
        a.sync()
        b.sync()
        val before = notes.list().single()
        assertTrue(other.edit(other.list().single(), "remote", true, "2026-10-02T10:00:00Z"))
        b.sync()
        a.sync()
        assertFalse(notes.edit(before, "draft", false, "later"))
        assertFalse(notes.trash(before, "later"))
        val current = notes.list().single()
        assertEquals("remote", current.note)
        assertTrue(current.important)
        assertFalse(notes.trash(current.copy(documentId = "other"), "later"))
        assertFalse(notes.trash(current.copy(quoteText = "different"), "later"))
        assertTrue(notes.trash(current, "later"))
        assertFalse(notes.edit(current, "draft", true, "later"))
        assertTrue(notes.list().isEmpty())
    }

    @Test fun noteWithoutAQuoteCannotLoseItsOnlyText() {
        a.exec("UPDATE item_notes SET quote_exact='', block_id='anchor', point_x=0.1, point_y=0.9")
        val row = notes.list().single()
        assertThrows(IllegalArgumentException::class.java) { notes.edit(row, "  ", false, "t") }
        assertTrue(notes.edit(row, "updated", true, "t"))
        assertEquals(1L, a.count("SELECT count(*) FROM item_notes WHERE block_id='anchor' AND point_x=0.1 AND point_y=0.9"))
    }
}
