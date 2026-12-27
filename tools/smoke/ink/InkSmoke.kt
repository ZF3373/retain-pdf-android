package com.retainpdf.android

import android.content.Intent
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkStore
import com.retainpdf.android.data.InkStroke
import com.retainpdf.android.data.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 仅在独立测试包运行。通过系统分发触摸事件，回读实际 Android SQLite 数据。 */
class InkSmoke {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext.also { check(it.packageName == "com.retainpdf.android.inkqa") }
    private val db = AppDatabase.get(context)
    private val library = Library(db)
    private val title = "Ink smoke"
    private lateinit var id: String

    // 使用短横页，保证横屏对照模式下能同时操作两个页码。
    private fun createBook() {
        library.books().filter { it.title == title }.forEach { library.deleteBook(it.documentId) }
        val tmp = File.createTempFile("ink", ".pdf", context.cacheDir)
        val pdf = PdfDocument()
        try {
            for (i in 1..4) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(1000, 400, i).create())
                page.canvas.drawText("Page $i", 40f, 60f, Paint().apply { textSize = 24f })
                pdf.finishPage(page)
            }
            tmp.outputStream().use { pdf.writeTo(it) }
        } finally { pdf.close() }
        id = library.importPdf(tmp, "$title.pdf", 4)
        tmp.delete()
        context.getSharedPreferences("reader", 0).edit()
            .remove("$id.mode").remove("$id.page").remove("$id.fraction").commit()
    }

    // 复用同一份本地 PDF，新建两个可按创建时间区分的译文任务。
    private fun addTranslation(job: String) {
        db.use { sql ->
            val path = sql.query("SELECT stored_path FROM uploads WHERE content_hash=?", listOf(id)).rows.single()[0]
            sql.exec("""INSERT INTO jobs(job_id,document_id,status,created_at,updated_at,command_json,request_json,log_tail_json)
                VALUES(?,?,'succeeded',?,?,'[]','{}','[]')""", listOf(job, id, job, job))
            sql.exec("INSERT INTO artifacts VALUES(?,?)", listOf(job, """{"output_pdf":"$path"}"""))
        }
    }

    private fun open() {
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        tap(title)
        desc("手写批注")
    }

    private fun text(name: String) = checkNotNull(device.wait(Until.findObject(By.text(name)), 4500)) { "no text $name" }
    private fun desc(name: String) = checkNotNull(device.wait(Until.findObject(By.desc(name)), 4500)) { "no description $name" }
    private fun tap(name: String) { text(name).click() }
    private fun icon(name: String) { desc(name).click() }
    private fun page(name: String = "原文第 1 页", dual: Boolean? = null): Rect {
        // 单双栏切换会替换同名节点。重新定位，等目标栏位的尺寸稳定后再操作。
        val deadline = SystemClock.uptimeMillis() + 5000
        var previous: Rect? = null
        do {
            val bounds = try {
                device.findObject(By.desc(name))?.visibleBounds
            } catch (_: StaleObjectException) {
                null
            }
            if (bounds != null && !bounds.isEmpty && bounds == previous &&
                (dual == null || dual == (bounds.width() <= device.displayWidth / 2))
            ) return bounds
            previous = bounds
            SystemClock.sleep(250)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Page did not stabilize: $name, dual=$dual, bounds=$previous")
    }

    private fun strokes(page: Int = 0, job: String = ""): List<InkStroke> = db.use {
        InkStore(it).load(InkPage(id, if (job.isEmpty()) BookPane.SOURCE else BookPane.TRANSLATED, job, page))
    }

    private fun awaitStrokes(expected: Int, page: Int = 0, job: String = ""): List<InkStroke> {
        val deadline = SystemClock.uptimeMillis() + 2500
        var result = strokes(page, job)
        while (result.size != expected && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
            result = strokes(page, job)
        }
        assertEquals("page=$page job=$job", expected, result.size)
        return result
    }

    private fun draw(box: Rect, y: Float, type: Int = MotionEvent.TOOL_TYPE_FINGER) {
        val down = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = type })
        val source = if (type == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS
        for (i in 0..12) {
            val point = MotionEvent.PointerCoords().apply {
                x = box.left + box.width() * (0.2f + 0.05f * i)
                this.y = box.top + box.height() * y
                pressure = if (i == 12) 0f else 0.1f * (i + 1)
                size = 0.05f
            }
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                12 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props,
                arrayOf(point), 0, 0, 1f, 1f, 0, 0, source, 0)
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            SystemClock.sleep(14)
        }
        SystemClock.sleep(180)
    }

    @Test fun input() {
        createBook()
        open()
        icon("手写批注")
        val box = page()
        draw(box, 0.25f)
        val one = awaitStrokes(1).single()
        assertTrue(one.points.all { it.pressure == 1f })
        assertEquals(0.2f, one.points.first().x, 0.005f)
        assertEquals(0.8f, one.points.last().x, 0.005f)
        assertEquals(0.25f, one.points.first().y, 0.005f)
        icon("红色")
        tap("粗")
        draw(box, 0.5f)
        val two = awaitStrokes(2).last()
        assertEquals(0xffd1313d.toInt(), two.color)
        assertEquals(0.0055f, two.width, 0.00001f)
        tap("橡皮擦")
        device.click(box.centerX(), box.centerY())
        assertEquals(listOf(one), awaitStrokes(1))
        tap("撤销")
        assertEquals(listOf(one, two), awaitStrokes(2))
        tap("重做")
        assertEquals(listOf(one), awaitStrokes(1))

        tap("画笔")
        tap("仅触控笔")
        draw(box, 0.35f)
        assertEquals(listOf(one), awaitStrokes(1))
        draw(box, 0.5f, MotionEvent.TOOL_TYPE_STYLUS)
        val pen = awaitStrokes(2).last()

        assertTrue(pen.points.first().pressure < 0.8f && pen.points.last().pressure >= 1.5f)
        draw(box, 0.5f, MotionEvent.TOOL_TYPE_ERASER)
        assertEquals(listOf(one), awaitStrokes(1))

        device.swipe(box.centerX(), box.bottom - 20, box.centerX(), box.top + 20, 36)
        SystemClock.sleep(900)
        val next = page("原文第 2 页")
        assertTrue(next.top < box.centerY())
        assertEquals(listOf(one), awaitStrokes(1))
        assertTrue(strokes(1).isEmpty())
    }

    @Test fun isolation() {
        createBook()
        addTranslation("ink-a")
        open()
        tap("对照")
        icon("手写批注")
        val left = page(dual = true)
        val right = page("译文第 1 页")
        val next = page("原文第 2 页")
        draw(left, 0.3f)
        val original = awaitStrokes(1).single()
        draw(right, 0.6f)
        val translated = awaitStrokes(1, job = "ink-a").single()
        assertNotEquals(original, translated)
        draw(next, 0.45f)
        val other = awaitStrokes(1, 1).single()
        assertNotEquals(other, original)
        assertTrue(strokes(1, "ink-a").isEmpty())
        tap("撤销")
        awaitStrokes(0, 1)
        tap("重做")
        assertEquals(listOf(other), awaitStrokes(1, 1))
        tap("译文")
        page("译文第 1 页", dual = false)
        tap("撤销")
        awaitStrokes(0, job = "ink-a")
        assertEquals(listOf(original), strokes())
        assertEquals(listOf(other), strokes(1))
        tap("对照")
        page("译文第 1 页", dual = true)
        tap("重做")
        assertEquals(listOf(translated), awaitStrokes(1, job = "ink-a"))
        icon("完成书写")
        icon("返回")
        text(title)
        addTranslation("ink-b")
        tap(title)
        icon("手写批注")
        val b = page("译文第 1 页")
        assertTrue(strokes(0, "ink-b").isEmpty())
        draw(b, 0.4f)
        assertNotEquals(translated, awaitStrokes(1, job = "ink-b").single())
        assertEquals(listOf(translated), strokes(0, "ink-a"))
        assertEquals(listOf(original), strokes())
        assertEquals(listOf(other), strokes(1))

        icon("完成书写")
        icon("返回")
        icon("更多")
        tap("删除")
        text("删除《$title》?")
        tap("删除")
        assertTrue(device.wait(Until.gone(By.text(title)), 4500))
        assertNull(library.book(id))
        val leftOver = db.use {
            it.query("SELECT count(*) FROM local_ink_strokes WHERE document_id=?", listOf(id)).rows.single()[0]
        }
        assertEquals(0L, leftOver)
    }

    private fun pinch(box: Rect) {
        fun p(fraction: Float) = Point(box.centerX() + (box.width() * fraction).toInt(), box.centerY())
        assertTrue(device.findObject(UiSelector().description("原文第 1 页"))
            .performTwoPointerGesture(p(-0.15f), p(0.15f), p(-0.30f), p(0.30f), 20))
        SystemClock.sleep(350)
    }

    @Test fun pinchAndRotate() {
        createBook()
        open()
        icon("手写批注")
        val box = page()
        pinch(box)
        awaitStrokes(0)
        draw(box, 0.5f)
        val ink = awaitStrokes(1).single()
        assertEquals(0.35f, ink.points.first().x, 0.02f)
        assertEquals(0.65f, ink.points.last().x, 0.02f)
        assertEquals(0.5f, ink.points.first().y, 0.01f)
        icon("完成书写")
        icon("手写批注")
        assertTrue(text("撤销").isEnabled)
        try {
            device.setOrientationLeft()
            SystemClock.sleep(1000)
            val rotated = page()
            assertTrue(rotated.width() < box.width())
            assertEquals(listOf(ink), awaitStrokes(1))
            assertTrue("undo after rotation", text("撤销").isEnabled)
            tap("撤销")
            awaitStrokes(0)
            tap("重做")
            assertEquals(listOf(ink), awaitStrokes(1))
            tap("橡皮擦")
            device.click(rotated.centerX(), rotated.centerY())
            awaitStrokes(0)
            tap("撤销")
            assertEquals(listOf(ink), awaitStrokes(1))
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test fun penZoom() {
        createBook()
        open()
        icon("手写批注")
        tap("仅触控笔")
        val box = page()
        pinch(box)
        awaitStrokes(0)
        draw(box, 0.5f, MotionEvent.TOOL_TYPE_STYLUS)
        val pen = awaitStrokes(1).single()
        assertEquals(0.35f, pen.points.first().x, 0.035f)
        assertEquals(0.65f, pen.points.last().x, 0.035f)
        assertEquals(0.5f, pen.points.last().y, 0.01f)
    }

    // 第二次由宿主强停测试包后单独运行，不能重新导入或写入初始笔迹。
    @Test fun reopen() {
        if (InstrumentationRegistry.getArguments().getString("resume") == "yes") {
            id = library.books().single { it.title == title }.documentId
        } else {
            createBook()
            open()
            icon("手写批注")
            draw(page(), 0.25f, MotionEvent.TOOL_TYPE_STYLUS)
            awaitStrokes(1)
            icon("完成书写")
            icon("返回")
            text(title)
        }
        open()
        icon("手写批注")
        val rect = page()
        val saved = awaitStrokes(1).single()
        assertEquals(0.25f, saved.points.first().y, 0.005f)
        assertEquals(0.55f, saved.points.first().pressure, 0.005f)
        assertEquals(1.6f, saved.points.last().pressure, 0.005f)
        // 新的阅读会话加载已有笔迹后，工具栏应立即恢复可用的撤销/重做。
        assertTrue(text("撤销").isEnabled)
        tap("撤销")
        awaitStrokes(0)
        tap("重做")
        assertEquals(listOf(saved), awaitStrokes(1))
        tap("橡皮擦")
        device.click(rect.centerX(), rect.top + rect.height() / 4)
        awaitStrokes(0)
        tap("撤销")
        assertEquals(listOf(saved), awaitStrokes(1))
    }
}
