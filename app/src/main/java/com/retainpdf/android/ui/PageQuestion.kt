package com.retainpdf.android.ui

import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.PaperPage
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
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
    val text = extractPages(pdf.file, pages.toSet())
    if (!pdf.matchesDiskFile()) throw PageTextException("文件已变化，请重新打开文档。")
    PageExcerpt(this@extract, text)
}

/** 发送时的页码和文件快照。翻页、换栏、切书均不会改变已发起的请求。 */
internal data class ReaderPaper(
    val documentId: String, val page: Int, val mode: ReaderMode,
    val source: PdfDocumentHolder?, val translated: PdfDocumentHolder?,
)

/** 调用方在 IO 线程上执行。阅读器复用打开时的文件，独立按书对话只读首页。 */
internal suspend fun AppViewModel.paperPages(documentId: String, reader: ReaderPaper?): List<PaperPage> {
    check(reader == null || reader.documentId == documentId) { "论文已切换，请重新打开对话" }
    val result = mutableListOf<PaperPage>()
    for (pane in BookPane.entries) {
        currentCoroutineContext().ensureActive()
        val pdf = if (pane == BookPane.SOURCE) reader?.source else reader?.translated
        try {
            // 打开的文件被同步替换后，不得悄悄改用磁盘上的新版或另一个翻译任务。
            val file = when {
                reader != null -> pdf?.takeIf { it.matchesDiskFile() }?.file
                pane == BookPane.SOURCE -> library.book(documentId)?.let(library::sourcePdf)
                else -> translatedPdf(documentId)?.file
            } ?: continue
            val current = reader?.page?.takeIf { it in 1..(pdf?.pageCount ?: 0) }
            val selected = setOfNotNull(1, current)
            val text = extractPages(file, selected)
            if (pdf != null && !pdf.matchesDiskFile()) continue
            for ((page, value) in text) {
                val visible = page == current && (reader?.mode == ReaderMode.SIDE_BY_SIDE || reader?.mode == ReaderMode.single(pane))
                result += PaperPage(pane, page, value.replace("\u0000", "").trim(), visible)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 一栏损坏或无文字层时，另一栏和书库摘要仍可用。
        }
    }
    return result
}

/** 首页与当前页可相隔很远。每个文件只打开一次，不提取中间页。 */
private suspend fun extractPages(file: File, selected: Set<Int>): Map<Int, String> {
    val job = currentCoroutineContext()
    val text = mutableMapOf<Int, String>()
    val buffer = StringWriter()
    PDDocument.load(file).use { document ->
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
        stripper.startPage = selected.min()
        stripper.endPage = selected.max()
        stripper.sortByPosition = true
        stripper.writeText(document, buffer)
    }
    return text
}
