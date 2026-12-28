package com.retainpdf.android

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.InkEdit
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkPoint
import com.retainpdf.android.data.InkRecordings
import com.retainpdf.android.data.InkStore
import com.retainpdf.android.data.InkStroke
import com.retainpdf.android.data.db.Schema
import com.retainpdf.android.data.db.SyncSchema
import com.retainpdf.android.ui.InkHistory
import com.retainpdf.android.ui.InkBrush
import com.retainpdf.android.ui.Nib
import com.retainpdf.android.ui.PendingPhoto
import com.retainpdf.android.ui.decodeBrushes
import com.retainpdf.android.ui.encodeBrushes
import com.retainpdf.android.ui.inside
import com.retainpdf.android.ui.hit
import com.retainpdf.android.ui.inkColors
import com.retainpdf.android.ui.inkPoint
import com.retainpdf.android.ui.offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager
import java.io.ByteArrayOutputStream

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

    @Test fun penParametersAffectPressureMillimetresAndFlow() {
        val pen = InkBrush()
        assertEquals(0xff000000.toInt(), inkColors.getValue("黑色"))
        assertEquals(0xffff0000.toInt(), inkColors.getValue("红色"))
        assertEquals("0.55 mm", pen.widthLabel)
        assertEquals(0.55f / 210, pen.relativeWidth(595), 0.00001f)
        assertEquals(pen.relativeWidth(595), pen.relativeWidth(1190) * 2)
        assertEquals(1f, pen.copy(sensitivity = 0).pressure(0.1f))
        assertEquals(0.55f, pen.pressure(0.1f), 0.00001f)
        assertEquals(1.6f, pen.pressure(2f))
        assertTrue((pen.strokeColor ushr 24) > (pen.copy(flow = 10).strokeColor ushr 24))
        assertTrue((pen.strokeColor ushr 24) > (Nib.HIGHLIGHTER.defaultBrush().strokeColor ushr 24))
        assertEquals(0xffff0000.toInt(), pen.strokeColor)
        assertEquals(0xff000000.toInt(), pen.copy(color = inkColors.getValue("黑色")).strokeColor)
        val a = InkPoint(0.1f, 0.1f)
        val b = InkPoint(0.8f, 0.8f)
        assertEquals(b, pen.filtered(null, b, false))
        assertEquals(b, pen.filtered(a, b, true))
        assertTrue(pen.filtered(a, b, false).x > pen.copy(flow = 0).filtered(a, b, false).x)
        assertTrue(pen.filtered(a, b, false).x > pen.copy(stability = 100).filtered(a, b, false).x)
    }

    @Test fun caseRoundTripRetainsAllBrushParametersAndSkipsInvalidEntries() {
        val brushes = listOf(InkBrush(color = 0xffa40203.toInt(), width = 121, sensitivity = 0, flow = 17),
            Nib.PENCIL.defaultBrush(), Nib.HIGHLIGHTER.defaultBrush())
        assertEquals(brushes, decodeBrushes(encodeBrushes(brushes + brushes)))
        assertEquals(brushes, decodeBrushes(encodeBrushes(brushes).replaceFirst("[", "[[\"OLD\"],")))
        assertTrue(decodeBrushes("invalid").isEmpty())
    }

    @Test fun loadedHistoryIsBoundedAndCanUndoWithoutNewInk() {
        val history = InkHistory((1..70).map { dot.copy(seq = it) }, restore = true)
        assertTrue(history.canUndo)
        repeat(64) { history.undo() }
        assertNull(history.undo())
        assertEquals(6, history.strokes.size)
        history.redo()
        assertEquals(7, history.strokes.last().seq)
    }

    @Test fun frameContainsOnlyWholeStrokesAndPhotoStaysOnPage() {
        val rect = Rect(0.1f, 0.1f, 0.6f, 0.6f)
        assertTrue(dot.inside(rect))
        assertFalse(line.inside(rect))
        val photo = PendingPhoto(byteArrayOf(1, 2, 3), 0.5f)
            .place(9, Offset(1000f, 10f), IntSize(1000, 500))
        assertTrue(photo.inside(Rect(0f, 0f, 1f, 1f)))
        assertEquals(0.45f, photo.points.last().y, 0.00001f)
        assertFalse(photo.hit(Offset.Zero, Offset(1000f, 0f), IntSize(1000, 500), 20f))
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
            val photo = line.copy(seq = 3, photo = byteArrayOf(1, 2, 3))
            val insert = InkEdit(listOf(photo), false)
            store.save(page, insert)
            assertArrayEquals(photo.photo, store.load(page).last().photo)
            store.save(page, insert.reversed())
            assertTrue(sql.query("SELECT * FROM local_ink_photos").rows.isEmpty())
            store.save(page, insert)
            val recordings = InkRecordings(sql)
            val stream = ByteArray(600_000) { (it % 241).toByte() }
            recordings.save(translation, 7520L, stream.inputStream())
            assertTrue(recordings.list(page).isEmpty())
            assertTrue(recordings.list(translation.copy(jobId = "b")).isEmpty())
            val clip = recordings.list(translation).single()
            assertEquals(7520L, clip.duration)
            val out = ByteArrayOutputStream()
            recordings.writeTo(clip.id, out)
            assertArrayEquals(stream, out.toByteArray())
            assertTrue(sql.query("SELECT * FROM sync_dirty").rows.isEmpty())
            sql.exec("DELETE FROM library_items WHERE item_id = 'first'")
            assertTrue(sql.query("SELECT * FROM local_ink_strokes").rows.isEmpty())
            assertTrue(sql.query("SELECT * FROM local_ink_photos").rows.isEmpty())
            assertTrue(sql.query("SELECT * FROM local_ink_audio").rows.isEmpty())
            assertTrue(sql.query("SELECT * FROM local_ink_recordings").rows.isEmpty())
        }
    }
}
