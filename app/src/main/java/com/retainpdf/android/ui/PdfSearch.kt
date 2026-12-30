package com.retainpdf.android.ui

import androidx.compose.ui.geometry.Rect
import com.retainpdf.android.data.BookPane
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.ensureActive
import java.io.StringWriter
import java.text.Normalizer
import kotlin.math.abs

internal data class PdfSearchHit(
    val pane: BookPane, val page: Int, val snippet: String, val boxes: List<Rect>,
)

internal data class PdfSearchResult(val hits: List<PdfSearchHit>, val hasText: Boolean, val truncated: Boolean)
internal data class PdfMatch(val range: IntRange, val snippet: String)

private val spaces = Regex("\\s+")
private val cjkWrap = Regex("""(?<=[\u3400-\u9fff，。！？、；：])[ \t]*\r?\n[ \t]*(?=[\u3400-\u9fff])""")
private val wordWrap = Regex("""(?<=[a-zA-Z])[-\u00ad][ \t]*\r?\n[ \t]*(?=[a-zA-Z])""")
private val singleBreak = Regex("""(?<!\n)\n(?!\n)""")
private const val MAX_HITS = 1000

internal fun String.joinPdfLines(): String = replace(cjkWrap, "").replace(wordWrap) {
    if (it.value.startsWith('-')) "-" else ""
}.replace(singleBreak, " ")

internal fun String.unwrapPdfWords(): String = replace(cjkWrap, "").replace(wordWrap, "")

// 三种读法共用原文偏移。跨行拼接、去掉行尾连字符后仍能定位到同一组字形。
internal fun pdfMatches(text: String, query: String, limit: Int = MAX_HITS): List<PdfMatch> {
    val needle = query.replace(spaces, " ").trim()
    if (needle.length < 2 || limit <= 0) return emptyList()
    val found = sortedMapOf<Int, PdfMatch>()
    val skip = BooleanArray(text.length)
    val offsets = IntArray(text.length)
    fun scan() {
        val line = buildString {
            for (i in text.indices) {
                if (skip[i]) continue
                val c = if (text[i].isWhitespace()) ' ' else text[i]
                if (c == ' ' && (isEmpty() || last() == ' ')) continue
                offsets[length] = i
                append(c)
            }
        }.trimEnd()
        var from = 0
        while (from < line.length) {
            val at = line.indexOf(needle, from, ignoreCase = true)
            if (at < 0) break
            from = at + needle.length
            val start = offsets[at]
            if (found.size >= limit && start >= found.lastKey()) break
            if (start !in found) {
                val snippet = line.substring((at - 48).coerceAtLeast(0), (from + 96).coerceAtMost(line.length))
                found[start] = PdfMatch(start..offsets[from - 1], snippet)
                if (found.size > limit) found.remove(found.lastKey())
            }
        }
    }
    scan()
    if ('\n' in text) {
        var joined = false
        val hyphens = mutableListOf<Int>()
        for (wrap in cjkWrap.findAll(text)) {
            for (i in wrap.range) skip[i] = true
            joined = true
        }
        for (wrap in wordWrap.findAll(text)) {
            for (i in wrap.range) skip[i] = true
            if (text[wrap.range.first] == '-') {
                skip[wrap.range.first] = false
                hyphens.add(wrap.range.first)
            }
            joined = true
        }
        if (joined) scan()
        if (hyphens.isNotEmpty()) {
            for (i in hyphens) skip[i] = true
            scan()
        }
    }
    return found.values.toList()
}

internal fun matchingSnippet(text: String, query: String) = pdfMatches(text, query, 1).firstOrNull()?.snippet

// 只合并同一基线的相邻字形，跨行和分栏保留各自的矩形。
internal fun searchBoxes(glyphs: List<Rect?>, range: IntRange, width: Float, height: Float): List<Rect> {
    val lines = mutableListOf<Rect>()
    for (index in range) {
        val box = glyphs.getOrNull(index) ?: continue
        val last = lines.lastOrNull()
        val size = maxOf(box.height, last?.height ?: 0f)
        if (last != null && abs(last.bottom - box.bottom) < size * 0.45f &&
            box.left - last.right < size && last.left - box.right < size) {
            lines[lines.lastIndex] = Rect(minOf(last.left, box.left), minOf(last.top, box.top),
                maxOf(last.right, box.right), maxOf(last.bottom, box.bottom))
        } else lines.add(box)
    }
    return lines.map { Rect(it.left / width, it.top / height, it.right / width, it.bottom / height) }
}

/** 逐页释放文本和字形，只保留命中的短摘录与归一化坐标。 */
internal suspend fun PdfDocumentHolder.searchPdf(pane: BookPane, query: String): PdfSearchResult = readPdf { document, job ->
    val hits = mutableListOf<PdfSearchHit>()
    var hasText = false
    val buffer = StringWriter()
    val glyphs = mutableListOf<Rect?>()
    val stripper = object : PDFTextStripper() {
        var width = 0f
        var height = 0f

        override fun processPage(page: PDPage) {
            job.ensureActive()
            if (hits.size > MAX_HITS) return
            val crop = page.cropBox
            val rotated = page.rotation % 180 != 0
            width = if (rotated) crop.height else crop.width
            height = if (rotated) crop.width else crop.height
            buffer.buffer.setLength(0)
            glyphs.clear()
            super.processPage(page)
            val text = buffer.toString()
            if (text.isBlank()) return
            hasText = true
            for (match in pdfMatches(text, query, MAX_HITS + 1 - hits.size)) {
                hits.add(PdfSearchHit(pane, currentPageNo - 1, match.snippet,
                    searchBoxes(glyphs, match.range, width, height)))
            }
        }

        override fun writeString(text: String, positions: List<TextPosition>) {
            job.ensureActive()
            // PDFBox 会插入空格和换行，也会将连字展开成多个字符。
            val start = buffer.buffer.length
            while (glyphs.size < start + text.length) glyphs.add(null)
            var offset = 0
            for (position in positions) {
                val raw = position.unicode ?: continue
                val value = if (text.startsWith(raw, offset)) raw else Normalizer.normalize(raw, Normalizer.Form.NFKC)
                if (!text.startsWith(value, offset)) break
                val box = position.glyphLine(width, height)?.box
                repeat(value.length) { glyphs[start + offset++] = box }
            }
            super.writeString(text, positions)
        }
    }
    stripper.writeText(document, buffer)
    PdfSearchResult(hits.take(MAX_HITS), hasText, hits.size > MAX_HITS)
}
