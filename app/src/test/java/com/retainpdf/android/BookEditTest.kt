package com.retainpdf.android

import com.retainpdf.android.data.BookEdit
import com.retainpdf.android.data.editBooks
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BookEditTest {
    private val base = Files.createTempDirectory("retain-book-edit").toFile()
    private val folder = File(base, "shared").apply { mkdirs() }
    private val a = TestDevice(base, "a", folder)
    private val b = TestDevice(base, "b", folder)
    private val sql = JdbcSql(a.connection)
    private val ids = linkedSetOf("a".repeat(64), "b".repeat(64))
    private val now = "2026-10-02T10:00:00Z"
    private val add = BookEdit.Membership("col-one", true)

    init {
        ids.forEachIndexed { i, id ->
            a.addBook(id, "20261001000000-aaaaa$i", "20261001000000-bbbbb$i", "succeeded")
        }
        a.exec("INSERT INTO collections(collection_id, name, created_at) VALUES('col-one', 'One', ?)", now)
    }

    @After fun close() {
        a.close()
        b.close()
        base.deleteRecursively()
    }

    @Test fun batchUpdatesSyncAndRemovingMembershipKeepsBooks() {
        sql.editBooks(ids, add, now)
        sql.editBooks(ids, BookEdit.Status("done"), now)
        a.sync()
        assertEquals(0, b.sync().pending)
        assertEquals(2L, b.count("SELECT count(*) FROM collection_items WHERE collection_id='col-one'"))
        assertEquals(2L, b.count("SELECT count(*) FROM item_files WHERE reading_status='done'"))
        sql.editBooks(ids, add.copy(member = false), now)
        a.sync()
        assertEquals(0, b.sync().pending)
        assertEquals(0L, b.count("SELECT count(*) FROM collection_items"))
        assertEquals(2L, b.count("SELECT count(*) FROM item_files"))
    }

    @Test fun repeatingEditsPreservesTimestampsAndUnselectedBooks() {
        val one = setOf(ids.first())
        for (time in listOf(now, "2026-10-03T10:00:00Z")) {
            sql.editBooks(one, add, time)
            sql.editBooks(one, BookEdit.Status("reading"), time)
        }
        assertEquals(now, a.text("SELECT added_at FROM collection_items"))
        assertEquals(now, a.text("SELECT updated_at FROM item_files WHERE reading_status='reading'"))
        assertEquals(1L, a.count("SELECT count(*) FROM collection_items"))
        assertEquals("unread", a.text("SELECT reading_status FROM item_files WHERE item_id=?", ids.last()))
    }

    @Test fun staleSelectionRollsBackAllChanges() {
        a.exec("UPDATE library_items SET deleted_at=? WHERE item_id=?", now, ids.last())
        assertThrows(IllegalStateException::class.java) { sql.editBooks(ids, add, now) }
        assertThrows(IllegalStateException::class.java) { sql.editBooks(ids, BookEdit.Status("done"), now) }
        assertEquals(0L, a.count("SELECT count(*) FROM collection_items"))
        assertEquals(2L, a.count("SELECT count(*) FROM item_files WHERE reading_status='unread'"))
        a.exec("DELETE FROM collections")
        assertThrows(IllegalStateException::class.java) { sql.editBooks(setOf(ids.first()), add, now) }
        assertThrows(IllegalArgumentException::class.java) { BookEdit.Status("invalid") }
    }
}
