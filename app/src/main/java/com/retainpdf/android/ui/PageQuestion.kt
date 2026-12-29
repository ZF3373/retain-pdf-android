package com.retainpdf.android.ui

import com.retainpdf.android.data.BookPane
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.StringWriter

internal const val MAX_QUESTION_PAGES = 5
internal const val MAX_EXCERPT_CHARS = 12000
private val questionHeader = Regex("""^【指定页 · (原文|译文)第 (\d{1,9})(?:–(\d{1,9}))? 页】\n""")
private val citation = Regex("""【(原文|译文)第\s*(\d{1,9})\s*页】""")

/** 界面和消息用 1 起的 PDF 页码，只有回跳阅读器时才转为 0 起。 */
internal data class QuestionPages private constructor(val pane: BookPane, val pages: IntRange) {
    val label: String get() {
        val range = if (pages.first == pages.last) pages.first.toString() else "${pages.first}–${pages.last}"
        return "${pane.label}第 $range 页"
    }

    fun pageLabel(page: Int) = "${pane.label}第 $page 页"

    fun citedIn(answer: String): List<Int> = citation.findAll(answer).mapNotNull { match ->
        match.groupValues[2].toIntOrNull()?.takeIf { match.groupValues[1] == pane.label && it in pages }
    }.distinct().toList()

    companion object {
        fun parse(pane: BookPane, start: String, end: String, count: Int): QuestionPages? {
            val first = start.toIntOrNull() ?: return null
            val last = end.toIntOrNull() ?: return null
            if (first !in 1..count || last !in first..count || last - first >= MAX_QUESTION_PAGES) return null
            return QuestionPages(pane, first..last)
        }

        fun fromQuestion(question: String): QuestionPages? {
            val (label, first, last) = questionHeader.find(question)?.destructured ?: return null
            val pane = BookPane.entries.first { it.label == label }
            return parse(pane, first, last.ifEmpty { first }, Int.MAX_VALUE)
        }
    }
}

internal class PageTextException(message: String) : Exception(message)

internal class PageExcerpt(val range: QuestionPages, text: Map<Int, String>) {
    val preview = buildString {
        var remaining = MAX_EXCERPT_CHARS
        for (page in range.pages) {
            val value = text[page].orEmpty().replace("\u0000", "").trim()
            if (value.isEmpty()) throw PageTextException("第 $page 页没有可提取的文字，请调整范围或改用框选提问。")
            remaining -= value.length
            if (remaining < 0) throw PageTextException("摘录超过 $MAX_EXCERPT_CHARS 字符，请缩小范围。")
            if (isNotEmpty()) append("\n\n")
            append("【${range.pageLabel(page)}】\n")
            append(value.prependIndent("> "))
        }
    }

    fun question(prompt: String): String {
        require(prompt.isNotBlank())
        return "【指定页 · ${range.label}】\n$preview\n\n${prompt.trim()}\n" +
            "请按上方 PDF 页码标注依据，格式为【${range.pageLabel(range.pages.first)}】，引用多页时请分别标注。"
    }
}

internal suspend fun QuestionPages.extract(pdf: PdfDocumentHolder): PageExcerpt = withContext(Dispatchers.IO) {
    if (!pdf.matchesDiskFile()) throw PageTextException("文件已变化，请重新打开文档。")
    val job = coroutineContext
    val text = mutableMapOf<Int, String>()
    val buffer = StringWriter()
    val selected = pages
    PDDocument.load(pdf.file).use { document ->
        val stripper = object : PDFTextStripper() {
            private var glyphs = 0

            override fun processPage(page: PDPage) {
                job.ensureActive()
                if (currentPageNo !in selected) return
                buffer.buffer.setLength(0)
                super.processPage(page)
                text[currentPageNo] = buffer.toString()
            }

            override fun processTextPosition(text: TextPosition) {
                job.ensureActive()
                // PDFBox 去重和排序前先限制异常密集的文字层，避免积攒过多字形。
                if (++glyphs > MAX_EXCERPT_CHARS * 3) throw PageTextException("文字层过于密集，请缩小范围或改用框选提问。")
                super.processTextPosition(text)
            }
        }
        stripper.startPage = selected.first
        stripper.endPage = selected.last
        stripper.sortByPosition = true
        stripper.writeText(document, buffer)
    }
    if (!pdf.matchesDiskFile()) throw PageTextException("文件已变化，请重新打开文档。")
    PageExcerpt(this@extract, text)
}
