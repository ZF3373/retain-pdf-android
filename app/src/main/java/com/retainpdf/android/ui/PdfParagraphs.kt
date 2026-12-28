package com.retainpdf.android.ui

import androidx.compose.ui.geometry.Rect
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.StringWriter

internal fun TextPosition.glyphLine(pageWidth: Float, pageHeight: Float): PdfLine? {
    if (unicode.isNullOrBlank()) return null
    val left = x.coerceAtLeast(0f)
    val right = (x + width).coerceAtMost(pageWidth)
    val bottom = y.coerceAtMost(pageHeight)
    val glyphHeight = maxOf(height, minOf(height * 1.5f, fontSizeInPt * 0.8f))
    val top = (y - glyphHeight).coerceAtLeast(0f)
    return if (right > left && bottom > top) PdfLine(unicode, Rect(left, top, right, bottom)) else null
}

/** 只在点到对照页时读取这一页，不扫描全书，也不发送或持久化提取的文字。 */
internal suspend fun paragraphMap(source: File, translated: File, page: Int): ParagraphMap =
    withContext(Dispatchers.IO) {
        val job = coroutineContext
        fun read(file: File): List<PdfParagraph> = PDDocument.load(file).use { document ->
            job.ensureActive()
            val selected = document.getPage(page)
            val crop = selected.cropBox
            val rotated = selected.rotation % 180 != 0
            val width = if (rotated) crop.height else crop.width
            val height = if (rotated) crop.width else crop.height
            val glyphs = mutableListOf<PdfLine>()
            val stripper = object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    job.ensureActive()
                    if (glyphs.size < 30000) text.glyphLine(width, height)?.let(glyphs::add)
                }
            }
            stripper.startPage = page + 1
            stripper.endPage = page + 1
            stripper.writeText(document, StringWriter())
            job.ensureActive()
            if (glyphs.size >= 30000) emptyList() else groupParagraphs(glyphs, width, height)
        }
        val left = read(source)
        val right = if (source == translated || left.isEmpty()) left else read(translated)
        ensureActive()
        ParagraphMap(left, right)
    }
