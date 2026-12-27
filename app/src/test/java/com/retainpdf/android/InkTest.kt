package com.retainpdf.android

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.InkEdit
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkPoint
import com.retainpdf.android.data.InkStore
import com.retainpdf.android.data.InkStroke
import com.retainpdf.android.data.db.Schema
import com.retainpdf.android.data.db.SyncSchema
import com.retainpdf.android.ui.InkHistory
import com.retainpdf.android.ui.hit
import com.retainpdf.android.ui.inkPoint
import com.retainpdf.android.ui.offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager

class InkTest {
    private val page = InkPage("first", BookPane.SOURCE, "", 0)
    private val dot = InkStroke(1, 0xff2254bc.toInt(), 0.003f, listOf(InkPoint(0.25f, 0.5f)))
    private val line = InkStroke(2, 0xffd1313d.toInt(), 0.0055f,
        listOf(InkPoint(0.1f, 0.1f, 0.45f), InkPoint(0.9f, 0.9f, 1.5f)))

    @Test fun coordinatesFollowPageSizeAndStayInside() {
        val size = IntSize(800, 1600)
        val point = Offset(200f, 800f).inkPoint(size, 0.7f)
        assertEquals(InkPoint(0.25f, 0.5f, 0.7f), point)
        assertEquals(Offset(100f, 400f), point.offset(IntSize(400, 800)))
        assertEquals(InkPoint(1f, 0f), Offset(810f, -3f).inkPoint(size, 1f))
    }

    @Test fun eraseCrossingBetweenSamplesAndDots() {
        val size = IntSize(1000, 2000)
        assertTrue(line.hit(Offset(300f, 1000f), Offset(700f, 1000f), size, 8f))
        assertTrue(dot.hit(Offset(258f, 1000f), Offset(258f, 1000f), size, 8f))
        assertFalse(dot.hit(Offset(250f, 1012f), Offset(250f, 1024f), size, 8f))
        assertFalse(line.hit(Offset(1f, 2f), Offset(40f, 80f), size, 8f))
    }

    @Test fun eraseUndoAndNewBranchPreserveOrder() {
        val history = InkHistory(listOf(dot, line))
        val erased = InkEdit(listOf(dot, line), true)
        history.add(erased)
        assertTrue(history.strokes.isEmpty())
        assertEquals(erased.reversed(), history.undo())
        assertEquals(listOf(dot, line), history.strokes)
        assertEquals(erased, history.redo())
        history.undo()
        history.add(InkEdit(listOf(dot.copy(seq = history.nextSeq)), false))
        assertNull(history.redo())
        assertEquals(listOf(1, 2, 3), history.strokes.map { it.seq })
        history.undo()
        assertFalse(history.canUndo)
        assertTrue(history.canRedo)
    }

    @Test fun sqliteRoundTripIsLocalAndScopedToDocumentPaneJobAndPage() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val sql = JdbcSql(connection)
            sql.exec("PRAGMA foreign_keys=ON")
            for (statement in Schema.createStatements(false) + SyncSchema.CREATE_STATEMENTS + SyncSchema.triggerStatements()) {
                sql.exec(statement)
            }
            for (id in listOf("first", "second")) {
                sql.exec("INSERT INTO library_items(item_id,item_type,created_at,updated_at) VALUES(?,'reference','','')", listOf(id))
            }
            sql.exec("DELETE FROM sync_dirty")
            val store = InkStore(sql)
            val translation = page.copy(pane = BookPane.TRANSLATED, jobId = "a")
            store.save(page, InkEdit(listOf(dot), false))
            store.save(page, InkEdit(listOf(line), false))
            store.save(translation, InkEdit(listOf(dot), false))
            assertEquals(listOf(dot, line), InkStore(sql).load(page))
            assertTrue(store.load(page.copy(index = 1)).isEmpty())
            assertTrue(store.load(page.copy(documentId = "second")).isEmpty())
            assertTrue(store.load(page.copy(pane = BookPane.TRANSLATED)).isEmpty())
            assertTrue(store.load(translation.copy(jobId = "b")).isEmpty())
            val erased = InkEdit(listOf(dot), true)
            store.save(page, erased)
            assertEquals(listOf(line), store.load(page))
            assertEquals(listOf(dot), store.load(translation))
            store.save(page, erased.reversed())
            assertEquals(listOf(dot, line), store.load(page))
            assertTrue(sql.query("SELECT * FROM sync_dirty").rows.isEmpty())
            sql.exec("DELETE FROM library_items WHERE item_id = 'first'")
            assertTrue(sql.query("SELECT * FROM local_ink_strokes").rows.isEmpty())
        }
    }
}
