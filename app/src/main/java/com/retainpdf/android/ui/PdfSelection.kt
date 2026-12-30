package com.retainpdf.android.ui

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.IMAGE_QUESTION_PREFIX
import com.retainpdf.android.data.TEXT_QUESTION_PREFIX
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripperByArea
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 相对于旋转后可见页面的坐标。双栏时每栏的原点和宽高独立。 */
internal data class PdfSelection(
    val pane: BookPane, val page: Int, val rect: Rect, val paragraphText: String? = null,
) {
    val label get() = "${pane.label}第 ${page + 1} 页"

    fun question(prompt: String, excerpt: String?): String {
        require(prompt.isNotBlank())
        if (excerpt == null) return "$IMAGE_QUESTION_PREFIX$label】\n${prompt.trim()}"
        require(excerpt.isNotBlank())
        val quote = excerpt.trim().prependIndent("> ")
        return "$TEXT_QUESTION_PREFIX$label】\n$quote\n\n${prompt.trim()}"
    }
}

internal fun selectionBounds(from: Offset, to: Offset, size: IntSize): Rect {
    fun x(value: Float) = (value / size.width).coerceIn(0f, 1f)
    fun y(value: Float) = (value / size.height).coerceIn(0f, 1f)
    return Rect(x(minOf(from.x, to.x)), y(minOf(from.y, to.y)), x(maxOf(from.x, to.x)), y(maxOf(from.y, to.y)))
}

internal fun Rect.pageBounds(width: Float, height: Float): Rect =
    Rect(left * width, top * height, right * width, bottom * height)

// 只为选区分配位图。小公式最多按 288 dpi 渲染，大图限制长边和总像素。
internal fun regionSize(width: Float, height: Float): IntSize {
    require(width > 0 && height > 0)
    val scale = minOf(4.0, 1600.0 / maxOf(width, height), sqrt(1_200_000.0 / (width.toDouble() * height)))
    return IntSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
}

internal data class SelectionText(val text: String, val lines: List<Rect>)

internal suspend fun PdfSelection.extractText(file: File): SelectionText = withContext(Dispatchers.IO) {
    PDDocument.load(file).use { document ->
        ensureActive()
        val selected = document.getPage(page)
        val crop = selected.cropBox
        // PDFBox 的区域提取按旋转后的左上角定位，cropBox 尺寸则是旋转前的。
        val rotated = selected.rotation % 180 != 0
        val width = if (rotated) crop.height else crop.width
        val height = if (rotated) crop.width else crop.height
        val area = rect.pageBounds(width, height)
        val bounds = RectF(area.left, area.top, area.right, area.bottom)
        val glyphs = mutableListOf<PdfLine>()
        val job = coroutineContext
        // 与 PDFTextStripperByArea 用相同的基线命中条件，一次提取同时取得摘录和逐行位置。
        val stripper = object : PDFTextStripperByArea() {
            override fun processTextPosition(text: TextPosition) {
                job.ensureActive()
                super.processTextPosition(text)
                if (pane == BookPane.SOURCE && glyphs.size < 30000 && bounds.contains(text.x, text.y)) {
                    text.glyphLine(width, height)?.let(glyphs::add)
                }
            }
        }
        stripper.sortByPosition = true
        stripper.addRegion("selection", bounds)
        stripper.extractRegions(selected)
        val text = stripper.getTextForRegion("selection").replace("\u0000", "").trim()
        val lines = if (glyphs.size >= 30000 || text.isEmpty()) emptyList()
            else groupParagraphs(glyphs, width, height).flatMap { p -> p.lines.map { it.box } }
        SelectionText(text, lines)
    }
}
