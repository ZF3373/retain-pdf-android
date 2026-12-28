package com.retainpdf.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.content.FileProvider
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import com.retainpdf.android.core.ai.AiProviders
import com.retainpdf.android.data.AiChat
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkRecordings
import com.retainpdf.android.data.InkStore
import com.retainpdf.android.data.InkStroke
import com.retainpdf.android.data.Library
import com.retainpdf.android.ui.drawStroke
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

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
    private fun createBook(name: String = title, secondPageHeight: Int = 400) {
        library.books().filter { it.title == name }.forEach { library.deleteBook(it.documentId) }
        val tmp = File.createTempFile("ink", ".pdf", context.cacheDir)
        val pdf = PdfDocument()
        try {
            for (i in 1..4) {
                val height = if (i == 2) secondPageHeight else 400
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(1000, height, i).create())
                page.canvas.drawText("$name Page $i", 40f, 60f, Paint().apply { textSize = 24f })
                pdf.finishPage(page)
            }
            tmp.outputStream().use { pdf.writeTo(it) }
        } finally { pdf.close() }
        id = library.importPdf(tmp, "$name.pdf", 4)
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

    private fun open(name: String = title): Activity {
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        tap(name)
        desc("手写批注")
        return activity
    }

    private fun text(name: String) = checkNotNull(device.wait(Until.findObject(By.text(name)), 4500)) { "no text $name" }
    private fun desc(name: String) = checkNotNull(device.wait(Until.findObject(By.desc(name)), 4500)) { "no description $name" }
    private fun tap(name: String) { text(name).click() }
    private fun icon(name: String) { desc(name).click() }
    private fun write() {
        icon("手写批注")
        icon("收起面板")
    }
    private fun stylusOnly() {
        icon("更多工具")
        tap("仅触控笔")
    }
    private fun jump(from: Int, to: Int) {
        tap("$from / 4")
        text("跳转到指定页")
        checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 3000)).text = to.toString()
        tap("跳转")
        text("$to / 4")
    }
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

    private fun draw(box: Rect, y: Float, type: Int = MotionEvent.TOOL_TYPE_FINGER,
                     stepMs: Long? = null, span: Float = 0.6f, fixedPressure: Float? = null) {
        val down = SystemClock.uptimeMillis() - 12 * (stepMs ?: 0L)
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = type })
        val source = if (type == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS
        for (i in 0..12) {
            val point = MotionEvent.PointerCoords().apply {
                x = box.left + box.width() * (0.2f + span * i / 12)
                this.y = box.top + box.height() * y
                pressure = if (i == 12) 0f else fixedPressure ?: (0.1f * (i + 1))
                size = 0.05f
            }
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                12 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val time = if (stepMs == null) SystemClock.uptimeMillis() else down + i * stepMs
            val event = MotionEvent.obtain(down, time, action, 1, props,
                arrayOf(point), 0, 0, 1f, 1f, 0, 0, source, 0)
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            SystemClock.sleep(14)
        }
        SystemClock.sleep(180)
    }

    @Test fun penDynamics() {
        createBook()
        open()
        write()
        val box = page()
        fun line(row: Int, step: Long, fixedPressure: Float? = null): InkStroke {
            val type = if (fixedPressure == null) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS
            draw(box, row * 0.13f, type, stepMs = step, span = 0.1f, fixedPressure = fixedPressure)
            return awaitStrokes(row).last()
        }
        fun middle(stroke: InkStroke) = stroke.points.filter { it.x in 0.24f..0.28f }
            .map { it.pressure }.average()
        val slow = line(1, 70L)
        val fast = line(2, 6L)
        assertTrue("slow=${middle(slow)} fast=${middle(fast)}", middle(slow) > middle(fast) * 1.5)
        assertTrue(slow.points.first().pressure < middle(slow) * 0.7)
        assertTrue(slow.points.last().pressure < middle(slow) * 0.5)
        // 用纸面的绘制函数对已入库笔迹测量覆盖宽度，检查半透明的接缝、收锋和快慢变化。
        fun coverage(stroke: InkStroke, x: Float): Float {
            val bitmap = Bitmap.createBitmap(2400, 40, Bitmap.Config.ARGB_8888)
            try {
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), Size(2400f, 40f)) {
                    drawStroke(stroke.color, stroke.width, stroke.points.map { it.copy(y = 0.5f) })
                }
                val alpha = IntArray(40) { bitmap.getPixel((2400 * x).toInt(), it) ushr 24 }
                val opacity = stroke.color ushr 24
                assertTrue(alpha.max() <= opacity)
                return alpha.sum().toFloat() / opacity
            } finally {
                bitmap.recycle()
            }
        }
        val slowWidth = coverage(slow, 0.25f)
        val fastWidth = coverage(fast, 0.25f)
        android.util.Log.i("InkSmoke", "midpoint px slow=$slowWidth fast=$fastWidth, factors ${middle(slow)} / ${middle(fast)}")
        assertTrue("rendered slow=$slowWidth fast=$fastWidth", slowWidth > fastWidth * 1.5f)
        assertEquals((middle(slow) * slow.width * 2400).toFloat(), slowWidth, 0.4f)
        assertTrue(coverage(slow, 0.299f) < slowWidth * 0.7f)
        // 系统标为触控笔但恒报半压或满压时，应与同速普通电容笔一致。
        for ((i, raw) in listOf(0.5f, 1f).withIndex()) {
            assertEquals(middle(slow), middle(line(3 + 2 * i, 70L, raw)), 0.08)
            assertEquals(middle(fast), middle(line(4 + 2 * i, 6L, raw)), 0.08)
        }
        disablePressure()
        assertTrue(line(7, 6L).points.all { it.pressure == 1f })
        draw(box, 0.85f, MotionEvent.TOOL_TYPE_STYLUS)
        assertTrue(awaitStrokes(8).last().points.all { it.pressure == 1f })
    }

    private fun disablePressure() {
        icon("钢笔")
        val slider = desc("压力灵敏度").visibleBounds
        assertTrue(device.swipe(slider.left + slider.width() * 4 / 5, slider.centerY(), slider.left - 110, slider.centerY(), 60))
        device.waitForIdle()
        val readings = device.findObjects(By.textEndsWith("%")).map { it.text }
        assertTrue("sensitivity after dragging $slider: $readings", "0%" in readings)
        icon("收起面板")
    }

    // 一帧派发所有移动采样，不让模拟器负载或系统重新分批影响时间和轨迹。
    private fun batchedPen(activity: Activity, count: Int, sample: MotionEvent.PointerCoords.(Int) -> Unit) {
        instrumentation.runOnMainSync {
            val origin = IntArray(2)
            activity.window.decorView.getLocationOnScreen(origin)
            val down = SystemClock.uptimeMillis() - count * 16L
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            fun coords(i: Int) = arrayOf(MotionEvent.PointerCoords().apply {
                sample(i)
                x -= origin[0]
                y -= origin[1]
                if (i == count) pressure = 0f
            })
            fun send(action: Int, i: Int) {
                val event = MotionEvent.obtain(down, down + i * 16L, action, 1, props, coords(i),
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                try {
                    if (action == MotionEvent.ACTION_MOVE) {
                        for (j in 2 until count) event.addBatch(down + j * 16L, coords(j), 0)
                    }
                    activity.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
            send(MotionEvent.ACTION_DOWN, 0)
            send(MotionEvent.ACTION_MOVE, 1)
            send(MotionEvent.ACTION_UP, count)
        }
    }

    @Test fun batchedPenPressure() {
        createBook()
        val activity = open()
        write()
        val box = page()
        batchedPen(activity, 6) { i ->
            x = box.centerX() + (i - 3) * 32f
            y = box.centerY().toFloat()
            pressure = if (i == 2 || i == 3) 1f else 0.1f
        }
        val points = awaitStrokes(1).single().points
        assertTrue("batched pressure ${points.map { it.pressure }}", points.maxOf { it.pressure } > 1.4f)
        assertTrue(points.first().pressure < 0.4f && points.last().pressure < 0.4f)
    }

    @Test fun penPressureDirections() {
        createBook()
        val activity = open()
        write()
        val box = page()
        var count = 0
        // 竖、撇、捺各写两次。两行使用相同的轨迹、时间和轻重变化，只改灵敏度。
        fun writeRow(center: Float, uniform: Boolean) {
            for ((column, dx) in listOf(0f, -0.75f, 0.75f).withIndex()) {
                batchedPen(activity, 36) { i ->
                    val dy = (i - 18) * box.height() / 100f
                    x = box.left + box.width() * (column + 1) / 4f + dx * dy
                    y = box.top + center * box.height() + dy
                    pressure = if (i in 12..23) 0.85f else 0.15f
                }
                val points = awaitStrokes(++count).last().points
                if (uniform) {
                    assertTrue("0% dx=$dx", points.all { it.pressure == 1f })
                    continue
                }
                // 按入库位置取样，避开起收锋、压力切换点和插值补点。
                fun widthAt(offset: Float): Double {
                    val band = points.filter { kotlin.math.abs(it.y - center - offset) < 0.025f }
                    assertTrue("dx=$dx offset=$offset samples=${band.size}", band.size >= 3)
                    return band.map { it.pressure }.average()
                }
                val start = widthAt(-0.11f)
                val middle = widthAt(0f)
                val end = widthAt(0.11f)
                val report = "pen pressure dx=$dx factors $start / $middle / $end"
                android.util.Log.i("InkSmoke", report)
                assertTrue(report, middle > 2 * maxOf(start, end))
            }
        }
        writeRow(0.25f, uniform = false)
        disablePressure()
        writeRow(0.75f, uniform = true)
    }

    @Test fun penStability() {
        createBook()
        val activity = open()
        write()
        val box = page()
        val dp = context.resources.displayMetrics.density
        fun setStability(percent: Int) {
            icon("钢笔")
            val bar = desc("笔画稳定").visibleBounds
            val end = if (percent == 0) bar.left - 110 else bar.right + 110
            assertTrue(device.swipe(bar.centerX(), bar.centerY(), end, bar.centerY(), 60))
            device.waitForIdle()
            val readings = device.findObjects(By.textEndsWith("%")).map { it.text }
            assertTrue("stability after dragging $bar to $end: $readings", "$percent%" in readings)
            icon("收起面板")
        }
        fun deviation(row: Int): Double {
            val center = box.height() * row / 4f
            batchedPen(activity, 60) { i ->
                x = box.centerX() + (i - 30) * 8f * dp
                y = box.top + center + dp * sin(2 * PI * i * 16 / 100).toFloat()
                pressure = 1f
            }
            val body = awaitStrokes(row).last().points.drop(15).dropLast(4)
            assertTrue("insufficient samples: ${body.size}", body.size > 30)
            return sqrt(body.map {
                val error = (it.y * box.height() - center) / dp
                (error * error).toDouble()
            }.average())
        }
        val normal = deviation(1)
        setStability(0)
        val off = deviation(2)
        setStability(100)
        val strong = deviation(3)
        val report = "pen stability RMS dp 0%=$off 50%=$normal 100%=$strong"
        android.util.Log.i("InkSmoke", report)
        assertTrue(report, off > 0.5 && normal < off * 0.55 && strong < normal * 0.75)
    }

    @Test fun streamingMarkdown() {
        createBook()
        val ai = AiChat(db)
        val previous = ai.settings()
        check(!previous.hasKey)
        val name = "流式排版测试"
        val conversation = ai.ensureMainConversation(id, name)
        val question = "**提问原文**"
        val answer = "## 阅读要点\n- **结论**\n```kotlin\nval x = 42\n```"
        fun delta(text: String) =
            "data: {\"type\":\"response.output_text.delta\",\"delta\":${JSONObject.quote(text)}}\n\n"
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            // 第一批只发标题前缀。用 SSE 注释补齐，保证第二批能一次发完。
            val first = delta("##") + ": " + " ".repeat(160) + "\n\n"
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(first + delta(answer.drop(2)) + "data: [DONE]\n\n")
                .throttleBody(first.length.toLong(), 2, TimeUnit.SECONDS))
            try {
                ai.saveSettings("custom", "http://127.0.0.1:${server.port}/v1", "test", AiProviders.PROTOCOL_RESPONSES, "unused")
                open()
                icon("AI 问答")
                tap(name)
                checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 3000)).text = question
                icon("发送")
                text("##")
                desc("复制")
                text(question)
                text("阅读要点")
                text("结论")
                text("val x = 42")
                assertEquals(listOf(question, answer), library.messages(conversation).map { it.content })
            } finally {
                ai.saveSettings(previous.provider, previous.baseUrl, previous.model, previous.protocol, null)
                db.syncDb.stateSet("ai_key", "")
            }
        }
    }

    @Test fun landscapeAiPanel() {
        createBook()
        open()
        val full = page()
        icon("AI 问答")
        val chat = text("新对话").visibleBounds
        val split = page()
        val panelWidth = full.width() - split.width()
        assertTrue("PDF $split, chat $chat", split.right < chat.left)
        assertTrue("panel width $panelWidth", panelWidth in 1..(device.displayWidth * 0.4f + 1).toInt())
        jump(1, 2)
        assertEquals(split.width(), page("原文第 2 页").width())
        text("新对话")
        device.pressBack()
        assertTrue(device.wait(Until.gone(By.text("新对话")), 3000))
        assertEquals(full.width(), page("原文第 2 页").width())
    }

    @Test fun landscapeAiModeSwitch() {
        createBook()
        addTranslation("ink-ai-mode")
        val conversation = "阅读模式切换测试"
        AiChat(db).ensureMainConversation(id, conversation)
        open()
        jump(1, 2)
        val full = page("译文第 2 页")
        icon("AI 问答")
        tap(conversation)
        val split = page("译文第 2 页")
        fun checkConversation() {
            text("2 / 4")
            text(conversation)
            // 发送按钮只在已打开的会话中显示，退回会话列表也应判为失败。
            assertTrue(desc("发送").visibleBounds.left > split.right)
        }
        checkConversation()
        tap("原文")
        assertEquals(split, page("原文第 2 页", dual = false))
        checkConversation()
        tap("对照")
        val left = page("原文第 2 页", dual = true)
        val right = page("译文第 2 页", dual = true)
        assertTrue(left.right < right.left)
        assertEquals(split.left, left.left)
        assertEquals(split.right, right.right)
        checkConversation()
        tap("译文")
        assertEquals(split, page("译文第 2 页", dual = false))
        checkConversation()
        device.pressBack()
        text("新对话")
        device.pressBack()
        assertEquals(full, page("译文第 2 页"))
    }

    @Test fun input() {
        createBook()
        open()
        write()
        val box = page()
        draw(box, 0.25f)
        val one = awaitStrokes(1).single()
        assertTrue(one.points.first().pressure < one.points.maxOf { it.pressure })
        assertTrue(one.points.last().pressure < one.points.maxOf { it.pressure } * 0.5f)
        assertEquals(0.2f, one.points.first().x, 0.005f)
        assertEquals(0.8f, one.points.last().x, 0.005f)
        assertEquals(0.25f, one.points.first().y, 0.005f)
        // 80% 出墨速度时钢笔透明通道为 91%（232）。
        assertEquals(0xe8ff0000.toInt(), one.color)
        assertEquals(0.55f * 72f / 25400, one.width, 0.000001f)
        icon("钢笔")
        val range = desc("粗细").visibleBounds
        device.swipe(range.left + range.width() / 4, range.centerY(), range.right + 60, range.centerY(), 60)
        device.waitForIdle()
        val readout = checkNotNull(device.wait(Until.findObject(By.textEndsWith(" mm")), 3000))
        assertEquals("width after dragging $range", "2.05 mm", readout.text)
        icon("蓝色")
        draw(box, 0.5f)
        val two = awaitStrokes(2).last()
        assertEquals(0xe80000ff.toInt(), two.color)
        assertEquals(2.05f * 72f / 25400, two.width, 0.000001f)
        icon("橡皮擦")
        device.click(box.centerX(), box.centerY())
        assertEquals(listOf(one), awaitStrokes(1))
        icon("撤销")
        assertEquals(listOf(one, two), awaitStrokes(2))
        icon("重做")
        assertEquals(listOf(one), awaitStrokes(1))

        icon("钢笔")
        stylusOnly()
        draw(box, 0.35f)
        assertEquals(listOf(one), awaitStrokes(1))
        draw(box, 0.5f, MotionEvent.TOOL_TYPE_STYLUS)
        val pen = awaitStrokes(2).last()

        assertTrue(pen.points.first().pressure < 0.4f && pen.points.maxOf { it.pressure } > 1.4f)
        draw(box, 0.5f, MotionEvent.TOOL_TYPE_ERASER)
        assertEquals(listOf(one), awaitStrokes(1))

        device.swipe(box.centerX(), box.bottom - 20, box.centerX(), box.top + 20, 36)
        SystemClock.sleep(900)
        val next = page("原文第 2 页")
        assertTrue(next.top < box.centerY())
        assertEquals(listOf(one), awaitStrokes(1))
        assertTrue(strokes(1).isEmpty())
    }

    @Test fun continuousPen() {
        createBook()
        open()
        icon("手写批注")
        val box = page()
        desc("粗细")
        val touch = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val pen = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, row: Int = 0, step: Int = 0) {
            val palm = MotionEvent.PointerCoords().apply {
                x = box.left + box.width() * 0.55f
                y = box.top + box.height() * 0.75f
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
                size = 0.4f
            }
            val tip = MotionEvent.PointerCoords().apply {
                x = box.left + box.width() * (0.15f + step * 0.03f)
                y = box.top + box.height() * (0.2f * row)
                pressure = if (action == MotionEvent.ACTION_POINTER_UP) 0f else 0.1f * (step + 1)
                size = 0.02f
            }
            val type = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
                action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), type, if (row == 0) 1 else 2,
                arrayOf(touch, pen), arrayOf(palm, tip), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            SystemClock.sleep(20)
        }
        // 触点先抵达且在两笔之间不离开，只有两段触控笔输入应写入数据库。
        send(MotionEvent.ACTION_DOWN)
        try {
            for (row in 1..2) {
                send(MotionEvent.ACTION_POINTER_DOWN, row)
                for (step in 1..9) send(MotionEvent.ACTION_MOVE, row, step)
                send(MotionEvent.ACTION_POINTER_UP, row, 10)
            }
        } finally {
            send(MotionEvent.ACTION_UP)
        }
        assertTrue(device.wait(Until.gone(By.desc("粗细")), 3000))
        awaitStrokes(2).forEachIndexed { index, stroke ->
            assertTrue(stroke.points.all { kotlin.math.abs(it.y - (index + 1) * 0.2f) < 0.005f })
            assertTrue(stroke.points.first().pressure < 0.4f && stroke.points.maxOf { it.pressure } > 1.4f)
        }
    }

    @Test fun workspace() {
        val labels = listOf("题型分类习题册", "概率统计-34类题型精讲与真题练习", "概率统计-题型详解册")
        val ids = labels.map { name -> createBook(name); id }
        try {
            open(labels.last())
            icon("手写批注")
            val box = page()
            val tabs = labels.map { text(it) }
            assertTrue(tabs[0].visibleBounds.left < tabs[1].visibleBounds.left)
            assertTrue(tabs[1].visibleBounds.left < tabs[2].visibleBounds.left)
            assertTrue(tabs.last().parent.isSelected)
            assertTrue(desc("钢笔").isChecked)
            assertTrue(desc("面板红色").isChecked)
            text("0.55 mm")
            text("50%")
            assertEquals(2, device.findObjects(By.text("80%")).size)
            val panel = text("添加到笔盒").visibleBounds
            assertTrue(panel.left > box.centerX() && panel.right < desc("钢笔").visibleBounds.left)
            val flow = desc("出墨速度").visibleBounds
            device.swipe(flow.left + flow.width() * 4 / 5, flow.centerY(), flow.left - 110, flow.centerY(), 60)
            device.waitForIdle()
            val readings = device.findObjects(By.textEndsWith("%")).map { it.text }
            assertTrue("flow after dragging $flow: $readings", "0%" in readings)
            icon("面板绿色")
            tap("添加到笔盒")
            icon("铅笔")
            text("0.35 mm")
            icon("笔盒")
            tap("钢笔 · 0.55 mm")
            draw(box, 0.45f)
            val green = awaitStrokes(1).single()
            assertEquals(0x8c008000.toInt(), green.color) // 0% 出墨时透明通道为 55% × 255，取整为 140。
            icon("框选笔迹")
            device.swipe(box.left + box.width() / 10, box.top + box.height() / 4,
                box.right - box.width() / 10, box.bottom - box.height() / 4, 22)
            icon("删除所选")
            awaitStrokes(0)
            icon("撤销")
            awaitStrokes(1)
            tap(labels[0])
            id = ids[0]
            val first = page()
            assertTrue(text(labels[0]).parent.isSelected)
            assertTrue(strokes().isEmpty())
            icon("荧光笔")
            text("5.00 mm")
            icon("收起面板")
            draw(first, 0.65f)
            val mark = awaitStrokes(1).single()
            assertTrue(mark.width > green.width * 8)
            assertEquals(0xffd600, mark.color and 0xffffff)
            tap(labels[2])
            id = ids[2]
            page()
            assertEquals(green, strokes().single())
            icon("重做")
            awaitStrokes(0)
            icon("撤销")
            awaitStrokes(1)
            icon("关闭标签 ${labels[1]}")
            assertTrue(device.wait(Until.gone(By.text(labels[1])), 3000))
            icon("添加资料")
            tap(labels[1])
            page()
            assertTrue(text(labels[1]).parent.isSelected)
            icon("自定义颜色")
            tap("使用此颜色")
            desc("收起面板")
            icon("阅读模式")
            icon("返回")
            text(labels.last())
        } finally {
            ids.forEach { library.deleteBook(it) }
        }
    }

    @Test fun tabPositions() {
        val labels = listOf("Position A", "Position B", "Position C")
        val ids = labels.mapIndexed { index, label ->
            createBook(label, secondPageHeight = 600)
            if (index == 1) addTranslation("ink-position")
            id
        }
        try {
            open(labels.last())
            write()
            jump(1, 3)
            val third = page("原文第 3 页")
            tap(labels[1])
            page("译文第 1 页")
            tap("原文")
            page()
            jump(1, 2)
            stylusOnly()
            text("仅触控笔书写，手指翻页")
            val second = page("原文第 2 页")
            // 第二页比首页高。滚到中段，用下一页上沿检查回切后的真实位置。
            val x = second.left + second.width() / 4
            assertTrue(device.drag(x, second.bottom - 100, x, second.top + 400, 100))
            SystemClock.sleep(1000)
            text("2 / 4")
            val prefs = context.getSharedPreferences("reader", 0)
            val fraction = prefs.getFloat("${ids[1]}.fraction", 0f)
            assertTrue("expected partial page, got $fraction", fraction in 0.15f..0.9f)
            val before = page("原文第 3 页").top
            tap(labels[0])
            page()
            text("1 / 4")
            tap(labels[2])
            text("3 / 4")
            assertEquals(third, page("原文第 3 页"))
            tap(labels[1])
            text("2 / 4")
            val after = page("原文第 3 页").top
            assertEquals("page 3 top after switching tabs", before.toFloat(), after.toFloat(), 2f)
            assertEquals(fraction, prefs.getFloat("${ids[1]}.fraction", 0f), 0.002f)
            tap("对照")
            page("译文第 2 页", dual = true)
            val dual = page("原文第 3 页", dual = true).top
            assertEquals(fraction, prefs.getFloat("${ids[1]}.fraction", 0f), 0.002f)
            tap(labels[0])
            page(dual = false)
            tap(labels[1])
            text("2 / 4")
            val restored = page("译文第 3 页", dual = true).top
            assertEquals("two-pane page 3 top", dual.toFloat(), restored.toFloat(), 2f)
            tap("原文")
            val single = page("原文第 3 页", dual = false).top
            assertEquals("original page 3 top", before.toFloat(), single.toFloat(), 3f)
            icon("返回书架")
            text(labels.last())
        } finally {
            ids.forEach { library.deleteBook(it) }
        }
    }

    @Test fun media() {
        createBook()
        val page = InkPage(id, BookPane.SOURCE, "", 0)
        // 本地合成静音 PCM，不需要麦克风权限，也不读取系统相册。
        val seconds = 12
        val length = seconds * 16000
        val silence = ByteBuffer.allocate(length + 44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(length + 36); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8000); putInt(16000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(length)
        }
        db.use { InkRecordings(it).save(page, seconds * 1000L, silence.array().inputStream()) }
        val dir = File(context.cacheDir, "ink-camera").apply { mkdirs() }
        val file = File.createTempFile("sample-", ".jpg", dir)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.ink.camera", file)
        val monitor = object : Instrumentation.ActivityMonitor() {
            @Suppress("DEPRECATION")
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                val dest = when (intent.action) {
                    Intent.ACTION_GET_CONTENT -> uri
                    MediaStore.ACTION_IMAGE_CAPTURE -> checkNotNull(intent.getParcelableExtra<android.net.Uri>(MediaStore.EXTRA_OUTPUT))
                    else -> return null
                }
                val bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.BLUE)
                checkNotNull(context.contentResolver.openOutputStream(dest)).use {
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
                }
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(dest))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            open()
            write()
            val box = page()
            for ((index, button) in listOf("拍照插图", "插入图片").withIndex()) {
                icon(button)
                text("轻点纸面放置图片")
                device.click(box.centerX(), box.centerY())
                val photo = awaitStrokes(index + 1).last()
                assertTrue(checkNotNull(photo.photo).isNotEmpty())
                assertEquals(2, photo.points.size)
                desc("批注插图")
            }
            icon("撤销")
            awaitStrokes(1)
            icon("重做")
            awaitStrokes(2)
            icon("更多工具")
            tap("本页录音")
            val playback = text("播放")
            playback.click()
            device.waitForIdle()
            // Compose 原位更新按钮文字，用已有节点刷新读数，避免按旧文字缓存查找。
            assertEquals("停止", playback.text)
            playback.click()
            icon("删除录音")
            tap("确认删除")
            text("点顶部麦克风开始录音")
            assertTrue(db.use { InkRecordings(it).list(page).isEmpty() })
        } finally {
            instrumentation.removeMonitor(monitor)
            file.delete()
        }
    }

    // 宿主脚本确认模拟器麦克风输入已切换为全零后才运行，绝不采集宿主声音。
    @Test fun recording() {
        check(InstrumentationRegistry.getArguments().getString("silentRecording") == "yes")
        val other = "Recording B"
        createBook(other)
        val otherId = id
        createBook()
        val start = InkPage(id, BookPane.SOURCE, "", 1)
        fun clips(key: InkPage) = db.use { InkRecordings(it).list(key) }
        fun awaitClips(count: Int) {
            val deadline = SystemClock.uptimeMillis() + 5000
            while (clips(start).size != count && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(80)
            val saved = clips(start)
            assertEquals(count, saved.size)
            assertTrue(saved.all { it.duration >= 1000 })
            assertTrue(clips(start.copy(index = 0)).isEmpty())
            assertTrue(clips(start.copy(documentId = otherId, index = 0)).isEmpty())
        }
        fun permission(button: String) {
            val selector = By.res(Pattern.compile("com[.](android|google[.]android)[.]permissioncontroller:id/$button"))
            checkNotNull(device.wait(Until.findObject(selector), 5000)) { "No permission button $button" }.click()
        }
        fun recordSilence(ms: Long = 1300) {
            desc("停止录音")
            SystemClock.sleep(ms)
        }
        try {
            open()
            write()
            jump(1, 2)
            page("原文第 2 页")
            icon("录音")
            permission("permission_deny_button")
            text("录音需要麦克风权限")
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO))
            awaitClips(0)

            icon("录音")
            permission("permission_allow_foreground_only_button")
            recordSilence()
            icon("停止录音")
            awaitClips(1)
            icon("录音")
            recordSilence()
            tap(other)
            page()
            desc("录音")
            awaitClips(2)
            tap(title)
            text("2 / 4")
            page("原文第 2 页")
            icon("录音")
            recordSilence(5000)
            device.pressHome()
            awaitClips(3)
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            desc("录音")
            icon("更多工具")
            tap("本页录音")
            val playback = text("播放")
            assertEquals(3, device.findObjects(By.text("播放")).size)
            playback.click()
            device.waitForIdle()
            assertEquals("停止", playback.text)
            playback.click()
            icon("删除录音")
            device.waitForIdle()
            // 多条录音的删除按钮同名，刷新无障碍缓存后再定位新出现的确认按钮。
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            tap("确认删除")
            awaitClips(2)
        } finally {
            library.deleteBook(otherId)
        }
    }

    @Test fun isolation() {
        createBook()
        addTranslation("ink-a")
        open()
        tap("对照")
        write()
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
        icon("撤销")
        awaitStrokes(0, 1)
        icon("重做")
        assertEquals(listOf(other), awaitStrokes(1, 1))
        tap("译文")
        page("译文第 1 页", dual = false)
        icon("撤销")
        awaitStrokes(0, job = "ink-a")
        assertEquals(listOf(original), strokes())
        assertEquals(listOf(other), strokes(1))
        tap("对照")
        page("译文第 1 页", dual = true)
        icon("重做")
        assertEquals(listOf(translated), awaitStrokes(1, job = "ink-a"))
        icon("完成书写")
        icon("返回")
        text(title)
        addTranslation("ink-b")
        tap(title)
        write()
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

    private fun dragPair(a: Point, b: Point, dy: Int, fling: Boolean = false) {
        // 固定采样时间，避免模拟器负载影响松手速度。精确定位用例在抬指前停顿。
        val down = SystemClock.uptimeMillis() - 80
        val props = Array(2) { i -> MotionEvent.PointerProperties().apply {
            id = i
            toolType = MotionEvent.TOOL_TYPE_FINGER
        } }
        fun send(action: Int, step: Int, count: Int, time: Long = down + step * 8L) {
            val points = Array(count) { i ->
                val p = if (i == 0) a else b
                MotionEvent.PointerCoords().apply {
                    x = p.x.toFloat()
                    y = p.y + dy * step / 10f
                    pressure = 1f
                    size = 0.05f
                }
            }
            val event = MotionEvent.obtain(down, time, action, count, props, points,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 0, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or second, 0, 2)
        for (step in 1..10) send(MotionEvent.ACTION_MOVE, step, 2)
        if (!fling) SystemClock.sleep(130)
        val up = if (fling) down + 80 else SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_POINTER_UP or second, 10, 2, up)
        send(MotionEvent.ACTION_UP, 10, 1, up)
    }

    @Test fun twoFingerFling() {
        createBook()
        open()
        write()
        val first = page()
        val a = Point(first.centerX() - 100, first.bottom - 100)
        val b = Point(first.centerX() + 100, a.y)
        // 300 px 不足以翻页，松手后的惯性应把第二页带到顶部。
        dragPair(a, b, -300, fling = true)
        text("2 / 4")
        device.waitForIdle()
        jump(2, 1)
        val before = page("原文第 2 页").top
        dragPair(a, b, -300, fling = true)
        SystemClock.sleep(60)
        device.click(first.centerX(), first.centerY())
        SystemClock.sleep(800)
        text("1 / 4")
        val moved = before - page("原文第 2 页").top
        assertTrue("distance before stopping: $moved", moved in 290 until first.height())
        assertTrue(strokes().isEmpty() && strokes(1).isEmpty())
    }

    @Test fun twoFingerScroll() {
        createBook()
        open()
        write()
        val first = page()
        val before = page("原文第 2 页").top
        val distance = first.height() * 3 / 5
        val x = first.centerX()
        val y = first.bottom - first.height() / 6
        dragPair(Point(x - 100, y), Point(x + 100, y), -distance)
        val second = page("原文第 2 页")
        assertEquals("two fingers up", before - distance.toFloat(), second.top.toFloat(), distance * 0.15f)
        // 两指分落在相邻两页时，也应滚动同一个列表，且两页均不落笔。
        dragPair(Point(x - 100, second.top - 100), Point(x + 100, second.top + 100), distance)
        assertEquals("two fingers down", before.toFloat(), page("原文第 2 页").top.toFloat(), distance * 0.15f)
        assertTrue(strokes().isEmpty() && strokes(1).isEmpty())
        draw(page(), 0.5f)
        assertEquals(0.5f, awaitStrokes(1).single().points.first().y, 0.01f)
    }

    @Test fun twoFingerAcrossColumns() {
        createBook()
        addTranslation("ink-scroll")
        open()
        tap("对照")
        write()
        val left = page(dual = true)
        val right = page("译文第 1 页", dual = true)
        val next = page("原文第 2 页")
        // 从第二行开始长拖，让首行移出视窗，检查页码和两栏的实际位置。
        val dy = left.top - next.centerY() + 50
        dragPair(Point(left.centerX(), next.centerY()), Point(right.centerX(), next.centerY()), dy)
        text("2 / 4")
        val third = page("原文第 3 页")
        assertEquals(third.top, page("译文第 3 页").top)
        assertEquals((next.top + next.height() + dy).toFloat(), third.top.toFloat(), 60f)
        assertTrue(strokes(1).isEmpty() && strokes(1, "ink-scroll").isEmpty())
    }

    private fun pinch(box: Rect) {
        fun p(fraction: Float) = Point(box.centerX() + (box.width() * fraction).toInt(), box.centerY())
        assertTrue(device.findObject(UiSelector().description("原文第 1 页"))
            .performTwoPointerGesture(p(-0.15f), p(0.15f), p(-0.30f), p(0.30f), 20))
        SystemClock.sleep(350)
    }

    @Test fun zoomedScroll() {
        createBook()
        open()
        write()
        val first = page()
        val before = page("原文第 2 页").top
        pinch(first)
        val a = Point(first.centerX() - 100, first.bottom - 100)
        val b = Point(first.centerX() + 100, a.y)
        val quarter = first.height() / 4
        dragPair(a, b, -quarter)
        assertEquals("pan within zoomed page", before, page("原文第 2 页").top)
        draw(first, 0.5f)
        val stroke = awaitStrokes(1).single()
        assertEquals(0.625f, stroke.points.first().y, 0.02f)
        // 放大两倍后还有四分之一页可平移，再拖半页，只有后半段应带动列表。
        dragPair(a, b, -2 * quarter)
        assertEquals("scroll past zoomed edge", (before - quarter).toFloat(),
            page("原文第 2 页").top.toFloat(), quarter * 0.15f)
        assertEquals(listOf(stroke), strokes())
        assertTrue(strokes(1).isEmpty())
    }

    @Test fun pinchAndRotate() {
        createBook()
        open()
        write()
        val box = page()
        pinch(box)
        awaitStrokes(0)
        draw(box, 0.5f)
        val ink = awaitStrokes(1).single()
        assertEquals(0.35f, ink.points.first().x, 0.02f)
        assertEquals(0.65f, ink.points.last().x, 0.02f)
        assertEquals(0.5f, ink.points.first().y, 0.01f)
        icon("完成书写")
        write()
        page()
        assertTrue(desc("撤销").isEnabled)
        try {
            device.setOrientationLeft()
            SystemClock.sleep(1000)
            val rotated = page()
            assertTrue(rotated.width() < box.width())
            assertEquals(listOf(ink), awaitStrokes(1))
            assertTrue("undo after rotation", desc("撤销").isEnabled)
            icon("撤销")
            awaitStrokes(0)
            icon("重做")
            assertEquals(listOf(ink), awaitStrokes(1))
            icon("橡皮擦")
            device.click(rotated.centerX(), rotated.centerY())
            awaitStrokes(0)
            icon("撤销")
            assertEquals(listOf(ink), awaitStrokes(1))
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test fun penZoom() {
        createBook()
        open()
        write()
        stylusOnly()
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
            write()
            draw(page(), 0.25f, MotionEvent.TOOL_TYPE_STYLUS)
            awaitStrokes(1)
            icon("完成书写")
            icon("返回")
            text(title)
        }
        open()
        write()
        val rect = page()
        val saved = awaitStrokes(1).single()
        assertEquals(0.25f, saved.points.first().y, 0.005f)
        assertEquals(0.15f, saved.points.first().pressure, 0.005f)
        assertTrue(saved.points.last().pressure < 0.7f)
        assertTrue(saved.points.maxOf { it.pressure } > 1.4f)
        // 新的阅读会话加载已有笔迹后，工具栏应立即恢复可用的撤销/重做。
        assertTrue(desc("撤销").isEnabled)
        icon("撤销")
        awaitStrokes(0)
        icon("重做")
        assertEquals(listOf(saved), awaitStrokes(1))
        icon("橡皮擦")
        device.click(rect.centerX(), rect.top + rect.height() / 4)
        awaitStrokes(0)
        icon("撤销")
        assertEquals(listOf(saved), awaitStrokes(1))
    }
}
