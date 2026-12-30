package com.retainpdf.android.ui

import com.retainpdf.android.core.Json
import com.retainpdf.android.data.AiAnswerSaved
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.CitationEvidence
import com.retainpdf.android.data.MAX_PAPER_CHARS
import com.retainpdf.android.data.CitationSnapshot
import com.retainpdf.android.data.pdfVersion
import java.util.Locale

private val words = Regex("""[\u3400-\u9fff]+|[\p{L}\p{N}&&[^\u3400-\u9fff]]+""")
private val common = setOf(
    "what", "which", "how", "does", "did", "are", "was", "the", "that", "and", "for", "this", "with",
    "from", "can", "you", "explain", "please", "paper", "is", "of", "in", "to", "on", "do",
    "如何", "什么", "哪些", "为何", "怎么", "这篇", "论文", "请问", "中的", "的是", "介绍", "一下",
)
private const val MAX_PASSAGES = 6
private const val PASSAGE_LENGTH = 1200

internal fun questionTerms(prompt: String): List<String> = words.findAll(prompt.lowercase(Locale.ROOT))
    .flatMap { match ->
        val word = match.value
        if (word.first() in '\u3400'..'\u9fff') word.windowed(2).asSequence()
        else sequenceOf(word)
    }.filter { it.length >= 2 && it !in common }.distinct().take(32).toList()

private val paragraphBoundary = Regex("""\n\s*\n""")

/** 只保留得分最高的几段。同分时保留页序和段落顺序，重复页眉只出现一次。 */
internal fun rankPassages(pages: Sequence<IndexedPassage>, terms: List<String>): List<IndexedPassage> {
    val top = mutableListOf<Pair<Int, IndexedPassage>>()
    for ((page, raw) in pages) {
        for (paragraph in paragraphBoundary.splitToSequence(raw)) {
            val text = paragraph.trim().joinPdfLines()
            if (text.isEmpty()) continue
            var start = 0
            while (start < text.length) {
                var end = minOf(text.length, start + PASSAGE_LENGTH)
                if (end < text.length && text[end - 1].isHighSurrogate()) end--
                val part = text.substring(start, end)
                // 跨行连字符可以忽略，但预览和发送的摘录保留原来的连字符。
                val joined = if ('-' in part) part.replace("-", "") else null
                val score = terms.sumOf { term ->
                    if (part.contains(term, ignoreCase = true) || joined?.contains(term, ignoreCase = true) == true)
                        term.length.coerceAtMost(10) else 0
                }
                if (score > 0 && top.none { it.second.text == part }) {
                    val position = top.indexOfFirst { it.first < score }.let { if (it < 0) top.size else it }
                    if (position < MAX_PASSAGES) {
                        top.add(position, score to IndexedPassage(page, part))
                        if (top.size > MAX_PASSAGES) top.removeAt(top.lastIndex)
                    }
                }
                if (end == text.length) break
                start = end - 64
                if (text[start].isLowSurrogate()) start++
            }
        }
    }
    return top.map { it.second }
}

/** 一章包含所有子节，到下一同级或上级标题之前为止。PDF 只有页级目录时显示实际选取的页码。 */
internal fun PdfOutline.chapterPages(index: Int, pageCount: Int): IntRange? {
    val chapter = chapters.getOrNull(index) ?: return null
    val start = chapter.page?.takeIf { it in 0 until pageCount } ?: return null
    for (i in index + 1 until chapters.size) {
        val next = chapters[i]
        if (next.depth > chapter.depth) continue
        val page = next.page?.takeIf { it in 0 until pageCount } ?: continue
        return start + 1..maxOf(start + 1, page)
    }
    return start + 1..pageCount
}

internal const val FULL_TEXT_PREFIX = "【全文提问 · "

internal data class FullTextPreview(
    val documentId: String, val pane: BookPane, val pages: IntRange, val version: String,
    val prompt: String, val passages: List<IndexedPassage>, val coverage: IndexCoverage,
) {
    fun question(): String {
        val numbers = passages.map { it.page }.distinct().sorted().joinToString("、")
        return "$FULL_TEXT_PREFIX${pane.label}第 $numbers 页】\n${prompt.trim()}"
    }

    fun context(): String {
        require(prompt.isNotBlank() && passages.size in 1..MAX_PASSAGES)
        require(passages.all { it.page in pages && it.text.isNotBlank() })
        return buildString {
            appendLine("【本轮全文检索摘录】")
            for ((page, text) in passages) {
                appendLine("【${pane.label}第 $page 页】")
                appendLine(text.prependIndent("> "))
            }
            append("请仅依据这些摘录回答，逐条标注实际引用的 PDF 页码，如【${pane.label}第 ${passages.first().page} 页】。证据不足时请说明。")
        }.also { require(it.length <= MAX_PAPER_CHARS) }
    }

    fun snapshot(conversationId: String, saved: AiAnswerSaved) = CitationSnapshot(
        documentId, pane, version, passages.map { CitationEvidence(it.page, it.text) },
        conversationId, saved.questionMessageId, saved.answerMessageId,
        Json.sha256Hex(question()), Json.sha256Hex(saved.text),
    )

    suspend fun isCurrent(vm: AppViewModel, pdf: PdfDocumentHolder): Boolean {
        val book = vm.library.book(documentId) ?: return false
        val current = if (pane == BookPane.SOURCE) vm.library.sourcePdf(book) else vm.translatedPdf(documentId)?.file
        return current == pdf.file && pdf.matchesDiskFile() && current.pdfVersion() == version
    }
}

/** 请求正文和成功后的快照共用同一个不可变预览。 */
internal class ReviewedQuestion(val preview: FullTextPreview, val pdf: PdfDocumentHolder, val saveNote: Boolean)

internal const val READING_NOTE_PROMPT = "【精读笔记】请只依据本轮摘录，依次用以下五个 Markdown 二级标题整理笔记，" +
    "每个标题独占一行，正文另起一行并标注引用页码。证据不足的部分写明未提供，不要编造。\n" +
    "## 研究问题\n## 方法\n## 实验\n## 结论\n## 局限"

private val noteHeading = Regex("""(?m)^[ \t#*]*(研究问题|方法|实验|结论|局限)[* \t]*(?:[：:][ \t]*|\r?$)""")

/** 不把模型拒答、半篇笔记或仅有标题的文本自动写进书库。 */
internal fun isReadingNote(text: String): Boolean {
    val headings = noteHeading.findAll(text).toList()
    if (headings.map { it.groupValues[1] } != listOf("研究问题", "方法", "实验", "结论", "局限")) return false
    return headings.indices.all { i ->
        val end = headings.getOrNull(i + 1)?.range?.first ?: text.length
        text.substring(headings[i].range.last + 1, end).isNotBlank()
    }
}
