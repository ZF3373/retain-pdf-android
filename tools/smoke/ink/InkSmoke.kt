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
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.content.FileProvider
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkRecordings
import com.retainpdf.android.data.InkStore
import com.retainpdf.android.data.InkStroke
import com.retainpdf.android.data.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.regex.Pattern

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

    private fun open(name: String = title) {
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        tap(name)
        desc("手写批注")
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

    @Test fun input() {
        createBook()
        open()
        write()
        val box = page()
        draw(box, 0.25f)
        val one = awaitStrokes(1).single()
        assertTrue(one.points.all { it.pressure == 1f })
        assertEquals(0.2f, one.points.first().x, 0.005f)
        assertEquals(0.8f, one.points.last().x, 0.005f)
        assertEquals(0.25f, one.points.first().y, 0.005f)
        assertEquals(0xffff0000.toInt(), one.color)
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
        assertEquals(0xff0000ff.toInt(), two.color)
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
            assertTrue(stroke.points.first().pressure < 0.8f && stroke.points.last().pressure > 1.2f)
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
            assertEquals(0xb8008000.toInt(), green.color) // 0% 出墨时透明通道为 72% × 255，取整为 184。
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

    private fun pinch(box: Rect) {
        fun p(fraction: Float) = Point(box.centerX() + (box.width() * fraction).toInt(), box.centerY())
        assertTrue(device.findObject(UiSelector().description("原文第 1 页"))
            .performTwoPointerGesture(p(-0.15f), p(0.15f), p(-0.30f), p(0.30f), 20))
        SystemClock.sleep(350)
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
        assertEquals(0.55f, saved.points.first().pressure, 0.005f)
        assertEquals(1.6f, saved.points.last().pressure, 0.005f)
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
