package com.retainpdf.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.content.FileProvider
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import com.retainpdf.android.core.ai.AiProviders
import com.retainpdf.android.core.sync.GitHubPapers
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.data.AiChat
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.BookHighlights
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.audit
import com.retainpdf.android.data.GlossaryEntry
import com.retainpdf.android.data.GitHubAccount
import com.retainpdf.android.data.InkEdit
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkPoint
import com.retainpdf.android.data.InkRecordings
import com.retainpdf.android.data.InkStore
import com.retainpdf.android.data.InkStroke
import com.retainpdf.android.data.Library
import com.retainpdf.android.fixtures.GitHubFixture
import com.retainpdf.android.sync.SyncManager
import com.retainpdf.android.ui.drawStroke
import com.retainpdf.android.ui.AppViewModel
import com.retainpdf.android.ui.GitHubPapersDialog
import com.retainpdf.android.ui.PdfDocumentHolder
import com.retainpdf.android.ui.readLinks
import com.retainpdf.android.ui.readOutline
import com.retainpdf.android.ui.searchPdf
import com.retainpdf.android.ui.indexed
import com.retainpdf.android.ui.RetainTheme
import com.retainpdf.android.ui.RetainSkins
import com.retainpdf.android.ui.SkinState
import com.retainpdf.android.ui.SyncScreen
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDDestinationNameTreeNode
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.buffer
import okio.source
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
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
    private fun createBook(name: String = title, secondPageHeight: Int = 400, selectionSample: Boolean = false,
                           count: Int = 4, paragraphs: Boolean = false, blankPage: Int? = null,
                           outline: Boolean = false, scanned: Boolean = false, repeated: Boolean = false,
                           links: Boolean = false) {
        library.books().filter { it.title == name }.forEach { library.deleteBook(it.documentId) }
        val tmp = File.createTempFile("ink", ".pdf", context.cacheDir)
        val pdf = PdfDocument()
        try {
            for (i in 1..count) {
                val height = if (i == 2) secondPageHeight else 400
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(1000, height, i).create())
                if (i == blankPage) {
                    pdf.finishPage(page)
                    continue
                }
                if (scanned) {
                    val raster = Bitmap.createBitmap(500, 200, Bitmap.Config.ARGB_8888)
                    android.graphics.Canvas(raster).drawText("Scan $i", 30f, 60f, Paint().apply { textSize = 32f })
                    page.canvas.drawBitmap(raster, 0f, 0f, null)
                    pdf.finishPage(page)
                    continue
                }
                page.canvas.drawText("$name Page $i", 40f, 60f, Paint().apply { textSize = 24f })
                if (repeated && i == 2) {
                    val font = Paint().apply { textSize = 32f }
                    page.canvas.drawText("Probe and PROBE", 60f, 300f, font)
                    page.canvas.drawText("Third probe", 60f, height - 400f, font)
                }
                if (paragraphs && height > 1000) {
                    // 两端相距超过一屏，只有把对侧文字带到当前视窗才能同时读到。
                    val paint = Paint().apply { textSize = 28f }
                    if (name == title) page.canvas.drawText("Trial 47 results", 100f, 350f, paint)
                    else page.canvas.drawText("试验 47 的结果", 100f, height - 350f, paint)
                } else if (paragraphs && i == 2) {
                    val paint = Paint().apply { textSize = 24f }
                    if (name == title) {
                        page.canvas.drawText("Model 42 compares the results", 100f, 130f, paint)
                        page.canvas.drawText("with control 67.", 100f, 158f, paint)
                        page.canvas.drawText("Trial 85 is independent.", 100f, 315f, paint)
                    } else {
                        page.canvas.drawText("模型 42 比较各样本的结果。", 100f, 130f, paint)
                        page.canvas.drawText("对照组 67 的数据另列。", 100f, 210f, paint)
                        page.canvas.drawText("试验 85 独立进行。", 100f, 330f, paint)
                    }
                } else if (paragraphs) {
                    val paint = Paint().apply { textSize = 24f }
                    if (name == title) {
                        page.canvas.drawText("Model 42 compares the results", 100f, 130f, paint)
                        page.canvas.drawText("for each sample.", 100f, 158f, paint)
                        page.canvas.drawText("Trial 85 is independent.", 100f, 315f, paint)
                    } else {
                        page.canvas.drawText("补充说明", 100f, 130f, paint)
                        page.canvas.drawText("模型 42 对比各样本的结果。", 100f, 230f, paint)
                        page.canvas.drawText("试验 85 独立进行。", 100f, 330f, paint)
                    }
                }
                if (selectionSample) {
                    val paint = Paint().apply { textSize = 20f }
                    page.canvas.drawText("Selected result $i", 110f, 105f, paint)
                    page.canvas.drawText("Second line", 110f, 135f, paint)
                    page.canvas.drawText("Outside excerpt", 650f, 105f, paint)
                    // 中心分数线是矢量图形，无文字层。选区外侧的红块用于检测错误裁剪。
                    paint.color = Color.BLUE
                    page.canvas.drawRect(450f, 195f, 550f, 205f, paint)
                    paint.color = Color.RED
                    page.canvas.drawRect(330f, 190f, 380f, 210f, paint)
                }
                pdf.finishPage(page)
            }
            tmp.outputStream().use { pdf.writeTo(it) }
        } finally { pdf.close() }
        if (outline) {
            PDDocument.load(tmp.readBytes()).use { document ->
                val root = PDDocumentOutline()
                document.documentCatalog.documentOutline = root
                val part = PDOutlineItem().apply {
                    title = "Study"
                    setDestination(document.getPage(0))
                }
                root.addLast(part)
                part.addLast(PDOutlineItem().apply {
                    title = "Methods"
                    action = PDActionGoTo().apply {
                        destination = PDPageFitDestination().apply { page = document.getPage(1) }
                    }
                })
                part.addLast(PDOutlineItem().apply { title = "No destination" })
                root.addLast(PDOutlineItem().apply {
                    title = "Conclusion"
                    setDestination(document.getPage(count - 1))
                })
                document.save(tmp)
            }
        }
        if (links) PDDocument.load(tmp.readBytes()).use { document ->
            val first = document.getPage(0)
            val target = PDPageXYZDestination().apply { page = document.getPage(1); top = 600 }
            val end = PDPageFitDestination().apply { page = document.getPage(count - 1) }
            val catalog = document.documentCatalog
            catalog.names = PDDocumentNameDictionary(catalog).apply {
                dests = PDDestinationNameTreeNode().apply { names = mapOf("last" to end) }
            }
            fun link(x: Float, configure: PDAnnotationLink.() -> Unit) {
                first.annotations.add(PDAnnotationLink().apply {
                    rectangle = PDRectangle(x, 100f, 250f, 200f)
                    configure()
                })
            }
            link(50f) { action = PDActionGoTo().apply { destination = target } }
            link(650f) { destination = PDNamedDestination("last") }
            link(350f) { action = PDActionURI().apply { uri = "https://example.invalid/" } }
            link(350f) { destination = end; isHidden = true }
            link(350f) { destination = PDPageFitDestination().apply { pageNumber = 99 } }
            document.getPage(1).annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(100f, 200f, 500f, 400f)
                destination = end
            })
            document.save(tmp)
        }
        id = library.importPdf(tmp, "$name.pdf", count)
        tmp.delete()
        context.getSharedPreferences("reader", 0).edit()
            .remove("$id.mode").remove("$id.page").remove("$id.fraction").commit()
    }

    // 复用同一份本地 PDF，新建两个可按创建时间区分的译文任务。
    private fun addTranslation(job: String, pdfId: String = id) {
        db.use { sql ->
            val path = sql.query("SELECT stored_path FROM uploads WHERE content_hash=?", listOf(pdfId)).rows.single()[0]
            sql.exec("""INSERT INTO jobs(job_id,document_id,status,created_at,updated_at,command_json,request_json,log_tail_json)
                VALUES(?,?,'succeeded',?,?,'[]','{}','[]')""", listOf(job, id, job, job))
            sql.exec("INSERT INTO artifacts VALUES(?,?)", listOf(job, """{"output_pdf":"$path"}"""))
        }
    }

    private fun open(name: String = title): Activity {
        val activity = openLibrary()
        tap(name)
        desc("手写批注")
        return activity
    }

    private fun openLibrary() = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

    @Test fun localPdfImport() {
        val dir = File(context.cacheDir, "ink-camera/batch").apply { mkdirs() }
        val created = mutableListOf<String>()
        fun fixture(name: String, path: String): File {
            createBook(name)
            created += id
            val copy = library.sourcePdf(library.book(id)!!)!!.copyTo(File(dir, path), overwrite = true)
            library.deleteBook(id)
            return copy
        }
        fun uri(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.ink.camera", file)
        val first = fixture("Fixture A", "Sample.pdf")
        val duplicate = first.copyTo(File(dir, "Renamed.PDF"))
        val bad = File(dir, "Broken.pdf").apply { writeText("not a PDF") }
        val second = fixture("Fixture B", "other/Sample.pdf")
        val replacement = fixture("Fixture C", "replacement.pdf")
        val external = fixture("Fixture D", "External.pdf")
        var multi = false
        var cancelled = true
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
                multi = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) &&
                    intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.singleOrNull() == "application/pdf"
                if (cancelled) return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                val clip = ClipData.newRawUri("PDF", uri(first))
                for (file in listOf(bad, duplicate, second)) clip.addItem(ClipData.Item(uri(file)))
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().apply { clipData = clip })
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            openLibrary()
            icon("添加 PDF")
            instrumentation.waitForIdleSync()
            assertTrue(multi)
            assertNull(findFresh(By.text("导入结果"), 400))
            cancelled = false
            icon("添加 PDF")
            text("成功 2 · 重复 1 · 失败 1")
            text("Broken.pdf")
            text("Renamed.PDF")
            assertEquals(2, library.books().count { it.title == "Sample" })
            assertEquals(1L, db.use { it.query("SELECT COUNT(*) FROM uploads WHERE content_hash=?", listOf(created[0])).rows.single()[0] })
            // 删除已处理的输入；若重试时再次读取它们，成功与重复数都会改变。
            listOf(first, duplicate, second).forEach { assertTrue(it.delete()) }
            replacement.copyTo(bad, overwrite = true)
            tap("重试失败项")
            text("成功 3 · 重复 1 · 失败 0")
            assertNull(findFresh(By.text("重试失败项"), 400))
            tap("关闭")
            text("Broken")
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("import-") })
            context.startActivity(Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(uri(external), "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            text("External")
            assertNull(findFresh(By.text("导入结果"), 400))
            assertTrue(created.all { library.book(it)?.pageCount == 4 })
        } finally {
            instrumentation.removeMonitor(monitor)
            created.forEach { library.deleteBook(it) }
            dir.deleteRecursively()
        }
    }

    @Test fun librarySelection() {
        val names = listOf("Batch A", "Batch B", "Unselected")
        val books = names.map { createBook(it); id }
        val collection = library.createCollection("Test shelf")
        try {
            openLibrary()
            checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "Batch"
            // 两本目标书也存在于未筛选的列表，先等书架数量变为 2，避免误查上一次布局。
            text("2")
            text(names[0])
            text(names[1])
            assertNull(findFresh(By.text(names[2]), 400))
            tap("多选")
            tap(names[0])
            text("已选 1 本")
            tap(names[1])
            text("已选 2 本")
            tap("加入合集")
            tap("Test shelf")
            text("多选")
            assertEquals(2, library.collections().single { it.collectionId == collection }.count)
            icon("列表视图")
            tap("多选")
            tap("全选")
            text("已选 2 本")
            tap("阅读状态")
            tap("标为读完")
            text("多选")
            assertEquals(listOf("done", "done", "unread"), books.map { library.book(it)!!.readingStatus })
            tap("多选")
            tap("全选")
            tap("移出合集")
            tap("Test shelf")
            text("多选")
            assertEquals(0, library.collections().single { it.collectionId == collection }.count)
            tap("多选")
            tap(names[1])
            text("已选 1 本")
            device.pressBack()
            text("多选")
            assertTrue(books.all { library.book(it) != null })
        } finally {
            library.deleteCollection(collection)
            books.forEach { library.deleteBook(it) }
        }
    }

    // 先停在长页中段。宿主强停后重启，核对对照模式的分母和页内偏移。
    @Test fun libraryContinue() {
        val prefs = context.getSharedPreferences("reader", 0)
        val sample = "Continue sample"
        val translation = "Long translation"
        if (InstrumentationRegistry.getArguments().getString("resume") != "yes") {
            createBook(translation, secondPageHeight = 4000, count = 6)
            val translatedId = id
            createBook(sample, secondPageHeight = 4000)
            addTranslation("continue-job", translatedId)
            library.updateReadingStatus(id, "done")
            library.updateReadingStatus(id, "unread")
            open(sample)
            tap("对照")
            page("译文第 1 页", dual = true)
            tap("1 / 6")
            text("跳转到指定页")
            checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "2"
            tap("跳转")
            text("2 / 6")
            val box = page("原文第 2 页", dual = true)
            // 阅读模式下长按拖动会触发框选，使用普通滑动并等待惯性滚动结束。
            assertTrue(device.swipe(box.centerX(), box.bottom - 100, box.centerX(), box.centerY(), 100))
            SystemClock.sleep(900)
            text("2 / 6")
            val fraction = prefs.getFloat("$id.fraction", 0f)
            assertTrue("page fraction $fraction", fraction in 0.04f..0.8f)
            assertEquals(1, prefs.getInt("$id.page", -1))
            assertEquals("unread", library.book(id)!!.readingStatus)
            assertTrue(context.getSharedPreferences("qa", 0).edit().putFloat("before", fraction).commit())
            return
        }
        id = library.books().single { it.title == sample }.documentId
        val before = context.getSharedPreferences("qa", 0).getFloat("before", -1f)
        assertTrue(before > 0f)
        openLibrary()
        text("继续阅读")
        awaitNodes(By.text("对照 2 / 6 页"), 2)
        icon("列表视图")
        instrumentation.waitForIdleSync()
        awaitNodes(By.text("对照 2 / 6 页"), 2)
        tap("继续阅读")
        text("2 / 6")
        page("译文第 2 页", dual = true)
        page("原文第 2 页", dual = true)
        assertEquals(before, prefs.getFloat("$id.fraction", 0f), 0.003f)
        assertEquals("unread", library.book(id)!!.readingStatus)
        icon("返回")
        text("继续阅读")
        library.books().filter { it.title == sample || it.title == translation }.forEach { library.deleteBook(it.documentId) }
    }

    @Test fun readerOutline() {
        createBook("Longer PDF", count = 6)
        val translated = id
        try {
            createBook(secondPageHeight = 5000, outline = true)
            addTranslation("outline-job", translated)
            open()
            tap("原文")
            page(dual = false)
            val file = checkNotNull(library.sourcePdf(checkNotNull(library.book(id))))
            PdfDocumentHolder(file).use { reader ->
                val chapters = runBlocking { reader.readOutline() }.chapters
                assertEquals(listOf(0, 1, null, 3), chapters.map { it.page })
                assertEquals(listOf(0, 1, 1, 0), chapters.map { it.depth })
            }
            icon("打开侧栏")
            tap("目录")
            text("Methods")
            text("无页码")
            icon("折叠Study")
            desc("展开Study")
            assertNull(findFresh(By.text("Methods"), 300))
            icon("展开Study")
            tap("Methods")
            text("2 / 4")
            val box = page("原文第 2 页", dual = false)
            assertTrue(device.swipe(box.centerX(), box.bottom - 100, box.centerX(), box.centerY(), 90))
            SystemClock.sleep(900)
            val prefs = context.getSharedPreferences("reader", 0)
            val before = prefs.getFloat("$id.fraction", 0f)
            assertTrue("scrolled $before", before in 0.01f..0.9f)
            icon("打开侧栏")
            assertTrue(text("Methods").visibleBounds.intersectsVertically(text("当前").visibleBounds))
            tap("Conclusion")
            text("4 / 4")
            icon("打开侧栏")
            text("阅读侧栏")
            // 单栏与侧栏都有栏位按钮，选择侧栏内靠下的一组。
            device.findObjects(By.text("译文")).maxBy { it.visibleBounds.top }.click()
            text("共 6 页")
            text("这份 PDF 没有内置目录，可用缩略图翻页。")
            tap("缩略图")
            icon("译文第 6 页缩略图")
            page("译文第 6 页", dual = false)
            text("6 / 6")
            tap("返回原处")
            page("原文第 4 页", dual = false)
            text("4 / 4")
            tap("返回原处")
            page("原文第 2 页", dual = false)
            text("2 / 4")
            assertEquals(before, prefs.getFloat("$id.fraction", 0f), 0.003f)
            tap("返回原处")
            page(dual = false)
            assertNull(findFresh(By.text("返回原处"), 300))
        } finally { library.deleteBook(translated) }
    }

    private fun Rect.intersectsVertically(other: Rect) = top < other.bottom && bottom > other.top

    @Test fun readerScannedPages() {
        createBook(count = 24, blankPage = 1, scanned = true)
        open()
        page()
        icon("打开侧栏")
        tap("目录")
        text("这份 PDF 没有内置目录，可用缩略图翻页。")
        tap("搜索")
        checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "Scan"
        text("原文没有可提取的文字层，扫描件需先做 OCR。")
        tap("缩略图")
        desc("原文第 1 页缩略图")
        assertNull(findFresh(By.desc("原文第 24 页缩略图"), 250))
        icon("原文第 3 页缩略图")
        text("3 / 24")
        page("原文第 3 页")
        tap("返回原处")
        text("1 / 24")
        page()
    }

    @Test fun readerSearch() {
        createBook("Parallel", secondPageHeight = 5000, count = 6, repeated = true)
        val translated = id
        try {
            createBook(secondPageHeight = 5000, repeated = true)
            addTranslation("search-job", translated)
            open()
            tap("对照")
            page(dual = true)
            val file = checkNotNull(library.sourcePdf(checkNotNull(library.book(id))))
            PdfDocumentHolder(file).use { reader ->
                val hits = runBlocking { reader.searchPdf(BookPane.SOURCE, "probe") }.hits
                assertEquals(listOf(1, 1, 1), hits.map { it.page })
                val boxes = hits.map { it.boxes.single() }
                assertTrue("glyph positions $boxes", boxes[0].left in .05f..0.08f &&
                    boxes[0].right < boxes[1].left && boxes[2].center.y in .89f..0.94f)
            }
            icon("打开侧栏")
            checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "probe"
            text("找到 6 处匹配")
            tap("原文第 2 页 · 第 1 处")
            text("1 / 6 处")
            val activeSource = "原文第 2 页有 3 处搜索标记，包含当前匹配"
            page(activeSource, dual = true)
            icon("下一处")
            text("2 / 6 处")
            icon("下一处")
            text("3 / 6 处")
            page(activeSource, dual = true)
            val prefs = context.getSharedPreferences("reader", 0)
            assertTrue("third hit not visible", prefs.getFloat("$id.fraction", 0f) > 0.4f)
            icon("下一处")
            text("4 / 6 处")
            page("译文第 2 页有 3 处搜索标记，包含当前匹配", dual = true)
            desc("原文第 2 页有 3 处搜索标记")
            icon("上一处")
            text("3 / 6 处")
            tap("返回原处")
            page(dual = true)
            text("1 / 6")
            assertNull(findFresh(By.desc("下一处"), 300))
            icon("打开侧栏")
            tap("原文第 2 页 · 第 1 处")
            icon("上一处")
            text("6 / 6 处")
            icon("关闭搜索标记")
            assertNull(findFresh(By.desc("下一处"), 300))
            assertNull(findFresh(By.descContains("处搜索标记"), 300))
            tap("返回原处")
            page(dual = true)
        } finally { library.deleteBook(translated) }
    }

    @Test fun readerLinks() {
        createBook("Link translation", count = 6, links = true)
        val other = id
        try {
            createBook(secondPageHeight = 5000, links = true)
            addTranslation("links-job", other)
            open()
            val file = checkNotNull(library.sourcePdf(checkNotNull(library.book(id))))
            PdfDocumentHolder(file).use { holder ->
                val links = runBlocking { holder.readLinks(0) }
                assertEquals(listOf(1, 3), links.map { it.target.page })
                assertEquals(.88f, links.first().target.fraction, .001f)
                assertEquals(3, runBlocking { holder.readLinks(1) }.single().target.page)
            }
            fun follow(box: Rect, percent: Int) {
                assertTrue(device.click(box.left + box.width() * percent / 100, box.centerY()))
            }
            follow(page("译文第 1 页", dual = false), 75)
            text("6 / 6")
            page("译文第 6 页", dual = false)
            tap("返回原处")
            page("译文第 1 页", dual = false)
            tap("对照")
            follow(page(dual = true), 18)
            text("2 / 6")
            page("原文第 2 页", dual = true)
            val fraction = context.getSharedPreferences("reader", 0).getFloat("$id.fraction", 0f)
            assertTrue("expected link to land inside page: $fraction", fraction > .25f)
            tap("返回原处")
            follow(page("译文第 1 页", dual = true), 75)
            text("6 / 6")
            page("译文第 6 页", dual = true)
            tap("返回原处")
            page(dual = true)
            assertTrue(strokes().isEmpty())
        } finally { library.deleteBook(other) }
    }

    @Test fun readerImmersive() {
        createBook(links = true, paragraphs = true)
        addTranslation("immersive-job")
        open()
        tap("对照")
        page(dual = true)
        icon("打开侧栏")
        tap("沉浸阅读")
        text("退出沉浸")
        assertNull(findFresh(By.desc("手写批注"), 250))
        assertNull(findFresh(By.desc("添加资料"), 250))
        val box = page(dual = true)
        assertTrue(device.click(box.left + box.width() * 3 / 4, box.centerY()))
        text("返回原处")
        page("译文第 4 页", dual = true)
        tap("返回原处")
        val first = page(dual = true)
        // 段落末尾位于链接区域外。单击继续触发对照，双击、长按和笔尖行为由原有回归覆盖。
        assertTrue(device.click(first.left + first.width() / 6, first.top + first.height() * 308 / 400))
        text("再点高亮文字打开菜单")
        tap("退出沉浸")
        desc("手写批注")
        desc("添加资料")
        icon("打开侧栏")
        tap("沉浸阅读")
        text("退出沉浸")
        device.pressBack()
        desc("手写批注")
        write()
        icon("更多工具")
        tap("搜索与书签")
        text("阅读侧栏")
        assertNull(findFresh(By.text("沉浸阅读"), 250))
        icon("收起侧栏")
        assertTrue(strokes().isEmpty())
        draw(page(dual = true), .5f, MotionEvent.TOOL_TYPE_STYLUS)
        awaitStrokes(1)
        page(dual = true)
        assertNull(findFresh(By.text("返回原处"), 250))
    }

    @Test fun readerSummarySkins() {
        createBook()
        open()
        icon("打开侧栏")
        tap("汇总")
        text("还没有摘录")
        // Compose 的文字子节点始终可用，直接验证禁用的按钮不会调起文件选择器。
        val monitor = instrumentation.addMonitor(android.content.IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
            addDataType("text/markdown")
            addCategory(Intent.CATEGORY_OPENABLE)
        }, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            tap("导出 Markdown")
            instrumentation.waitForIdleSync()
            assertEquals(0, monitor.hits)
            text("还没有摘录")
        } finally { instrumentation.removeMonitor(monitor) }
        icon("收起侧栏")
        icon("返回")
        text(title)
        library.addFavorite(id, 2, BookPane.SOURCE, "Saved bookmark", "")
        mark("Missing translation", "translated", 1, .5)
        val original = SkinState.current.value
        try {
            open()
            for (skin in RetainSkins) {
                SkinState.set(context, skin.id)
                instrumentation.waitForIdleSync()
                icon("打开侧栏")
                tap("汇总")
                text("仅供查看 · 本机没有这一页")
                tap("Missing translation")
                text("阅读侧栏")
                text("导出 Markdown")
                tap("Saved bookmark")
                page("原文第 3 页", dual = false)
                icon("打开侧栏")
                tap("沉浸阅读")
                text("退出沉浸")
                tap("返回原处")
                page(dual = false)
                tap("退出沉浸")
                desc("手写批注")
            }
        } finally { SkinState.set(context, original) }
    }

    @Test fun readerSummary() {
        createBook("Other notes")
        val other = id
        library.addFavorite(other, 1, BookPane.SOURCE, "Not this paper", "")
        val dir = File(context.cacheDir, "ink-camera").apply { mkdirs() }
        val file = File.createTempFile("summary-", ".md", dir).apply { writeText("unchanged") }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.ink.camera", file)
        var cancelled = true
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                assertEquals("text/markdown", intent.type)
                assertEquals("$title.md", intent.getStringExtra(Intent.EXTRA_TITLE))
                if (cancelled) return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            createBook(secondPageHeight = 5000)
            addTranslation("summary-job")
            library.addFavorite(id, 2, BookPane.TRANSLATED, "Quote three", "这是笔记")
            library.addFavorite(id, 0, BookPane.SOURCE, "First bookmark", "")
            mark("Middle highlight", "source", 2, .81)
            mark("Long quote", "translated", 4, .2)
            val full = "内容".repeat(400) + "结尾"
            db.use { it.exec("UPDATE item_annotations SET quote_exact=? WHERE item_id='Long quote'", listOf(full)) }
            open()
            page("译文第 1 页", dual = false)
            icon("打开侧栏")
            tap("汇总")
            text("共 4 条")
            assertTrue(text("First bookmark").visibleBounds.top < text("Middle highlight").visibleBounds.top)
            tap("Middle highlight")
            page("原文第 2 页", dual = false)
            assertTrue(context.getSharedPreferences("reader", 0).getFloat("$id.fraction", 0f) > .4f)
            tap("返回原处")
            page("译文第 1 页", dual = false)
            icon("打开侧栏")
            tap("这是笔记")
            page("译文第 3 页", dual = false)
            icon("打开侧栏")
            tap("导出 Markdown")
            instrumentation.waitForIdleSync()
            assertEquals("unchanged", file.readText())
            cancelled = false
            tap("导出 Markdown")
            text("Markdown 已保存")
            val output = file.readText()
            assertTrue(output.startsWith("# $title\n"))
            assertEquals(listOf(1, 2, 3, 4).map { "## 第 $it 页" }, output.lines().filter { it.startsWith("## ") })
            assertTrue(output.contains("原文 · 书签") && output.contains("译文 · 笔记"))
            assertTrue(output.contains("Quote three") && output.contains("这是笔记"))
            assertTrue(output.contains("Middle highlight") && output.contains(full))
            assertTrue(!output.contains("Not this paper"))
        } finally {
            instrumentation.removeMonitor(monitor)
            file.delete()
            library.deleteBook(other)
        }
    }

    @Test fun libraryThumbnails() {
        createBook(selectionSample = true, secondPageHeight = 1600)
        val documents = File(db.dataRoot, "documents/$id")
        val cached = File(context.cacheDir, "thumbs/$id.jpg")
        fun awaitThumbnail() {
            val deadline = SystemClock.uptimeMillis() + 5000
            while (!cached.isFile && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
            assertTrue("missing local PDF thumbnail", cached.length() > 0)
        }
        assertTrue(!cached.exists() && !documents.exists())
        openLibrary()
        val gridLeft = text(title).visibleBounds.left
        awaitThumbnail()
        val bitmap = checkNotNull(BitmapFactory.decodeFile(cached.path))
        try {
            assertEquals(640, bitmap.width)
            assertEquals(256, bitmap.height)
            val center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
            assertTrue(Color.blue(center) > 200 && Color.red(center) < 50)
            assertEquals(Color.WHITE, bitmap.getPixel(10, 10))
        } finally {
            bitmap.recycle()
        }
        assertTrue(!documents.exists())
        val firstWrite = cached.lastModified()
        icon("列表视图")
        device.waitForIdle()
        assertTrue(text(title).visibleBounds.left > gridLeft)
        assertEquals(firstWrite, cached.lastModified())
        // 模拟两个同步文件均存在、但 Coil 无法解码。应跳过它们并从原文重建缓存。
        assertTrue(documents.mkdirs())
        val cover = File(documents, "cover.jpg").apply { writeText("broken cover") }
        val thumbnail = File(documents, "thumbnail.jpg").apply { writeText("broken thumbnail") }
        assertTrue(cached.delete())
        icon("网格视图")
        awaitThumbnail()
        assertEquals("broken cover", cover.readText())
        assertEquals("broken thumbnail", thumbnail.readText())
        cached.copyTo(cover, overwrite = true)
        cached.copyTo(thumbnail, overwrite = true)
        runBlocking {
            assertEquals(thumbnail, library.thumbnail(id))
            assertEquals(cover, library.thumbnail(id, setOf(thumbnail)))
            assertEquals(cached, library.thumbnail(id, setOf(thumbnail, cover)))
        }
        library.deleteBook(id)
        assertTrue(!cached.exists())
    }

    // Compose 在原位更新文本、面板和输入框时，无障碍空闲可能早于下一次重绘。
    // 每次轮询重新读取当前窗口，避免一直匹配旧子树。
    private fun findFresh(selector: BySelector, timeoutMs: Long = 4500): UiObject2? {
        val end = SystemClock.uptimeMillis() + timeoutMs
        do {
            refreshNodes()
            device.findObject(selector)?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < end)
        return null
    }

    private fun text(name: String) = checkNotNull(findFresh(By.text(name))) { "no text $name" }
    // 替换列表或关闭弹窗时无障碍树会暂时清空，等目标节点全部出现后再点按。
    private fun awaitNodes(selector: BySelector, expected: Int): List<UiObject2> {
        val end = SystemClock.uptimeMillis() + 4500
        var nodes: List<UiObject2>
        do {
            refreshNodes()
            nodes = device.findObjects(selector)
            if (nodes.size == expected) return nodes
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < end)
        error("Expected $expected nodes for $selector, found ${nodes.size}")
    }
    private fun desc(name: String) = checkNotNull(findFresh(By.desc(name))) { "no description $name" }
    private fun tap(name: String) { text(name).click() }
    private fun icon(name: String) { desc(name).click() }
    private fun openReaderAi() {
        // 宽屏工具栏显示带文字的按钮，窄屏使用图标的无障碍描述。
        (findFresh(By.text("AI 问答"), 350) ?: desc("AI 问答")).click()
    }
    private fun refreshNodes() {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
    }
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
            instrumentation.waitForIdleSync()
            refreshNodes()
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
        val visible = device.findObjects(By.desc(Pattern.compile("[原译]文第 [0-9]+ 页"))).map { it.contentDescription to it.visibleBounds }
        val prefs = context.getSharedPreferences("reader", 0)
        val position = prefs.getInt("$id.page", -1) to prefs.getFloat("$id.fraction", -1f)
        error("Page did not stabilize: $name, dual=$dual, bounds=$previous position=$position visible=$visible")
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

    @Test fun penMicroMoves() {
        createBook()
        val activity = open()
        write()
        val box = page()
        val dp = context.resources.displayMetrics.density
        // 在落笔处轻微晃动并短暂加力，检查数据库里只有一个带压力的墨点。
        batchedPen(activity, 40) { i ->
            x = box.centerX() + (if (i == 0) 0f else if (i % 2 == 0) 0.5f else -0.5f) * dp
            y = box.centerY() + (if (i == 0) 0f else 0.4f) * dp
            pressure = if (i == 20) 0.85f else 0.12f
        }
        val dot = awaitStrokes(1).single().points
        assertEquals(1, dot.size)
        assertTrue(dot.single().pressure > 1.5f)

        // 每帧前进 0.48 dp，比静止半径小。累计位移必须能起笔，横向轻摆应被抑制。
        batchedPen(activity, 75) { i ->
            val wobble = sin(2 * PI * 6 * i * 16 / 1000).toFloat()
            x = box.centerX() + (0.6f * 0.48f * i - 0.8f * wobble) * dp
            y = box.centerY() + (0.8f * 0.48f * i + 0.6f * wobble) * dp
            pressure = 1f
        }
        val points = awaitStrokes(2).last().points
        val origin = points.first()
        fun dx(i: Int) = (points[i].x - origin.x) * box.width() / dp
        fun dy(i: Int) = (points[i].y - origin.y) * box.height() / dp
        fun distance(i: Int) = dx(i) * 0.6f + dy(i) * 0.8f
        val body = points.indices.filter { distance(it) in 6f..32f }
        assertTrue("slow line has ${body.size} body samples", body.size >= 35)
        val rms = sqrt(body.map {
            val error = dy(it) * 0.6f - dx(it) * 0.8f
            (error * error).toDouble()
        }.average())
        val report = "slow pen RMS=$rms dp, length=${distance(points.lastIndex)} dp"
        android.util.Log.i("InkSmoke", report)
        assertTrue(report, rms < 0.25)
        assertEquals(36f, distance(points.lastIndex), 0.1f)
    }

    private fun withSelectionServer(
        autoReplies: Boolean = true,
        replyTexts: List<String> = listOf("Selection answer 1", "Selection answer 2"),
        test: (MockWebServer) -> Unit,
    ) {
        val ai = AiChat(db)
        val previous = ai.settings()
        check(!previous.hasKey)
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            try {
                ai.saveSettings("custom", "http://127.0.0.1:${server.port}/v1", "test", AiProviders.PROTOCOL_RESPONSES, "unused")
                if (autoReplies) for (reply in replyTexts) server.enqueue(MockResponse().setBody(JSONObject().put("output_text", reply).toString()))
                test(server)
            } finally {
                ai.saveSettings(previous.provider, previous.baseUrl, previous.model, previous.protocol, null)
                db.syncDb.stateSet("ai_key", "")
            }
        }
    }

    private fun MockWebServer.nextBody(): JSONObject {
        val request = checkNotNull(takeRequest(6, TimeUnit.SECONDS)) { "Missing selection request" }
        assertEquals("/v1/responses", request.path)
        return JSONObject(request.body.readUtf8())
    }

    private fun MockWebServer.nextTurns(expectedPage: String? = null): List<Pair<String, String>> {
        val input = nextBody().getJSONArray("input")
        return List(input.length()) { index ->
            val message = input.getJSONObject(index)
            val parts = message.getJSONArray("content")
            assertEquals(1, parts.length())
            val text = parts.getJSONObject(0).getString("text")
            val content = if (expectedPage != null && index == input.length() - 1) {
                assertTrue(text.startsWith("【当前论文参考资料】") && text.contains(expectedPage))
                text.substringAfter("\n\n【用户问题】\n")
            } else text
            message.getString("role") to content
        }
    }

    @Test fun selectedTextQuestion() {
        createBook(selectionSample = true)
        addTranslation("selection-translation")
        withSelectionServer { server ->
            open()
            tap("对照")
            jump(1, 2)
            tap("框选提问")
            val box = page("译文第 2 页", dual = true)
            // 从右下向左上框住两行，排除同一行的另一栏和上方标题。
            assertTrue(device.swipe(box.centerX(), box.top + box.height() * 38 / 100,
                box.left + box.width() / 50, box.top + box.height() / 5, 28))
            text("询问 AI · 译文第 2 页")
            text("发送文字")
            val field = checkNotNull(device.wait(Until.findObject(By.textContains("Selected result 2")), 5000))
            assertTrue(field.text.contains("Second line"))
            assertTrue(!field.text.contains("Outside") && !field.text.contains("Page"))
            tap("推导公式")
            desc("选区截图预览")
            tap("选区文字")
            tap("解释选段")
            assertEquals(0, server.requestCount)
            tap("发送文字")
            val body = server.nextBody()
            val parts = body.getJSONArray("input").getJSONObject(0).getJSONArray("content")
            assertEquals(1, parts.length())
            val question = parts.getJSONObject(0).getString("text")
            assertTrue(question.contains("译文第 2 页") && question.contains("Selected result 2") &&
                question.contains("Second line") && question.contains("解释选中内容"))
            assertTrue(!question.contains("Outside") && !question.contains("Page"))
            text("Selection answer 1")
            val conversation = library.conversations().single { it.documentId == id }
            assertEquals(listOf(question, "Selection answer 1"), library.messages(conversation.conversationId).map { it.content })
            assertTrue(page("译文第 2 页", dual = true).right < desc("发送").visibleBounds.left)
            assertTrue(strokes(1, "selection-translation").isEmpty())
            // 保持右侧对话打开，从左侧原文再问一次，修改摘录并填写自己的问题。
            tap("框选提问")
            text("取消框选")
            device.pressBack()
            text("框选提问")
            text("Selection answer 1")
            tap("框选提问")
            text("取消框选")
            val source = page("原文第 2 页", dual = true)
            // 起点避开系统保留的左边缘返回手势区。
            assertTrue(device.swipe(source.left + source.width() * 8 / 100, source.top + source.height() / 5,
                source.centerX(), source.top + source.height() * 38 / 100, 26))
            text("询问 AI · 原文第 2 页")
            val quote = checkNotNull(device.wait(Until.findObject(
                By.clazz("android.widget.EditText").textContains("Selected result 2")), 5000))
            val x = quote.visibleBounds.centerX()
            quote.text = "Corrected excerpt"
            device.waitForIdle()
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            val fields = device.findObjects(By.clazz("android.widget.EditText")).filter {
                it.visibleBounds.centerX() == x
            }.sortedBy { it.visibleBounds.top }
            assertEquals(2, fields.size)
            assertTrue(fields.first().text.contains("Corrected excerpt"))
            fields.last().text = "Why?"
            tap("发送文字")
            val second = server.nextBody().getJSONArray("input")
            assertEquals(3, second.length())
            val followUp = second.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("text")
            assertEquals("【选区文字 · 原文第 2 页】\n> Corrected excerpt\n\nWhy?", followUp)
            text("Selection answer 2")
            assertEquals(4, library.messages(conversation.conversationId).size)
        }
    }

    @Test fun selectedFormulaQuestion() {
        createBook(selectionSample = true)
        withSelectionServer { server ->
            open()
            val box = page()
            repeat(2) { device.click(box.centerX(), box.centerY()); SystemClock.sleep(90) }
            SystemClock.sleep(350)
            tap("框选提问")
            text("取消框选")
            assertTrue(device.swipe(box.centerX() - box.width() / 5, box.centerY() - box.height() / 5,
                box.centerX() + box.width() / 5, box.centerY() + box.height() / 5, 30))
            text("询问 AI · 原文第 1 页")
            desc("选区截图预览")
            tap("推导公式")
            assertEquals(0, server.requestCount)
            tap("发送截图")
            val parts = server.nextBody().getJSONArray("input").getJSONObject(0).getJSONArray("content")
            assertEquals(2, parts.length())
            val question = parts.getJSONObject(0).getString("text")
            assertTrue(question.contains("选区截图 · 原文第 1 页") && question.contains("分步推导"))
            val image = parts.getJSONObject(1)
            assertEquals("input_image", image.getString("type"))
            val bytes = Base64.getDecoder().decode(image.getString("image_url").removePrefix("data:image/png;base64,"))
            val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(800f, bitmap.width.toFloat(), 12f)
                assertEquals(320f, bitmap.height.toFloat(), 12f)
                assertEquals(Color.BLUE, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                assertTrue((0 until bitmap.width).none { bitmap.getPixel(it, bitmap.height / 2) == Color.RED })
            } finally {
                bitmap.recycle()
            }
            text("Selection answer 1")
            val conversation = library.conversations().single { it.documentId == id }
            assertEquals(listOf(question, "Selection answer 1"), library.messages(conversation.conversationId).map { it.content })
            checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 3000)).text = "What next?"
            icon("发送")
            val followUp = server.nextBody()
            assertEquals(3, followUp.getJSONArray("input").length())
            assertTrue(!followUp.toString().contains("base64") && !followUp.toString().contains("input_image"))
            text("Selection answer 2")
        }
    }

    @Test fun selectionCancelAndInk() {
        createBook(selectionSample = true)
        open()
        val box = page()
        tap("框选提问")
        device.pressBack()
        text("框选提问")
        tap("框选提问")
        text("取消框选")
        assertTrue(device.swipe(box.centerX() - 120, box.centerY() - 60,
            box.centerX() + 120, box.centerY() + 60, 25))
        desc("选区截图预览")
        tap("取消")
        text("框选提问")
        fun mark() {
            assertTrue(device.drag(box.centerX() - 200, box.centerY() - 60,
                box.centerX() + 200, box.centerY() + 60, 25))
        }
        mark()
        text("询问 AI · 原文第 1 页")
        text("请先在设置 → AI 接口中配置模型和 API Key。")
        // 预览替换加载提示时会改变弹窗高度，等取消按钮到达最终位置再点。
        desc("选区截图预览")
        tap("取消")
        assertTrue(device.wait(Until.gone(By.text("询问 AI · 原文第 1 页")), 3000))
        write()
        val paper = page()
        draw(paper, 0.5f)
        val original = awaitStrokes(1)
        icon("框选笔迹")
        // draw 的笔画覆盖页宽 20% 到 80%。框住整笔，避免只选中一块空白区域。
        assertTrue(device.swipe(paper.left + paper.width() / 10, paper.top + paper.height() * 2 / 5,
            paper.right - paper.width() / 10, paper.top + paper.height() * 3 / 5, 25))
        text("已选 1 项")
        tap("询问 AI")
        text("询问 AI · 原文第 1 页")
        desc("选区截图预览")
        tap("取消")
        assertTrue(device.wait(Until.gone(By.text("询问 AI · 原文第 1 页")), 3000))
        icon("取消选择")
        assertEquals(original, strokes())
        assertTrue(library.conversations().none { it.documentId == id })
    }

    // 生成时的进度动画可能让 UiAutomator 一直等到下一块 SSE 已经到达。
    // 只在检查流式中间态时缩短框架的空闲等待，仍由 findFresh 等待真实文本。
    private fun whileStreaming(block: () -> Unit) {
        val config = Configurator.getInstance()
        val previous = config.waitForIdleTimeout
        try {
            config.setWaitForIdleTimeout(100L)
            block()
        } finally {
            config.setWaitForIdleTimeout(previous)
        }
    }

    // 仅在本机处理这一条合成请求。等页面确实显示首段后再写第二段，避免冷启动
    // WebView 或无障碍查询较慢时，固定间隔的第二段已把待检查的中间状态覆盖。
    private fun ServerSocket.sendInParts(partial: String, answer: String, checkPartial: () -> Unit) {
        fun delta(text: String) =
            "data: {\"type\":\"response.output_text.delta\",\"delta\":" + JSONObject.quote(text) + "}\n\n"
        check(answer.startsWith(partial))
        val first = delta(partial).toByteArray()
        val last = (delta(answer.drop(partial.length)) + "data: [DONE]\n\n").toByteArray()
        soTimeout = 6000
        whileStreaming {
            icon("发送")
            accept().use { socket ->
                socket.soTimeout = 6000
                val input = socket.getInputStream().source().buffer()
                check(input.readUtf8LineStrict() == "POST /v1/responses HTTP/1.1")
                var length = 0L
                while (true) {
                    val line = input.readUtf8LineStrict()
                    if (line.isEmpty()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toLong()
                }
                check(length in 1L..65536L)
                input.skip(length)
                val output = socket.getOutputStream()
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n" +
                    "Content-Length: " + (first.size + last.size) + "\r\n\r\n").toByteArray())
                output.write(first)
                output.flush()
                checkPartial()
                output.write(last)
                output.flush()
            }
        }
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
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            try {
                ai.saveSettings("custom", "http://127.0.0.1:${server.localPort}/v1", "test", AiProviders.PROTOCOL_RESPONSES, "unused")
                open()
                openReaderAi()
                tap(name)
                checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 3000)).text = question
                server.sendInParts("##", answer) {
                    text("##")
                    text("停止")
                    text(question)
                }
                desc("发送")
                text("复制")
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

    // 直接检查本地排版结果及实际高度，避免把源码或不可见的 WebView 当作渲染成功。
    private fun awaitMath(activity: Activity, condition: String) {
        fun find(view: View): WebView? {
            if (view is WebView && view.isShown) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                find(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        val end = SystemClock.uptimeMillis() + 7500
        var state = "missing WebView"
        while (SystemClock.uptimeMillis() < end) {
            val latch = CountDownLatch(1)
            var rendered = false
            instrumentation.runOnMainSync {
                val view = find(activity.window.decorView)
                if (view == null) latch.countDown() else {
                    check(!view.settings.allowFileAccess && !view.settings.allowContentAccess && view.settings.blockNetworkLoads)
                    view.evaluateJavascript("""(function() {
                        const q = s => document.querySelector(s);
                        const root = q('#answer');
                        return [!!(root && ($condition)), document.querySelectorAll('.katex').length,
                            root ? root.offsetHeight * devicePixelRatio : 0];
                    })()""") { result ->
                        state = "result=$result viewHeight=" + view.height
                        if (result.startsWith("[")) {
                            val values = org.json.JSONArray(result)
                            rendered = values.getBoolean(0) && values.getDouble(2) > 0 &&
                                view.height + 3 >= values.getDouble(2)
                        }
                        latch.countDown()
                    }
                }
            }
            check(latch.await(2, TimeUnit.SECONDS))
            if (rendered) return
            SystemClock.sleep(100)
        }
        error("Formula not laid out: $state")
    }

    @Test fun streamingMath() {
        createBook()
        val ai = AiChat(db)
        val previous = ai.settings()
        check(!previous.hasKey)
        val name = "离线公式测试"
        val conversation = ai.ensureMainConversation(id, name)
        val question = "Explain \\(a+b\\)"
        val partial = "结果 \\(\\frac{1}{\\sqrt{x}}\\)，\\[\\begin{pmatrix}a & b"
        val answer = partial + " \\\\ c & d\\end{pmatrix}\\]\n" +
            "\\[\\begin{aligned}\nS &= \\sum_{i=1}^n \\alpha_i^2 \\\\\nI &= \\int_0^1 x^2\\,dx\n\\end{aligned}\\]\n" +
            "\\(\\badCommand{z}\\) <img src=x>"
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            try {
                ai.saveSettings("custom", "http://127.0.0.1:${server.localPort}/v1", "test", AiProviders.PROTOCOL_RESPONSES, "unused")
                val activity = open()
                openReaderAi()
                tap(name)
                checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 3000)).text = question
                server.sendInParts(partial, answer) {
                    awaitMath(activity, "q('.mfrac') && q('.sqrt') && !q('.mtable') && root.textContent.includes('pmatrix')")
                    text("停止")
                }
                desc("发送")
                text("复制")
                val done = "q('.mfrac') && q('.sqrt') && document.querySelectorAll('.display .mtable').length === 2 && " +
                    "q('msubsup') && q('munderover') && q('msup') && q('math') && !q('img') && " +
                    "root.textContent.includes('badCommand') && document.fonts.check('16px KaTeX_Main')"
                awaitMath(activity, done)
                text(question)
                assertEquals(listOf(question, answer), library.messages(conversation).map { it.content })
                device.pressBack()
                text("新对话")
                tap(name)
                awaitMath(activity, done)
                tap("复制")
                instrumentation.runOnMainSync {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    assertEquals(answer, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
                }
                // 首个连接已关闭，重读历史不应再连接模型。
                server.soTimeout = 300
                try {
                    server.accept().use { error("Unexpected request while reopening formula history") }
                } catch (_: SocketTimeoutException) {
                    // 没有第二次请求。
                }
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
        openReaderAi()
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
        openReaderAi()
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
        assertTrue(device.wait(Until.gone(By.text("新对话")), 3000))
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

    private fun audioButton(label: String, page: InkPage): UiObject2 {
        instrumentation.waitForIdleSync()
        val selector = if (label == "删除录音") By.desc(label) else By.text(label)
        findFresh(selector, 5000)?.let { return it }
        val count = db.use { InkRecordings(it).list(page).size }
        val states = listOf("本页录音", "播放", "停止", "确认删除", "点顶部麦克风开始录音",
            "录音删除失败", "本页录音读取失败", "${page.pane.label} · 第 ${page.index + 1} 页")
        error("Missing $label, clips=$count, visible=${states.filter { device.hasObject(By.text(it)) }}")
    }

    private fun stopAndDeleteClip(page: InkPage) {
        audioButton("播放", page).click()
        audioButton("停止", page).click()
        audioButton("播放", page)
        audioButton("删除录音", page).click()
        audioButton("确认删除", page).click()
    }

    private fun saveSilence(page: InkPage) {
        // 本地合成静音 PCM，不需要麦克风权限，也不读取系统相册。
        val seconds = 12
        val length = seconds * 16000
        val silence = ByteBuffer.allocate(length + 44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(length + 36); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8000); putInt(16000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(length)
        }
        db.use { InkRecordings(it).save(page, seconds * 1000L, silence.array().inputStream()) }
    }

    @Test fun githubDrive() {
        createBook("Drive test")
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        icon("同步")
        tap("GitHub 网盘")
        text("仓库（owner/repo）")
        GitHubFixture().use { remote ->
            val manager = SyncManager(context, remote.api)
            val readOnly = GitHubAccount(context)
            val drive = GitHubAccount(context, forSync = true)
            val source = PaperSource(remote.repository, "", "RetainPDF-Sync")
            val old = java.util.UUID.randomUUID().toString()
            fun scrollTo(label: String) {
                repeat(4) {
                    if (findFresh(By.text(label), 350) != null) return
                    device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4,
                        device.displayWidth / 2, device.displayHeight / 3, 40)
                    instrumentation.waitForIdleSync()
                }
                text(label)
            }
            try {
                readOnly.save(source, old)
                assertNull(drive.source())
                assertTrue(!runBlocking { manager.configureGitHub(source, "", "test", true) }.first)
                assertEquals(0, remote.requests)
                instrumentation.runOnMainSync {
                    activity.setContent {
                        RetainTheme {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                SyncScreen(manager, {}, {})
                            }
                        }
                    }
                }
                tap("GitHub 网盘")
                text("仓库（owner/repo）")
                fun fields(): List<UiObject2> {
                    refreshNodes()
                    return device.findObjects(By.clazz("android.widget.EditText")).sortedBy { it.visibleBounds.top }
                }
                fields()[0].text = remote.repository
                fields()[3].text = remote.token
                scrollTo("测试连接")
                tap("测试连接")
                assertTrue(findFresh(By.textStartsWith("读写测试通过")) != null)
                assertEquals(0, remote.commits)
                assertNull(drive.source())
                tap("保存并开启")
                scrollTo("确认开启同步")
                assertTrue(!manager.settings().enabled)
                tap("确认开启同步")
                val end = SystemClock.uptimeMillis() + 30000
                while (SystemClock.uptimeMillis() < end &&
                    (!manager.settings().enabled || manager.status.value.running || remote.files.keys.none { it.endsWith(".jsonl") })) {
                    if (manager.status.value.lastError != null) break
                    SystemClock.sleep(150)
                }
                assertTrue(manager.status.value.lastError, manager.status.value.lastRun?.optBoolean("ok") == true)
                assertTrue(remote.files.keys.any { it.endsWith(".pack") })
                assertTrue(remote.files.keys.any { it.endsWith(".jsonl") })
                assertEquals("github", manager.settings().transport)
                assertTrue(drive.tokenFor(source) == remote.token)
                assertTrue(readOnly.tokenFor(source) == old)
                assertTrue(!File(context.noBackupFilesDir, "github-sync.json").readText().contains(remote.token))
                assertTrue(remote.files.values.none { it.decodeToString().contains(remote.token) })
                val invalid = java.util.UUID.randomUUID().toString()
                assertTrue(!runBlocking { manager.configureGitHub(source, invalid, "test", true) }.first)
                assertTrue(drive.tokenFor(source) == remote.token)
            // 切到有同名格式文件的其它目录时，测试和保存都必须拒绝，原网盘仍能同步。
            val badTarget = source.copy(folder = "unrelated")
            remote.files["unrelated/format.json"] = "{}".encodeToByteArray()
            val beforeSwitch = remote.commits
            for (enable in listOf(false, true)) {
                val result = runBlocking { manager.configureGitHub(badTarget, "", "test", enable) }
                assertTrue(!result.first && result.second.contains("不是 RetainPDF"))
                assertEquals(source, drive.source())
                assertTrue(manager.settings().enabled && drive.tokenFor(source) == remote.token)
                assertEquals(beforeSwitch, remote.commits)
            }
                library.updateTitle(id, "Updated drive test")
                val report = runBlocking { manager.runOnce() }
                assertTrue((report?.exported ?: 0) > 0)
                val writes = remote.commits
                scrollTo("清除网盘配置")
                tap("清除网盘配置")
                text("网盘配置已清除，本机和仓库中的书库均已保留")
                assertNull(drive.source())
                assertTrue(!manager.settings().enabled)
                assertTrue(readOnly.tokenFor(source) == old)
                assertEquals(writes, remote.commits)
                assertEquals("Updated drive test", library.book(id)!!.title)
            } finally {
                runBlocking { manager.clearGitHub() }
                manager.updateSettings(enabled = false, transport = "folder")
                readOnly.clear()
                library.deleteBook(id)
                instrumentation.runOnMainSync { activity.finish() }
            }
        }
    }

    @Test fun githubPapers() {
        val account = GitHubAccount(context)
        assertNull(account.source())
        val repo = PaperSource("sample/research", "main", "")
        val secret = java.util.UUID.randomUUID().toString()
        val name = "GitHub fixture"
        createBook(name)
        val originalId = id
        val bytes = library.sourcePdf(library.book(id)!!)!!.readBytes()
        library.deleteBook(id)
        val revised = bytes + "\n% revision 2\n".encodeToByteArray()
        val revisedId = MessageDigest.getInstance("SHA-256").digest(revised).joinToString("") { "%02x".format(it) }
        fun tree(path: String, data: ByteArray = bytes): MockResponse {
            val digest = MessageDigest.getInstance("SHA-1")
            digest.update("blob ${data.size}\u0000".toByteArray())
            val sha = digest.digest(data).joinToString("") { "%02x".format(it) }
            return MockResponse().setBody("""{"truncated":false,"tree":[
                {"type":"blob","mode":"100644","path":"$path","sha":"$sha","size":${data.size}}]}""")
        }
        fun fields(): List<UiObject2> {
            refreshNodes()
            return device.findObjects(By.clazz("android.widget.EditText")).sortedBy { it.visibleBounds.top }
        }
        fun launch() = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity

        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val api = "http://127.0.0.1:${server.port}/".toHttpUrl()
            fun show(activity: MainActivity) {
                instrumentation.runOnMainSync {
                    val vm = ViewModelProvider(activity)[AppViewModel::class.java]
                    activity.setContent {
                        RetainTheme {
                            GitHubPapersDialog(vm, onClose = { activity.finish() }) { GitHubPapers(it, api) }
                        }
                    }
                }
                text("保存并导入")
            }
            try {
                val activity = launch()
                icon("设置")
                tap("从 GitHub 导入 PDF（只读）")
                tap("保存并导入")
                text("请填写 GitHub 仓库名，格式为 owner/repo")
                tap("关闭")
                text("从 GitHub 导入 PDF（只读）")
                // 只替换网络目的地，仍使用正式弹窗、Keystore、PDF 渲染器和数据库。
                show(activity)
                assertEquals(4, fields().size)
                fields()[0].text = repo.repository
                fields()[1].text = repo.branch
                fields()[3].text = secret
                server.enqueue(tree("folder/$name.PDF"))
                server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
                tap("保存并导入")
                text("新增 1 篇，已有 0 篇，失败 0 篇")
                assertEquals(repo, account.source())
                assertTrue(account.tokenFor(repo) == secret)
                assertTrue(!File(context.noBackupFilesDir, "github-papers.json").readText().contains(secret))
                assertTrue(runCatching { account.tokenFor(repo.copy(repository = "sample/other")) }.isFailure)
                assertEquals(4, library.book(originalId)!!.pageCount)
                library.updateTitle(originalId, "Local title")
                library.addFavorite(originalId, 1, BookPane.SOURCE, "Saved", "Keep")
                tap("关闭")
                show(launch())
                text("清除本机配置")
                server.enqueue(tree("renamed.pdf"))
                tap("保存并导入")
                text("新增 0 篇，已有 1 篇，失败 0 篇")
                assertEquals(3, server.requestCount)
                assertEquals("Local title", library.book(originalId)!!.title)
                assertEquals("Keep", library.favorites(originalId).single().note)
                server.enqueue(tree("folder/$name.PDF", revised))
                server.enqueue(MockResponse().setBody(Buffer().write(revised)))
                tap("保存并导入")
                text("新增 1 篇，已有 0 篇，失败 0 篇")
                assertEquals(name, library.book(revisedId)!!.title)
                assertEquals("Local title", library.book(originalId)!!.title)
                // 缓存命中也必须检查原文是否还在。仅移除测试包里的合成文件。
                check(library.sourcePdf(library.book(originalId)!!)!!.delete())
                server.enqueue(tree("renamed.pdf"))
                server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
                tap("保存并导入")
                text("新增 0 篇，已有 1 篇，失败 0 篇")
                assertEquals(7, server.requestCount)
                assertTrue(library.sourcePdf(library.book(originalId)!!)!!.readBytes().contentEquals(bytes))
                assertEquals("Keep", library.favorites(originalId).single().note)
                server.enqueue(MockResponse().setBody("""{"truncated":false,"tree":[]}"""))
                tap("保存并导入")
                text("指定目录中没有 PDF 文件")
                assertEquals("Local title", library.book(originalId)!!.title)
                server.enqueue(MockResponse().setResponseCode(401))
                fields()[3].text = java.util.UUID.randomUUID().toString()
                tap("保存并导入")
                text("令牌无效或已过期，请重新填写")
                assertTrue(account.tokenFor(repo) == secret)
                tap("清除本机配置")
                text("本机配置已清除，书架中的论文已保留")
                assertNull(account.source())
                assertTrue(library.sourcePdf(library.book(originalId)!!)!!.readBytes().contentEquals(bytes))
                open("Local title")
                page()
            } finally {
                account.clear()
                library.deleteBook(originalId)
                library.deleteBook(revisedId)
            }
        }
    }

    @Test fun annotationBackup() {
        val transfer = InstrumentationRegistry.getArguments().getString("transfer", "local")
        val exchange = checkNotNull(context.getExternalFilesDir(null))
        if (transfer == "receive") {
            assertTrue(library.books().isEmpty())
            id = library.importPdf(File(exchange, "fixture.pdf"), "$title.pdf", 4)
        } else createBook()
        val source = InkPage(id, BookPane.SOURCE, "", 0)
        val translated = InkPage(id, BookPane.TRANSLATED, "backup-translation", 1)
        addTranslation(translated.jobId)
        val pen = InkStroke(1, Color.RED, .006f, listOf(InkPoint(.1f, .15f), InkPoint(.7f, .15f)))
        val data = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, data))
        bitmap.recycle()
        val photo = InkStroke(2, 0, 0f, listOf(InkPoint(.4f, .3f), InkPoint(.6f, .6f)), data.toByteArray())
        if (transfer != "receive") {
            db.use {
                InkStore(it).save(source, InkEdit(listOf(pen, photo), false))
                InkStore(it).save(translated, InkEdit(listOf(pen), false))
            }
            saveSilence(source)
        }
        val dir = File(context.cacheDir, "ink-camera").apply { mkdirs() }
        val file = File.createTempFile("backup-", ".rpdfink", dir)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.ink.camera", file)
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT && intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            fun home() {
                instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                text(title)
            }
            fun preview() {
                icon("更多")
                tap("本书批注备份")
                tap("从备份恢复")
                text("恢复预览")
                text("1 本书 · 笔迹 2 · 插图 1 · 录音 1")
            }
            home()
            if (transfer == "receive") {
                File(exchange, "fixture.rpdfink").copyTo(file, overwrite = true)
                assertTrue(strokes().isEmpty() && strokes(1, translated.jobId).isEmpty())
            } else {
                icon("更多")
                tap("本书批注备份")
                tap("导出批注备份")
                text("批注备份已保存")
                tap("关闭")
                assertTrue(file.length() > 192000)
                if (transfer == "send") {
                    checkNotNull(library.sourcePdf(checkNotNull(library.book(id)))).copyTo(File(exchange, "fixture.pdf"))
                    file.copyTo(File(exchange, "fixture.rpdfink"))
                    return
                }
                db.use {
                    it.exec("DELETE FROM local_ink_strokes WHERE document_id=?", listOf(id))
                    it.exec("DELETE FROM local_ink_recordings WHERE document_id=?", listOf(id))
                }
            }
            preview()
            text("将新增 4 项，跳过重复 0 项、冲突 0 项。")
            tap("取消")
            assertTrue(strokes().isEmpty() && strokes(1, translated.jobId).isEmpty())
            assertTrue(db.use { InkRecordings(it).list(source).isEmpty() })
            preview()
            tap("确认恢复")
            text("已恢复 4 项批注")
            tap("关闭")
            preview()
            text("将新增 0 项，跳过重复 4 项、冲突 0 项。")
            assertTrue(!device.hasObject(By.text("确认恢复")))
            tap("取消")
            assertEquals(pen, strokes().first())
            assertTrue(photo.photo.contentEquals(strokes().last().photo))
            assertEquals(listOf(pen), strokes(1, translated.jobId))
            assertEquals(1, db.use { InkRecordings(it).list(source).size })
            icon("设置")
            tap("全书库批注备份")
            tap("导出批注备份")
            text("批注备份已保存")
            tap("从备份恢复")
            text("恢复预览")
            checkNotNull(findFresh(By.textContains("将新增 0 项")))
            tap("取消")
            open()
            tap("原文")
            page(dual = false)
            desc("批注插图")
            write()
            icon("更多工具")
            tap("本页录音")
            audioButton("播放", source).click()
            SystemClock.sleep(800)
            audioButton("停止", source).click()
            audioButton("播放", source)
        } finally {
            instrumentation.removeMonitor(monitor)
            file.delete()
        }
    }

    @Test fun media() {
        createBook()
        val page = InkPage(id, BookPane.SOURCE, "", 0)
        saveSilence(page)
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
            assertEquals(1, db.use { InkRecordings(it).list(page).size })
            audioButton("原文 · 第 1 页", page)
            stopAndDeleteClip(page)
            val deadline = SystemClock.uptimeMillis() + 5000
            while (db.use { InkRecordings(it).list(page).isNotEmpty() } && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(80)
            }
            assertTrue(db.use { InkRecordings(it).list(page).isEmpty() })
            audioButton("点顶部麦克风开始录音", page)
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
            audioButton("播放", start)
            assertEquals(3, device.findObjects(By.text("播放")).size)
            stopAndDeleteClip(start)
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
        // 确认弹窗会遮住书名。等异步删除落库并回到书架，再检查续读和书卡均已消失。
        val deadline = SystemClock.uptimeMillis() + 4500
        while (library.book(id) != null && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(80)
        assertNull(library.book(id))
        text("全部书库")
        awaitNodes(By.text(title), 0)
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

    // 只在测试应用内检查合成 PDF 的蓝色色块或定位环，断言使用实际绘制范围。
    private fun pairedBounds(left: Rect, right: Rect, marker: Boolean = false): Pair<Rect, Rect> {
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        try {
            fun find(page: Rect): Rect {
                val bounds = Rect()
                val line = IntArray(page.width())
                for (y in page.top until page.bottom step 2) {
                    bitmap.getPixels(line, 0, line.size, page.left, y, line.size, 1)
                    line.forEachIndexed { x, pixel ->
                        if (Color.blue(pixel) > 205 && Color.red(pixel) < 80 &&
                            (if (marker) Color.green(pixel) in 85..150 else Color.green(pixel) < 30)) {
                            bounds.union(x, y - page.top, x + 1, y - page.top + 1)
                        }
                    }
                }
                check(!bounds.isEmpty) { "No matching bounds on $page, marker=$marker" }
                return bounds
            }
            return find(left) to find(right)
        } finally { bitmap.recycle() }
    }

    private fun Bitmap.hasHighlight(box: Rect, y: Int): Boolean =
        (box.left + box.width() / 9 until box.left + box.width() / 4).count { x ->
            val c = getPixel(x, y)
            Color.red(c) > 240 && Color.green(c) in 210..247 && Color.blue(c) in 145..205
        } > 20

    private fun mark(key: String, pane: String, page: Int, y: Double, extra: String = "") {
        db.use { sql ->
            sql.exec("""INSERT INTO library_items(item_id,item_type,parent_item_id,created_at,updated_at)
                VALUES(?,'annotation',?,'t','t')""", listOf(key, id))
            val json = """[{"x":0.1,"y":$y,"w":0.5,"h":0.04}$extra]"""
            sql.exec("""INSERT INTO item_annotations(item_id,file_id,annotation_type,color,pane,page,rects_json,sort_y,quote_exact)
                VALUES(?,?,'highlight','yellow',?,?,?,?,?)""", listOf(key, id, pane, page, json, y, key))
        }
    }

    @Test fun syncedHighlights() {
        createBook(secondPageHeight = 3000)
        addTranslation("desktop-highlights")
        mark("Desktop source", "source", 1, 0.24, """,{"x":0.1,"y":0.36,"w":0.4,"h":0.04}""")
        mark("Desktop translation", "translated", 1, 0.64)
        mark("Hidden old version", "translated", 1, 0.24)
        mark("Deleted highlight", "source", 1, 0.64)
        mark("Long page anchor", "source", 2, 0.78)
        db.use { sql ->
            sql.exec("""INSERT INTO sync_missing_refs VALUES('item_annotations','Hidden old version','translation_version_id','old')""")
            sql.exec("UPDATE library_items SET deleted_at='t' WHERE item_id='Deleted highlight'")
        }
        open()
        tap("对照")
        val left = page(dual = true)
        val right = page("译文第 1 页", dual = true)
        val screen = instrumentation.uiAutomation.takeScreenshot()
        try {
            fun rows(box: Rect) = listOf(26, 32, 38, 66).filter { screen.hasHighlight(box, box.top + box.height() * it / 100) }
            assertEquals(listOf(26, 38), rows(left))
            assertEquals(listOf(66), rows(right))
        } finally { screen.recycle() }
        tap("译文")
        page("译文第 1 页", dual = false)
        icon("打开侧栏")
        tap("高亮")
        text("仅供查看 · 译文版本无法确认")
        assertTrue(!device.hasObject(By.text("Deleted highlight")))
        tap("Long page anchor")
        text("2 / 4")
        val longPage = page("原文第 2 页", dual = false)
        val after = instrumentation.uiAutomation.takeScreenshot()
        try {
            assertTrue("Did not center the target on the tall page",
                (longPage.centerY() - 40..longPage.centerY() + 40 step 4).any { after.hasHighlight(longPage, it) })
        } finally { after.recycle() }
        assertTrue(strokes(1).isEmpty())
        assertEquals(5L, db.use { it.query("SELECT count(*) FROM item_annotations WHERE file_id=?", listOf(id)).rows.single()[0] })
    }

    @Test fun translationHighlightGuards() {
        createBook()
        val job = "translation-refresh"
        addTranslation(job)
        val path = "jobs/$job/rendered/translation.pdf"
        val pdf = checkNotNull(library.translatedPdf(job)).copyTo(File(db.dataRoot, path))
        val quote = "Read only on old PDF"
        mark(quote, "translated", 1, 0.64)
        fun setOutput(key: String) {
            db.use { it.exec("UPDATE artifacts SET artifacts_json=? WHERE job_id=?",
                listOf(JSONObject().put(key, path).toString(), job)) }
        }
        fun checkOverlay(expected: Boolean) {
            val box = page("译文第 1 页", dual = false)
            val screen = instrumentation.uiAutomation.takeScreenshot()
            try {
                assertEquals(expected, screen.hasHighlight(box, box.top + box.height() * 66 / 100))
            } finally { screen.recycle() }
        }
        fun checkReadOnly(reason: String) {
            icon("打开侧栏")
            tap("高亮")
            text("仅供查看 · $reason")
            tap(quote)
            text("阅读侧栏")
            icon("收起侧栏")
            checkOverlay(false)
        }
        setOutput("previous_output_pdf")
        open()
        checkReadOnly("当前打开的是上一版译文")
        icon("返回")
        text(title)
        setOutput("output_pdf")
        tap(title)
        checkOverlay(true)

        // 模拟同步按相同路径替换文件，故意保持字节数和时间相同。
        val replacement = pdf.copyTo(File(pdf.parentFile, "replacement.pdf"))
        check(replacement.setLastModified(pdf.lastModified()))
        check(replacement.renameTo(pdf))
        val lastRun = db.syncDb.stateGet("last_run")
        val sync = SyncManager.get(context)
        try {
            db.syncDb.stateSet("last_run", """{"finished_at":"replacement"}""")
            sync.refreshStatus()
            checkReadOnly("译文文件已变化，请重新打开文档")
            icon("返回")
            tap(title)
            checkOverlay(true)
        } finally {
            if (lastRun == null) db.use { it.exec("DELETE FROM sync_state WHERE key='last_run'") }
            else db.syncDb.stateSet("last_run", lastRun)
            sync.refreshStatus()
        }
    }

    @Test fun persistentHighlights() {
        createBook("Highlight translation", paragraphs = true)
        val other = id
        try {
            createBook(paragraphs = true)
            addTranslation("mark-translation", other)
            fun marks() = db.use { BookHighlights(it).list(id, db.dataRoot, null) }
            fun awaitCount(count: Int) {
                val end = SystemClock.uptimeMillis() + 5000
                while (marks().size != count && SystemClock.uptimeMillis() < end) SystemClock.sleep(80)
                assertEquals(count, marks().size)
            }
            open()
            tap("对照")
            val left = page(dual = true)
            fun press() = device.click(left.left + left.width() / 6, left.top + left.height() * 123 / 400)
            press()
            text("再点高亮文字打开菜单")
            press()
            tap("高亮")
            awaitCount(1)
            val first = marks().single()
            assertTrue(first.removable && first.quote.contains("Model") && first.quote.contains("sample"))
            assertEquals(2, first.rects.size)
            icon("返回")
            tap(title)
            val reopened = page(dual = true)
            val right = page("译文第 1 页", dual = true)
            val screen = instrumentation.uiAutomation.takeScreenshot()
            try {
                for (row in listOf(123, 151)) {
                    assertTrue(screen.hasHighlight(reopened, reopened.top + reopened.height() * row / 400))
                    assertTrue(!screen.hasHighlight(right, right.top + right.height() * row / 400))
                }
                assertTrue(!screen.hasHighlight(reopened, reopened.top + reopened.height() * 138 / 400))
            } finally { screen.recycle() }
            tap("原文")
            val paper = page(dual = false)
            tap("框选提问")
            assertTrue(device.swipe(paper.left + paper.width() / 20, paper.top + paper.height() * 7 / 10,
                paper.centerX(), paper.top + paper.height() * 9 / 10, 24))
            tap("高亮原文")
            awaitCount(2)
            val second = marks().last()
            assertEquals(1, second.rects.size)
            assertTrue(second.quote.contains("85") && !second.quote.contains("Model"))
            assertTrue(second.rects.single().h < 0.1f)
            assertTrue(library.conversations().none { it.documentId == id })
            assertTrue(strokes().isEmpty())
            icon("打开侧栏")
            tap("高亮")
            text(second.quote)
            fun removeLast() {
                val buttons = awaitNodes(By.desc("移除平板高亮"), 2)
                buttons.maxBy { it.visibleBounds.top }.click()
                text("移除原文第 1 页的高亮？")
            }
            removeLast()
            tap("取消")
            assertEquals(2, marks().size)
            removeLast()
            tap("移除高亮")
            awaitCount(1)
            assertEquals(first, marks().single())
            assertTrue(device.wait(Until.gone(By.text(second.quote)), 3000))
        } finally { library.deleteBook(other) }
    }

    @Test fun linkedDistantParagraphs() {
        createBook("Long translation", secondPageHeight = 3000, paragraphs = true)
        val other = id
        try {
            createBook(secondPageHeight = 3000, paragraphs = true)
            addTranslation("long-paragraphs", other)
            open()
            tap("对照")
            jump(1, 2)
            val left = page("原文第 2 页", dual = true)
            val right = page("译文第 2 页", dual = true)
            val y = left.top + left.width() * 340 / 1000
            fun select(box: Rect, at: Int, reverse: Boolean): Int {
                device.click(box.left + box.width() / 6, at)
                val deadline = SystemClock.uptimeMillis() + 5000
                val prefs = context.getSharedPreferences("reader", 0)
                var rows: Pair<Int?, Int?>
                do {
                    SystemClock.sleep(300)
                    val screen = instrumentation.uiAutomation.takeScreenshot()
                    try {
                        // 页底限制了译文上移量，两段应同时可读，但不一定在同一条基线上。
                        fun middle(page: Rect): Int? {
                            val hits = (page.top until page.bottom step 6).filter { screen.hasHighlight(page, it) }
                            return hits.getOrNull(hits.size / 2)
                        }
                        rows = middle(left) to middle(right)
                        val settled = if (reverse) prefs.getFloat("$id.fraction", 0f) > 0.5f
                            else screen.hasHighlight(left, y)
                        if (settled && rows.first != null && rows.second != null) return rows.second!!
                    } finally { screen.recycle() }
                } while (SystemClock.uptimeMillis() < deadline)
                error("Missing distant highlights, rows=$rows reverse=$reverse tap=$at")
            }
            val translatedY = select(left, y, reverse = false)
            // 临时移入的译文也能二次点按，菜单打开时不能把原文滚离视窗。
            device.click(right.left + right.width() / 6, translatedY)
            text("复制双语")
            assertTrue(context.getSharedPreferences("reader", 0).getFloat("$id.fraction", 0f) < 0.5f)
            icon("关闭段落菜单")
            // 从第三页回拉到第二页页底，重新由译文发起联动。
            jump(2, 3)
            val third = page("译文第 3 页", dual = true)
            val start = third.top + 100
            // drag 会在起点长按进入框选。这里要让阅读列表接管单指滑动。
            assertTrue(device.swipe(third.centerX(), start, third.centerX(), start + 760, 150))
            SystemClock.sleep(800)
            val bottom = page("译文第 3 页", dual = true).top - 16
            check(bottom > start + 500) { "Page two bottom is not visible: $bottom" }
            select(right, bottom - right.width() * 360 / 1000, reverse = true)
        } finally { library.deleteBook(other) }
    }

    @Test fun linkedParagraphs() = checkParagraphs(1)
    @Test fun linkedSplitParagraphs() = checkParagraphs(2)

    @Test fun stopAndRetryStream() {
        val book = "Stream cancellation"
        createBook(book)
        withSelectionServer(autoReplies = false) { server ->
            val cid = AiChat(db).ensureMainConversation(id, "可停止的回答")
            fun delta(text: String) =
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"$text\"}\n\n"
            // MockWebServer 也会限制请求体的读取速度。首块须能一次读完整个含论文提示的请求。
            val first = delta("waiting") + ": " + " ".repeat(4096) + "\n\n"
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(first + delta("late") + "data: [DONE]\n\n")
                .throttleBody(first.length.toLong(), 6, TimeUnit.SECONDS))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(delta("partial") + "data: {\"type\":\"response.incomplete\"}\n\n"))
            server.enqueue(MockResponse().setBody("""{"output_text":"retry complete"}"""))
            open(book)
            openReaderAi()
            tap("可停止的回答")
            fun send(question: String) {
                val field = By.clazz("android.widget.EditText")
                checkNotNull(findFresh(field, 3000)).text = question
                checkNotNull(findFresh(By.clazz("android.widget.EditText").textContains(question), 3000)) {
                    "Question not visible before send, requests=${server.requestCount}"
                }
                icon("发送")
                assertEquals(listOf("user" to question), server.nextTurns("$book Page 1"))
            }
            whileStreaming {
                send("first")
                check(findFresh(By.textContains("waiting"), 5000) != null) {
                    "No first chunk. Requests=${server.requestCount}, stop=${device.hasObject(By.text("停止"))}, states=${library.messages(cid).map { it.status }}"
                }
                tap("停止")
            }
            desc("发送")
            send("next")
            tap("重试")
            assertEquals(listOf("user" to "next"), server.nextTurns("$book Page 1"))
            checkNotNull(findFresh(By.textContains("retry complete"), 5000))
            val messages = library.messages(cid)
            assertEquals(listOf("retry complete"), messages.filter { it.role == "assistant" && it.status == "complete" }.map { it.content })
            assertEquals(1, messages.count { it.status == "failed" })
            assertEquals("first", messages.first().content)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun readerPaperContext() {
        createBook("Translated abstract")
        val translation = id
        try {
            createBook("Paper about trial outcomes", secondPageHeight = 1350)
            // 与从文件管理器导入 05.pdf 相同，文件名不能用作论文题名。
            db.use { sql ->
                sql.exec("UPDATE item_files SET source_filename='05.pdf' WHERE item_id=?", listOf(id))
                sql.exec("UPDATE item_references SET title='05', abstract='Trial 73 reduced errors.' WHERE item_id=?", listOf(id))
                sql.exec("UPDATE item_references SET abstract='Other paper only' WHERE item_id=?", listOf(translation))
            }
            addTranslation("context-translation", translation)
            val cid = AiChat(db).ensureMainConversation(id, "论文上下文测试")
            withSelectionServer { server ->
                open("05")
                tap("对照")
                openReaderAi()
                tap("论文上下文测试")
                text("随问题发送可用的原译文首页摘录及摘要")
                val summary = "总结这篇论文的核心贡献"
                tap(summary)
                icon("发送")
                val first = server.nextBody().toString()
                assertTrue("missing source text", first.contains("Paper about trial outcomes Page 1"))
                assertTrue("missing translation", first.contains("Translated abstract Page 1"))
                assertTrue("missing abstract", first.contains("Trial 73 reduced errors."))
                assertTrue(!first.contains("05") && !first.contains("Other paper only"))
                text("Selection answer 1")
                jump(1, 2)
                text("随问题发送可用的原译文首页和第 2 页摘录及摘要")
                val question = "请解释本页的结果"
                checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = question
                icon("发送")
                val second = server.nextBody().getJSONArray("input")
                assertEquals(3, second.length())
                assertEquals(summary, second.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text"))
                val last = second.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("text")
                assertTrue(last.contains("Paper about trial outcomes Page 2") && last.contains("Translated abstract Page 2"))
                assertTrue(last.contains("【原文第 2 页】（当前页）") && last.contains("【译文第 2 页】（当前页）"))
                assertTrue(last.contains("Paper about trial outcomes Page 1") && !last.contains("Page 3"))
                text("Selection answer 2")
                assertEquals(listOf(summary, "Selection answer 1", question, "Selection answer 2"),
                    library.messages(cid).map { it.content })
            }
        } finally { library.deleteBook(translation) }
    }

    @Test fun paperContextScope() {
        createBook("Readable translation")
        val translation = id
        try {
            createBook("Scanned cover", blankPage = 1)
            addTranslation("context-scope", translation)
            val ai = AiChat(db)
            ai.ensureMainConversation(id, "按书上下文测试")
            ai.ensureMainConversation(null, "全局隔离测试")
            withSelectionServer { server ->
                instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                tap("AI 问答")
                fun send(name: String) {
                    tap(name)
                    checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "Explain"
                    icon("发送")
                }
                send("按书上下文测试")
                assertEquals(listOf("user" to "Explain"), server.nextTurns("Readable translation Page 1"))
                text("Selection answer 1")
                device.pressBack()
                send("全局隔离测试")
                val global = server.nextBody()
                assertTrue(!global.toString().contains("Readable translation") && !global.toString().contains("Scanned cover"))
                assertEquals("Explain", global.getJSONArray("input").getJSONObject(0)
                    .getJSONArray("content").getJSONObject(0).getString("text"))
                text("Selection answer 2")
            }
        } finally { library.deleteBook(translation) }
    }

    @Test fun failedPageHistory() {
        val book = "History test"
        createBook(book)
        withSelectionServer(autoReplies = false) { server ->
            val cid = AiChat(db).ensureMainConversation(id, "失败历史")
            server.enqueue(MockResponse().setBody("""{"output_text":"First answer"}"""))
            repeat(3) { server.enqueue(MockResponse().setResponseCode(503)) }
            server.enqueue(MockResponse().setBody("""{"output_text":"Last answer"}"""))
            open(book)
            openReaderAi()
            tap("失败历史")
            val field = "android.widget.EditText"
            fun send(value: String) {
                checkNotNull(findFresh(By.clazz(field))).text = value
                checkNotNull(findFresh(By.clazz(field).textContains(value)))
                icon("发送")
            }
            send("First question")
            assertEquals(listOf("user" to "First question"), server.nextTurns("$book Page 1"))
            text("First answer")
            val history = listOf("user" to "First question", "assistant" to "First answer")
            fun failPage(page: Int): String {
                tap("指定页提问")
                fun fields(): List<UiObject2> {
                    refreshNodes()
                    return device.findObjects(By.clazz(field)).sortedWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))
                }
                text("起始页")
                if (page != 1) fields().first().text = page.toString()
                checkNotNull(findFresh(By.clazz(field).textContains("$book Page $page"), 6500))
                fields().last().text = "Explain"
                checkNotNull(findFresh(By.clazz(field).textContains("Explain")))
                tap("确认发送")
                val turns = server.nextTurns()
                desc("发送")
                val saved = library.messages(cid)
                assertEquals("failed", saved.last().status)
                val question = saved[saved.lastIndex - 1].content
                assertTrue(question.startsWith("【指定页 · 原文第 $page 页】") && question.contains("$book Page $page"))
                assertEquals(history + ("user" to question), turns)
                checkNotNull(findFresh(By.textContains("重新选择页码")))
                assertTrue(!device.hasObject(By.text("重试")))
                return question
            }
            val first = failPage(1)
            // 旧版和桌面同步过来的失败轮仍可能是 complete 用户行加 failed 回答。
            db.use { it.exec("UPDATE ask_conversation_messages SET status='complete' WHERE conversation_id=? AND seq=3", listOf(cid)) }
            assertEquals(first, failPage(1))
            failPage(2)
            send("Follow up")
            assertEquals(history + ("user" to "Follow up"), server.nextTurns("$book Page 1"))
            text("Last answer")
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun fullTextCache() {
        openLibrary()
        createBook("Scanned local", scanned = true)
        val other = id
        try {
            createBook("Index sample", blankPage = 2, repeated = true)
            val file = checkNotNull(library.sourcePdf(checkNotNull(library.book(id))))
            val second = checkNotNull(library.sourcePdf(checkNotNull(library.book(other))))
            val progress = mutableListOf<Int>()
            fun read() = runBlocking {
                db.fullText.indexed(id, BookPane.SOURCE, file, { n, _ -> progress += n }) { index, _, job ->
                    index.coverage().missing to index.search("Index sample", 10, job).map { it.page }
                }
            }
            assertEquals(listOf(2) to listOf(1, 3, 4), read())
            assertEquals(listOf(1, 2, 3, 4), progress)
            progress.clear()
            assertEquals(listOf(2) to listOf(1, 3, 4), read())
            assertTrue(progress.isEmpty())
            val replacement = second.copyTo(File(file.parentFile, "replace-index.pdf"))
            check(replacement.renameTo(file))
            assertEquals((1..4).toList() to emptyList<Int>(), read())
            assertEquals(4, progress.size)
            assertTrue(db.fullText.clear())
            val cancelled = runCatching {
                runBlocking {
                    db.fullText.indexed(id, BookPane.SOURCE, file, { n, _ ->
                        if (n == 2) throw kotlinx.coroutines.CancellationException()
                    }) { _, _, _ -> error("Partial index was opened") }
                }
            }
            assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            read()
            assertEquals(8, progress.size)
        } finally {
            library.deleteBook(id)
            library.deleteBook(other)
        }
    }

    @Test fun libraryFullText() {
        val names = listOf("IndexKit A", "IndexKit B")
        val ids = names.map { createBook(it, secondPageHeight = 3500); id }
        try {
            openLibrary()
            checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "IndexKit"
            text("2")
            tap("多选")
            tap(names[0])
            text("已选 1 本")
            icon("全文搜索")
            text("当前范围 · 1 本")
            checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "Page 2"
            tap("搜索")
            text("找到 1 本书 · 1 个匹配页")
            text("IndexKit A Page 2")
            assertNull(findFresh(By.textContains("IndexKit B"), 200))
            tap("关闭")
            tap("取消")
            icon("全文搜索")
            text("当前范围 · 2 本")
            tap("建立索引")
            text("已检查 2 本书")
            checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "Page 2"
            tap("搜索")
            text("找到 2 本书 · 2 个匹配页")
            tap("原文第 2 页")
            text("2 / 4")
            page("原文第 2 页", dual = false)
            device.pressBack()
            text("找到 2 本书 · 2 个匹配页")
            tap("清除索引")
            tap("清除")
            text("已清除本机全文索引")
            assertTrue(ids.all { library.book(it) != null })
        } finally { ids.forEach(library::deleteBook) }
    }

    @Test fun fullTextQuestion() {
        createBook("Other version")
        val other = id
        try {
            createBook(outline = true)
            addTranslation("full-text-question", other)
            withSelectionServer { server ->
                open()
                openReaderAi()
                tap("全文提问")
                tap("使用原文")
                tap("选择章节")
                tap("Methods")
                text("Methods · 第 2–3 页")
                checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "Page"
                tap("查找摘录")
                text("发送预览 · 2 段")
                tap("移除")
                text("发送预览 · 1 段")
                assertEquals(0, server.requestCount)
                tap("确认发送")
                val question = server.nextTurns().single().second
                assertTrue(question.contains("【原文第 3 页】") && question.contains("Ink smoke Page 3"))
                assertTrue(listOf("Other version", "Page 1", "Page 2", "Page 4", "当前论文参考资料").none { it in question })
                text("Selection answer 1")
                val saved = library.messages(library.conversations().single { it.documentId == id }.conversationId)
                assertEquals("【全文提问 · 原文第 3 页】\nPage", saved.first().content)
                assertEquals(2, saved.size)
                icon("全文提问")
                tap("使用原文")
                checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "Page"
                tap("查找摘录")
                text("发送预览 · 4 段")
                tap("使用译文")
                text("查找摘录")
                tap("查找摘录")
                text("发送预览 · 4 段")
                val translated = checkNotNull(library.sourcePdf(checkNotNull(library.book(other))))
                check(translated.copyTo(File(translated.parentFile, "new-version.pdf")).renameTo(translated))
                tap("确认发送")
                text("文件已变化，请重新打开文档。")
                tap("取消")
                desc("发送")
                assertEquals(1, server.requestCount)
                assertEquals(saved, library.messages(library.conversations().single { it.documentId == id }.conversationId))
            }
        } finally {
            library.deleteBook(id)
            library.deleteBook(other)
        }
    }

    private fun awaitNoteChat() {
        checkNotNull(findFresh(By.desc("发送"), 10000)) { "Note conversation did not finish loading" }
    }

    // 五个 Markdown 小节和回答后的引用区在窄屏上可能超过一屏。
    private fun revealAnswerAction(label: String) {
        awaitNoteChat()
        if (findFresh(By.text(label), 1500) != null) return
        val field = checkNotNull(findFresh(By.clazz("android.widget.EditText"))).visibleBounds
        val x = field.centerX()
        device.swipe(x, field.top - 60, x, field.top / 3, 25)
        text(label)
    }

    private fun previewPages(pane: String = "原文", inChat: Boolean = false) {
        if (inChat) icon("全文提问") else tap("全文提问")
        tap("使用$pane")
        checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "Page"
        tap("查找摘录")
        text("发送预览 · 4 段")
    }

    @Test fun fullTextCitationSnapshot() {
        val name = "Citation sample"
        createBook(name, secondPageHeight = 3000)
        val result = "依据【原文第 2 页】与【原文第 1 页】【译文第 2 页】"
        try {
            withSelectionServer(replyTexts = listOf(result)) { server ->
                open(name)
                openReaderAi()
                previewPages()
                tap("移除")
                text("发送预览 · 3 段")
                tap("确认发送")
                val request = server.nextTurns().single().second
                text("核对引用")
                val conversation = library.conversations().single { it.documentId == id }
                val saved = library.messages(conversation.conversationId)
                val answer = saved.last()
                val snapshot = checkNotNull(db.citations.read(answer.messageId))
                assertTrue(snapshot.matches(conversation, saved.first(), answer))
                assertEquals(listOf(2, 3, 4), snapshot.passages.map { it.page })
                assertTrue(!request.contains("$name Page 1") && snapshot.passages.all { request.contains("> " + it.text) })
                assertEquals(1, snapshot.audit(answer.content).count { it.evidence.isNotEmpty() })
                text("《$name》")
                text("原文第 1 页 · 本轮未发送，无法核对")
                text("译文第 2 页 · 本轮未发送，无法核对")
                assertTrue(!device.hasObject(By.text("查看原文第 1 页")))
                tap("核对引用")
                text("回答与引用核对")
                text("$name Page 2")
                tap("跳至原文第 2 页")
                text("2 / 4")
                page("原文第 2 页")
                tap("返回原处")
                text("1 / 4")
                if (device.displayHeight > device.displayWidth) openReaderAi()
                tap("核对引用")
                text("跳至原文第 2 页")
                val file = checkNotNull(library.sourcePdf(checkNotNull(library.book(id))))
                check(file.copyTo(File(file.parentFile, "version.pdf")).renameTo(file))
                tap("跳至原文第 2 页")
                text("文件已变化或不可用，仅可核对已发送摘录。")
                assertTrue(!device.hasObject(By.text("跳至原文第 2 页")))
                tap("关闭")
                // 窄屏的问答面板会遮住页码，核对阅读器真实保存的页位。
                text("核对引用")
                assertEquals(0, context.getSharedPreferences("reader", 0).getInt("$id.page", -1))
                // 同步编辑同一条回答后，快照立即失效，不能从上一个问题推断证据。
                db.use { it.exec("UPDATE ask_conversation_messages SET text=? WHERE message_id=?",
                    listOf("edited 【原文第 2 页】", answer.messageId)) }
                tap("核对引用")
                text("本机没有与此回答匹配的摘录，无法核对或跳转。")
                assertEquals(1, server.requestCount)
                AiChat(db).deleteConversation(conversation.conversationId)
                assertNull(db.citations.read(answer.messageId))
            }
        } finally { library.deleteBook(id) }
    }

    @Test fun fullTextReadingNote() {
        createBook("Translated research", secondPageHeight = 3000)
        val other = id
        try {
            val name = "Reading note"
            createBook(name)
            addTranslation("full-text-note", other)
            // 聊天卡片与文档页签同时可见，用独立的对话标题定位。
            val chatTitle = "Review saved evidence"
            AiChat(db).ensureMainConversation(id, chatTitle)
            val note = "## 研究问题\n问题\n## 方法\n方法描述\n## 实验\n未提供\n## 结论\n结果【译文第 2 页】\n## 局限\n未提供"
            withSelectionServer(replyTexts = listOf(note)) { server ->
                open(name)
                openReaderAi()
                previewPages("译文")
                tap("移除")
                text("发送预览 · 3 段")
                assertEquals(0, server.requestCount)
                tap("生成精读笔记")
                val request = server.nextTurns().single().second
                assertTrue(request.contains("【精读笔记】") && request.contains("Translated research Page 2"))
                assertTrue(!request.contains("Page 1") && !request.contains(name))
                for (heading in listOf("研究问题", "方法", "实验", "结论", "局限")) {
                    assertTrue(request.contains("## $heading"))
                }
                awaitNoteChat()
                val saved = library.favorites(id).single()
                assertEquals(1, saved.pageIdx)
                assertEquals(BookPane.TRANSLATED, saved.pane)
                assertEquals("精读笔记 · 译文第 2、3、4 页", saved.quoteText)
                assertEquals(note, saved.note)
                val chat = library.conversations().single { it.documentId == id }
                val messages = library.messages(chat.conversationId)
                assertEquals(2, messages.size)
                assertTrue(!messages.first().content.contains("Translated research"))
                val answer = messages.last()
                assertEquals(note, answer.content)
                assertNotEquals(null, db.citations.read(answer.messageId))
                if (device.displayWidth > device.displayHeight) {
                    openLibrary()
                    tap("AI 问答")
                    tap(chatTitle)
                    revealAnswerAction("查看译文第 2 页")
                    tap("查看译文第 2 页")
                    text("2 / 4")
                    page("译文第 2 页", dual = false)
                }
                openLibrary()
                icon("全文搜索")
                tap("清除引用摘录")
                tap("清除")
                text("已清除本机引用摘录")
                assertNull(db.citations.read(answer.messageId))
                assertEquals(messages, library.messages(chat.conversationId))
                assertEquals(note, library.favorites(id).single().note)
                open(name)
                openReaderAi()
                text("新对话")
                tap(chatTitle)
                revealAnswerAction("本机没有与此回答匹配的摘录，无法核对或跳转。")
                assertTrue(!device.hasObject(By.text("查看译文第 2 页")))
                assertEquals(1, server.requestCount)
            }
        } finally {
            library.deleteBook(id)
            library.deleteBook(other)
        }
    }

    @Test fun fullTextFailureAndStop() {
        val name = "Stopped retrieval"
        createBook(name)
        try {
            withSelectionServer(autoReplies = false) { server ->
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(MockResponse().setBody("""{"output_text":"late"}""").setBodyDelay(6, TimeUnit.SECONDS))
                open(name)
                openReaderAi()
                previewPages()
                tap("生成精读笔记")
                server.nextTurns()
                checkNotNull(findFresh(By.textContains("重新检索并确认摘录")))
                assertTrue(!device.hasObject(By.text("重试")))
                previewPages(inChat = true)
                tap("生成精读笔记")
                assertEquals(1, server.nextTurns().size)
                tap("停止")
                desc("发送")
                val chat = library.conversations().single { it.documentId == id }
                val messages = library.messages(chat.conversationId)
                assertEquals(listOf("cancelled", "failed", "cancelled"), messages.map { it.status })
                assertTrue(messages.all { db.citations.read(it.messageId) == null })
                assertTrue(library.favorites(id).isEmpty())
                assertEquals(2, server.requestCount)
            }
        } finally { library.deleteBook(id) }
    }

    @Test fun termDefinition() {
        val name = "Term sample"
        createBook(name, selectionSample = true)
        val glossary = library.saveGlossary(null, "Research terms", "en", "zh", true, emptyList())
        try {
            withSelectionServer(replyTexts = listOf("释义草稿")) { server ->
                open(name)
                tap("框选提问")
                val box = page()
                assertTrue(device.swipe(box.centerX(), box.top + box.height() * 38 / 100,
                    box.left + box.width() / 50, box.top + box.height() / 5, 28))
                checkNotNull(findFresh(By.textContains("Selected result 1")))
                tap("存为术语")
                text("加入术语表")
                checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "result"
                text("result")
                assertEquals(0, server.requestCount)
                tap("生成释义")
                val request = server.nextTurns().single().second
                assertTrue(request.contains("术语\n> result\n") && request.contains("Selected result 1"))
                assertTrue(request.contains("Second line") && !request.contains("Outside") && !request.contains(name))
                text("释义草稿").text = "核对后的释义"
                text("核对后的释义")
                // 用户核对期间另一设备新增词条，保存必须从最新词表追加。
                library.saveGlossary(glossary, "Renamed", "en", "zh", true,
                    listOf(GlossaryEntry("latest", "最新", "保留")))
                tap("保存")
                text("询问 AI · 原文第 1 页")
                val saved = library.glossaries().single { it.glossaryId == glossary }
                assertEquals("Renamed", saved.name)
                assertEquals(listOf("latest", "result"), saved.entries.map { it.source })
                val entry = saved.entries.last()
                assertEquals("核对后的释义", entry.target)
                assertTrue(entry.note.contains("Selected result 1") && entry.note.contains("Second line"))
                assertTrue(library.conversations().none { it.documentId == id })
                assertEquals(1, server.requestCount)
            }
        } finally {
            library.deleteGlossary(glossary)
            library.deleteBook(id)
        }
    }

    @Test fun pageQuestion() {
        createBook("Page translation", blankPage = 3)
        val other = id
        try {
            createBook()
            addTranslation("page-question", other)
            withSelectionServer(autoReplies = false) { server ->
                val result = "Compare 【原文第 3 页】 with 【原文第 2 页】. Ignore 【原文第 4 页】 and 【译文第 3 页】."
                server.enqueue(MockResponse().setBody(JSONObject().put("output_text", result).toString()))
                open()
                jump(1, 2)
                openReaderAi()
                tap("指定页提问")
                fun fields(): List<UiObject2> {
                    refreshNodes()
                    return device.findObjects(By.clazz("android.widget.EditText")).sortedWith(
                        compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))
                }
                checkNotNull(findFresh(By.textContains("Page translation Page 2"), 6500))
                fields()[1].text = "3"
                text("第 3 页没有可提取的文字，请调整范围或改用框选提问。")
                tap("取消")
                text("新对话")
                assertEquals(0, server.requestCount)
                assertTrue(library.conversations().none { it.documentId == id })
                tap("指定页提问")
                tap("使用原文")
                checkNotNull(findFresh(By.textContains("Ink smoke Page 2")))
                fields()[1].text = "5"
                text("请填写有效的连续页码，结束页不能早于起始页。")
                fields()[1].text = "3"
                checkNotNull(findFresh(By.textContains("Ink smoke Page 3")))
                fields().last().text = "Compare results"
                checkNotNull(findFresh(By.textContains("Compare results")))
                assertEquals(0, server.requestCount)
                tap("确认发送")
                val parts = server.nextBody().getJSONArray("input").getJSONObject(0).getJSONArray("content")
                assertEquals(1, parts.length())
                val question = parts.getJSONObject(0).getString("text")
                assertTrue(question.startsWith("【指定页 · 原文第 2–3 页】"))
                assertTrue(question.contains("Ink smoke Page 2") && question.contains("Ink smoke Page 3"))
                assertTrue(question.contains("Compare results") && !question.contains("Page translation"))
                assertTrue(!question.contains("Page 1") && !question.contains("Page 4"))
                text("查看原文第 2 页")
                assertTrue(!device.hasObject(By.text("查看译文第 3 页")) && !device.hasObject(By.text("查看原文第 4 页")))
                tap("查看原文第 3 页")
                text("3 / 4")
                page("原文第 3 页", dual = false)
                desc("发送")
                tap("返回原处")
                text("2 / 4")
                page("译文第 2 页", dual = false)
                tap("查看原文第 3 页")
                page("原文第 3 页", dual = false)
                val conversation = library.conversations().single { it.documentId == id }
                assertEquals(listOf(question, result), library.messages(conversation.conversationId).map { it.content })
                device.pressBack()
                text("新对话")
                device.findObjects(By.text(title)).maxBy { it.visibleBounds.left }.click()
                tap("查看原文第 2 页")
                text("2 / 4")
                page("原文第 2 页", dual = false)
                tap("指定页提问")
                checkNotNull(findFresh(By.textContains("Ink smoke Page 2")))
                fields().last().text = "Check again"
                val file = checkNotNull(library.sourcePdf(checkNotNull(library.book(id))))
                val replacement = file.copyTo(File(file.parentFile, "new-source.pdf"))
                check(replacement.renameTo(file))
                tap("确认发送")
                text("文件已变化，请重新打开文档。")
                tap("取消")
                assertEquals(1, server.requestCount)
                assertEquals(2, library.messages(conversation.conversationId).size)
            }
        } finally { library.deleteBook(other) }
    }

    @Test fun manageNotes() {
        createBook("Second paper")
        val other = id
        try {
            library.addFavorite(other, 0, BookPane.SOURCE, "Different book", "Unrelated")
            createBook()
            addTranslation("notes-translation")
            val key = library.addFavorite(id, 2, BookPane.SOURCE, "Test excerpt", "Initial note")
            library.addFavorite(id, 1, BookPane.TRANSLATED, "Bookmark only", "")
            open()
            page("译文第 1 页")
            icon("打开侧栏")
            tap("书签")
            text("2 条")
            assertTrue(!device.hasObject(By.text("Different book")))
            tap("有笔记")
            text("1 条")
            icon("编辑笔记")
            tap("标为重要")
            checkNotNull(findFresh(By.clazz("android.widget.EditText").textContains("Initial note"))).text = "Check model"
            tap("保存笔记")
            text("Check model")
            tap("重要")
            text("1 条")
            tap("Test excerpt")
            text("3 / 4")
            page("原文第 3 页", dual = false)
            icon("返回")
            tap("收藏")
            text("3 条")
            checkNotNull(findFresh(By.clazz("android.widget.EditText"))).text = "MODEL"
            text("1 条")
            icon("编辑笔记")
            text("已标为重要")
            val field = checkNotNull(findFresh(By.clazz("android.widget.EditText").textContains("Check model")))
            field.text = "My draft"
            db.use { it.exec("UPDATE item_notes SET body='Remote edit' WHERE item_id=?", listOf(key)) }
            tap("保存笔记")
            text("收藏已更新或删除，请重新打开。可先复制上方草稿。")
            checkNotNull(findFresh(By.clazz("android.widget.EditText").textContains("My draft")))
            tap("取消")
            text("没有符合条件的收藏")
            icon("清除搜索")
            tap("重要")
            text("Remote edit")
            icon("删除收藏")
            text("删除这条收藏？")
            tap("取消")
            assertEquals(2, library.favorites(id).size)
            icon("删除收藏")
            tap("确认删除")
            text("没有符合条件的收藏")
            assertEquals("Bookmark only", library.favorites(id).single().quoteText)
            assertEquals("Unrelated", library.favorites(other).single().note)
            assertTrue(library.conversations().none { it.documentId == id })
        } finally { library.deleteBook(other) }
    }

    @Test fun paragraphActions() {
        createBook("Action translation", paragraphs = true)
        val other = id
        try {
            createBook(paragraphs = true)
            addTranslation("actions", other)
            withSelectionServer { server ->
                open()
                tap("对照")
                jump(1, 2)
                val left = page("原文第 2 页", dual = true)
                val right = page("译文第 2 页", dual = true)
                fun press(box: Rect, row: Int) {
                    device.click(box.left + box.width() / 6, box.top + (row - 7) * box.height() / 400)
                }
                fun menu(reverse: Boolean = false) {
                    press(left, 158)
                    text("再点高亮文字打开菜单")
                    assertTrue(!device.hasObject(By.desc("关闭段落菜单")))
                    if (reverse) press(right, 210) else press(left, 130)
                    desc("关闭段落菜单")
                    text("复制双语")
                }
                // 段间空白只触发坐标定位，换段只切换高亮。
                press(left, 130)
                SystemClock.sleep(1100)
                press(right, 170)
                SystemClock.sleep(650)
                assertTrue(!device.hasObject(By.desc("关闭段落菜单")))
                press(left, 315)
                SystemClock.sleep(600)
                menu(true)
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.desc("关闭段落菜单")), 2000))
                menu()
                tap("复制双语")
                // 剪贴板先更新，菜单淡出后才会把下一次点按交给正文。
                assertTrue(device.wait(Until.gone(By.desc("关闭段落菜单")), 2000))
                instrumentation.runOnMainSync {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    val copy = clipboard?.primaryClip?.getItemAt(0)?.text.toString()
                    assertTrue(copy.contains("Model") && copy.contains("control") && copy.contains("模型") && copy.contains("对照组"))
                    assertTrue(!copy.contains("85"))
                }
                menu(true)
                tap("收藏")
                text("收藏第 2 页的选段")
                tap("收藏")
                SystemClock.sleep(450)
                val saved = library.favorites(id).single()
                assertEquals(1, saved.pageIdx)
                assertEquals(BookPane.TRANSLATED, saved.pane)
                assertTrue(saved.quoteText.contains("模型") && saved.quoteText.contains("对照组") && !saved.quoteText.contains("85"))
                menu()
                tap("笔记")
                text("第 2 页笔记")
                device.findObjects(By.clazz("android.widget.EditText")).maxBy { it.visibleBounds.top }.text = "Follow up"
                tap("保存笔记")
                SystemClock.sleep(450)
                val note = library.favorites(id).single { it.note == "Follow up" }
                assertEquals(BookPane.SOURCE, note.pane)
                assertTrue(note.quoteText.contains("Model") && note.quoteText.contains("control"))
                menu(true)
                tap("询问 AI")
                text("询问 AI · 译文第 2 页")
                tap("存为术语")
                text("加入术语表")
                checkNotNull(findFresh(By.textContains("对照组")))
                tap("取消")
                text("询问 AI · 译文第 2 页")
                tap("解释选段")
                assertEquals(0, server.requestCount)
                tap("发送文字")
                val content = server.nextBody().getJSONArray("input").getJSONObject(0).getJSONArray("content")
                assertEquals(1, content.length())
                val question = content.getJSONObject(0).getString("text")
                assertTrue(question.contains("译文第 2 页") && question.contains("对照组") && !question.contains("85"))
                text("Selection answer 1")
                assertTrue(strokes(1).isEmpty() && strokes(1, "actions").isEmpty())
            }
        } finally { library.deleteBook(other) }
    }

    private fun checkParagraphs(number: Int) {
        createBook("Other language", paragraphs = true)
        val other = id
        try {
            createBook(paragraphs = true)
            addTranslation("paragraph-pair", other)
            open()
            tap("对照")
            text("点按段落对照")
            if (number == 2) jump(1, 2)
            val left = page("原文第 $number 页", dual = true)
            val right = page("译文第 $number 页", dual = true)
            // 170 落在两段之间，不能被整块涂黄。
            val rightRows = if (number == 2) listOf(130, 170, 210, 330) else listOf(130, 230, 330)
            fun y(box: Rect, baseline: Int) = box.top + (baseline - 7) * box.height() / 400
            fun select(box: Rect, baseline: Int, expectedLeft: List<Int>, expectedRight: List<Int>) {
                device.click(box.left + box.width() / 6, y(box, baseline))
                val until = SystemClock.uptimeMillis() + 5000
                var hit: List<Int>
                do {
                    SystemClock.sleep(300)
                    val screen = instrumentation.uiAutomation.takeScreenshot()
                    try {
                        fun yellow(box: Rect, row: Int) = screen.hasHighlight(box, y(box, row))
                        hit = listOf(130, 158, 315).filter { yellow(left, it) } +
                            rightRows.filter { yellow(right, it) }.map { -it }
                    } finally { screen.recycle() }
                    if (hit == expectedLeft + expectedRight.map { -it }) return
                } while (SystemClock.uptimeMillis() < until)
                error("Wrong highlighted baselines $hit for $baseline")
            }
            val expected = if (number == 2) listOf(130, 210) else listOf(230)
            select(left, 158, listOf(130, 158), expected)
            select(right, 330, listOf(315), listOf(330))
            if (number == 2) {
                select(right, 130, listOf(130, 158), expected)
                select(left, 315, listOf(315), listOf(330))
                select(right, 210, listOf(130, 158), expected)
            }
            assertTrue(strokes(number - 1).isEmpty() && strokes(number - 1, "paragraph-pair").isEmpty())
        } finally { library.deleteBook(other) }
    }

    @Test fun linkedReading() {
        createBook(selectionSample = true)
        addTranslation("paired-reading")
        open()
        tap("对照")
        text("点按段落对照")
        val left = page(dual = true)
        val right = page("译文第 1 页", dual = true)
        fun doubleTap(box: Rect) {
            repeat(2) { device.click(box.centerX(), box.centerY()); SystemClock.sleep(85) }
            SystemClock.sleep(400)
        }
        fun verify(width: Float): Rect {
            val (a, b) = pairedBounds(left, right)
            assertEquals(a.centerX().toFloat(), b.centerX().toFloat(), 2f)
            assertEquals(a.centerY().toFloat(), b.centerY().toFloat(), 3f)
            for (area in listOf(a, b)) assertEquals(width, area.width().toFloat(), 6f)
            return a
        }
        doubleTap(left)
        val zoomed = verify(left.width() * 0.2f)
        assertTrue(device.swipe(right.centerX(), right.centerY(), right.centerX() + 160, right.centerY() + 75, 32))
        SystemClock.sleep(450)
        val moved = verify(left.width() * 0.2f)
        assertTrue(moved.centerX() > zoomed.centerX() + 80 && moved.centerY() > zoomed.centerY() + 30)
        device.click(right.centerX() - 100, right.centerY() - 60)
        SystemClock.sleep(650)
        val (a, b) = pairedBounds(left, right, marker = true)
        for (mark in listOf(a, b)) {
            assertEquals(left.width() / 2f - 100, mark.centerX().toFloat(), 3f)
            assertEquals(left.height() / 2f - 60, mark.centerY().toFloat(), 3f)
        }
        doubleTap(right)
        verify(left.width() * 0.1f)
        write()
        val inkLeft = page(dual = true)
        val inkRight = page("译文第 1 页", dual = true)
        pinch(inkLeft)
        val (source, translation) = pairedBounds(inkLeft, inkRight)
        assertTrue(source.width() > inkLeft.width() * 0.16f)
        assertEquals(source.width().toFloat(), translation.width().toFloat(), 3f)
        assertTrue(strokes().isEmpty() && strokes(job = "paired-reading").isEmpty())
    }

    @Test fun linkedUnequalHeights() {
        createBook("Short counterpart", count = 2)
        val short = id
        try {
            createBook(secondPageHeight = 2600)
            addTranslation("short-translation", short)
            open()
            tap("对照")
            jump(1, 2)
            val left = page("原文第 2 页", dual = true)
            val right = page("译文第 2 页", dual = true)
            assertTrue(left.height() > 2 * right.height())
            // 短页靠下的点在长页上原本不可见，自动带回后两栏都要看到定位环。
            device.click(right.centerX(), right.top + right.height() * 85 / 100)
            SystemClock.sleep(1150)
            val moved = page("译文第 2 页", dual = true)
            val tall = page("原文第 2 页", dual = true)
            val (a, b) = pairedBounds(tall, moved, marker = true)
            assertEquals(tall.width() / 2f, a.centerX().toFloat(), 3f)
            assertEquals(moved.width() / 2f, b.centerX().toFloat(), 3f)
            val fraction = context.getSharedPreferences("reader", 0).getFloat("$id.fraction", 0f)
            assertTrue("expected lower part of tall sheet, got $fraction", fraction in 0.55f..0.8f)
            openReaderAi()
            text("新对话")
            page("原文第 2 页", dual = true)
            page("译文第 2 页", dual = true)
            assertEquals(fraction, context.getSharedPreferences("reader", 0).getFloat("$id.fraction", 0f), 0.003f)
            device.pressBack()
            assertTrue(device.wait(Until.gone(By.text("新对话")), 3000))
            page("译文第 2 页", dual = true)
            page("原文第 2 页", dual = true)
            assertEquals(fraction, context.getSharedPreferences("reader", 0).getFloat("$id.fraction", 0f), 0.003f)
            jump(2, 3)
            page("原文第 3 页", dual = true)
            text("本页无对照")
            text("译文共 2 页，本页无对应内容")
            assertTrue(!device.hasObject(By.desc("译文第 3 页")))
        } finally { library.deleteBook(short) }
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
