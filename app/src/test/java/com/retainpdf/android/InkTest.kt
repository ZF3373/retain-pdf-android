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
import com.retainpdf.android.ui.InkStrokeBuilder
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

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
        assertEquals(1f, pen.pressure(0.5f))
        assertEquals(pen.pressure(1f), pen.pressure(1.5f))
        assertTrue(pen.pressure(0.25f) < 0.6f && pen.pressure(0.75f) > 1.5f)
        assertTrue(pen.widthFactor(0.1f, 1f, 0f) < pen.widthFactor(0.18f, 1f, 0f))
        assertTrue((0..100).map { pen.pressure(it / 100f) }.zipWithNext().all { (a, b) -> a <= b })
        val pencil = pen.copy(nib = Nib.PENCIL)
        assertTrue(pencil.pressure(0.25f) > pen.pressure(0.25f))
        assertTrue(pencil.pressure(0.75f) < pen.pressure(0.75f))
        assertTrue((pen.strokeColor ushr 24) > (pen.copy(flow = 10).strokeColor ushr 24))
        assertTrue((pen.strokeColor ushr 24) > (Nib.HIGHLIGHTER.defaultBrush().strokeColor ushr 24))
        assertEquals(0xffff0000.toInt(), pen.copy(flow = 100).strokeColor)
        assertEquals(0xff000000.toInt(), pen.copy(color = inkColors.getValue("黑色"), flow = 100).strokeColor)
    }

    private fun sampleLine(brush: InkBrush = InkBrush(), interval: Long = 16L, vertical: Boolean = false,
                           pxPerDp: Float = 1f, pressure: Float? = null): List<InkPoint> {
        val stroke = InkStrokeBuilder(brush, IntSize(500, 500), pxPerDp)
        for (i in 0..20) {
            val s = i * 6f * pxPerDp
            val at = if (vertical) Offset(10f, s) else Offset(s, 10f)
            stroke.add(at, i * interval, pressure, i == 20)
        }
        return stroke.points.toList()
    }

    @Test fun speedDirectionAndNibAffectTouchEvenWithoutPressure() {
        fun body(points: List<InkPoint>) = points[points.size / 2].pressure
        val slow = body(sampleLine(interval = 60L))
        val fast = body(sampleLine(interval = 4L))
        assertTrue(slow > fast * 2f)
        assertTrue(body(sampleLine(vertical = true)) > body(sampleLine()) + 0.3f)
        assertEquals(body(sampleLine()), body(sampleLine(pxPerDp = 0.5f)), 0.001f)
        assertEquals(body(sampleLine()), body(sampleLine(pxPerDp = 3f)), 0.001f)
        assertEquals(sampleLine(), sampleLine(pressure = 0f))
        val pencil = Nib.PENCIL.defaultBrush()
        assertTrue(body(sampleLine(pencil, 60)) < body(sampleLine(pencil, 4)) * 1.3f)
        assertTrue(sampleLine(Nib.HIGHLIGHTER.defaultBrush()).all { it.pressure == 1f })
    }

    @Test fun constantStylusDefaultsUseSpeedUntilRealPressureArrives() {
        for (raw in listOf(0f, 0.5f, 1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            for (interval in listOf(6L, 70L)) {
                assertEquals(sampleLine(interval = interval), sampleLine(interval = interval, pressure = raw))
            }
        }
        val stroke = InkStrokeBuilder(InkBrush(stability = 0, flow = 100), IntSize(500, 500), 1f)
        fun move(i: Int, raw: Float?) {
            stroke.add(Offset(24f * i, 100f), i * 12L, raw)
        }
        move(0, 1f)
        move(1, 1f)
        assertTrue(stroke.points.last().pressure < 0.7f)
        move(2, 0.2f)
        assertTrue(stroke.points.last().pressure < 0.5f)
        move(3, 1f)
        assertTrue(stroke.points.last().pressure > 1.4f)
        move(4, 0f)
        move(5, null)
        assertTrue(stroke.points.last().pressure > 1.6f)
    }

    @Test fun zeroSensitivityIsUniformForEveryPressureAndSpeed() {
        for (nib in Nib.entries) {
            val brush = nib.defaultBrush().copy(sensitivity = 0)
            for (raw in listOf(null, 0.1f, 0.5f, 1f)) {
                assertTrue(sampleLine(brush, 5L, pressure = raw).all { it.pressure == 1f })
                assertTrue(sampleLine(brush, 60L, vertical = true, pressure = raw).all { it.pressure == 1f })
            }
        }
    }

    @Test fun stabilityAndFlowLimitLagWithoutMovingEndpoints() {
        fun path(brush: InkBrush): List<InkPoint> {
            val stroke = InkStrokeBuilder(brush, IntSize(100, 100), 1f)
            stroke.add(Offset.Zero, 0L, 0.5f)
            stroke.add(Offset(2f, 0f), 10L, 0.8f)
            stroke.add(Offset(6f, 0f), 20L, 0f, true)
            return stroke.points.toList()
        }
        val pen = InkBrush()
        val normal = path(pen)
        assertTrue(normal[1].x > path(pen.copy(stability = 100))[1].x)
        assertTrue(normal[1].x > path(pen.copy(flow = 0))[1].x)
        assertTrue(normal[1].pressure > path(pen.copy(flow = 0))[1].pressure)
        assertEquals(0.02f, path(pen.copy(stability = 0, flow = 100))[1].x)
        assertEquals(0f, normal.first().x)
        assertEquals(0.06f, normal.last().x)
        val fast = sampleLine(pen.copy(stability = 100, flow = 0), interval = 4L)
        assertTrue(fast.any { it.x * 500 in 55f..60f })
    }

    @Test fun stabilityDampsSidewaysTremorAndWidthNoiseAtDifferentSpeeds() {
        for (interval in listOf(8L, 16L)) for (speed in listOf(0.1f, 0.8f)) {
            fun jitter(stability: Int): Pair<Double, Float> {
                val stroke = InkStrokeBuilder(InkBrush(stability = stability), IntSize(1000, 500), 1f)
                val deviations = mutableListOf<Double>()
                val widths = mutableListOf<Float>()
                // 1 dp 的左右偏移，10 Hz。取书写中的笔尖，不允许抬笔后才修正。
                for (time in 0L..1000L step interval) {
                    val at = Offset(20f + speed * time, 100f + sin(2 * PI * time / 100).toFloat())
                    stroke.add(at, time, null)
                    val last = stroke.points.last()
                    val offset = last.offset(IntSize(1000, 500))
                    assertTrue("lag at $stability%", (at - offset).getDistance() < 5f)
                    if (time >= 200) {
                        deviations += (offset.y - 100.0) * (offset.y - 100.0)
                        widths += last.pressure
                    }
                }
                return sqrt(deviations.average()) to (widths.max() - widths.min())
            }
            val off = jitter(0)
            val normal = jitter(50)
            val strong = jitter(100)
            val report = "interval=$interval speed=$speed, rms/width range: $off $normal $strong"
            println(report)
            assertTrue(report, normal.first < off.first * 0.55)
            assertTrue(report, strong.first < normal.first * 0.75)
            if (speed == 0.1f) assertTrue(report, normal.second < off.second * 0.4f)
        }
    }

    @Test fun stabilityKeepsCornersReversalsAndPressureAtDifferentZoomLevels() {
        val size = IntSize(500, 500)
        for (scale in listOf(0.5f, 1f, 3f)) {
            val stroke = InkStrokeBuilder(InkBrush(stability = 100), size, scale)
            for (i in 0..48) {
                val x = 10f + 2 * minOf(i, 16) - 2 * maxOf(0, i - 32)
                val y = 10f + 2 * (i - 16).coerceIn(0, 16)
                stroke.add(Offset(x, y) * scale, i * 8L, if (i in 20..24) 0.95f else 0.1f, i == 48)
            }
            val path = stroke.points.map { it.offset(size) / scale }
            assertTrue(path.any { (it - Offset(42f, 10f)).getDistance() < 3f })
            assertTrue(path.any { (it - Offset(42f, 42f)).getDistance() < 3f })
            assertTrue(path.all { it.x <= 43.5f && it.y <= 43.5f })
            assertTrue(stroke.points.maxOf { it.pressure } > 1.6f)
            assertTrue((path.last() - Offset(10f, 42f)).getDistance() < 0.001f)
        }
    }

    @Test fun taperIsLocalEvenWithSparseSamplesAndStationaryLift() {
        val stroke = InkStrokeBuilder(InkBrush(), IntSize(100, 100), 1f)
        stroke.add(Offset.Zero, 0L, 0.7f)
        stroke.add(Offset(90f, 0f), 50L, 0.7f)
        stroke.add(Offset(90f, 0f), 60L, 0f, true)
        val points = stroke.points
        assertTrue(points.first().pressure < points[1].pressure * 0.6f)
        assertTrue(points.last().pressure < points[points.lastIndex - 2].pressure * 0.4f)
        assertTrue(points[1].x <= 0.05f && points[points.lastIndex - 2].x >= 0.82f)
        assertEquals(0.9f, points.last().x)
        val slash = InkStrokeBuilder(InkBrush(), IntSize(100, 100), 1f)
        slash.add(Offset.Zero, 0L, null)
        slash.add(Offset(5f, 0f), 5L, null, true)
        assertEquals(4, slash.points.size)
        assertTrue(slash.points.zipWithNext().all { (a, b) -> a.x < b.x })
    }

    @Test fun repeatedSamplesKeepDotAndZeroPressureLiftDoesNotBlot() {
        val stroke = InkStrokeBuilder(InkBrush(), IntSize(100, 100), 1f)
        stroke.add(Offset(50f, 50f), 0L, 0.1f)
        stroke.add(Offset(50f, 50f), 0L, 0.8f)
        stroke.add(Offset(50f, 50f), 20L, 0f, true)
        assertEquals(InkBrush().pressure(0.8f), stroke.points.single().pressure)
        val light = sampleLine(pressure = 0.12f)
        val heavy = sampleLine(pressure = 0.85f)
        assertTrue(heavy[8].pressure > light[8].pressure * 3)
        assertTrue(light.last().pressure <= light[8].pressure)
    }

    @Test fun tremorWhilePressingKeepsADotAndDoesNotSwallowShortStrokes() {
        val size = IntSize(500, 500)
        for (scale in listOf(0.5f, 1f, 3f)) {
            val start = Offset(40f, 50f) * scale
            val dot = InkStrokeBuilder(InkBrush(), size, scale)
            dot.add(start, 0, 0.12f)
            for (i in 1..80) {
                val wobble = Offset(if (i % 2 == 0) 0.5f else -0.5f, 0.4f) * scale
                dot.add(start + wobble, i * 8L, if (i == 30) 0.8f else 0.2f, end = i == 80)
            }
            assertEquals("resting point count at scale=$scale", 1, dot.points.size)
            assertEquals(start.inkPoint(size, InkBrush().pressure(0.8f)), dot.points.single())

            val short = InkStrokeBuilder(InkBrush(), size, scale)
            for (i in 0..12) short.add(start + Offset(i * 0.125f, 0f) * scale, i * 8L, null, i == 12)
            assertTrue(short.points.size >= 3)
            assertEquals(1.5f, (short.points.last().offset(size) - start).x / scale, 0.001f)
        }
        val raw = InkStrokeBuilder(InkBrush(stability = 0, flow = 100), size, 1f)
        raw.add(Offset.Zero, 0, null)
        raw.add(Offset(0.3f, 0f), 8, null)
        assertEquals(0.3f, raw.points.last().offset(size).x, 0.001f)
    }

    @Test fun diagonalTremorIsReducedDuringWritingAtDifferentSampleRates() {
        val size = IntSize(3000, 3000)
        val along = Offset(0.6f, 0.8f)
        val across = Offset(-along.y, along.x)
        fun checkLine(dt: Long, scale: Float, speed: Float, amplitude: Float, maxRms: Double) {
            val stroke = InkStrokeBuilder(InkBrush(), size, scale)
            var squares = 0.0
            var count = 0
            for (time in 0L..1200L step dt) {
                val ideal = Offset(50f, 50f) + along * (speed * time)
                val input = ideal + across * (amplitude * sin(2 * PI * 6 * time / 1000).toFloat())
                stroke.add(input * scale, time, null)
                val tip = stroke.points.last().offset(size) / scale
                assertTrue("lag at $dt ms", (tip - input).getDistance() < 3f)
                if (time >= 200) {
                    val error = tip - ideal
                    val drift = error.x * across.x + error.y * across.y
                    squares += drift * drift
                    count++
                }
            }
            val rms = sqrt(squares / count)
            val report = "diagonal speed=$speed dt=$dt scale=$scale rms=$rms dp"
            println(report)
            assertTrue(report, rms < maxRms)
        }
        for (dt in listOf(4L, 8L, 16L)) for (scale in listOf(0.5f, 3f)) {
            checkLine(dt, scale, speed = 0.03f, amplitude = 1f, maxRms = 0.25)
            checkLine(dt, scale, speed = 0.8f, amplitude = 1.5f, maxRms = 0.5)
        }
    }

    @Test fun pausingMidStrokeDoesNotScribbleAndSmallLoopsStayOpen() {
        val size = IntSize(200, 200)
        val stroke = InkStrokeBuilder(InkBrush(), size, 1f)
        for (i in 0..20) stroke.add(Offset(20f + i, 50f), i * 8L, null)
        val before = stroke.points.size
        for (i in 1..60) {
            stroke.add(Offset(40f, 50f + (if (i % 2 == 0) 0.35f else -0.35f)), (20 + i) * 8L, null)
        }
        val added = stroke.points.size - before
        assertTrue("stationary samples added $added points", added < 12)
        for (i in 1..16) stroke.add(Offset(40f, 50f + i), (80 + i) * 8L, null, end = i == 16)
        assertTrue(stroke.points.any { (it.offset(size) - Offset(40f, 50f)).getDistance() < 1.5f })
        assertEquals(66f, stroke.points.last().offset(size).y, 0.001f)

        val loop = InkStrokeBuilder(InkBrush(), size, 1f)
        val center = Offset(50f, 50f)
        for (i in 0..32) {
            val angle = 2 * PI * i / 32
            val radius = Offset(cos(angle).toFloat(), sin(angle).toFloat()) * 4f
            loop.add(center + radius, i * 8L, null, end = i == 32)
        }
        val offsets = loop.points.map { it.offset(size) - center }
        assertTrue(offsets.all { it.getDistance() in 3f..5f })
        assertTrue(offsets.minOf { it.x } < -3f && offsets.minOf { it.y } < -3f && offsets.maxOf { it.y } > 3f)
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
