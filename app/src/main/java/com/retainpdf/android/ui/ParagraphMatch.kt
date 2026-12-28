package com.retainpdf.android.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.retainpdf.android.data.BookPane
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 行和段落的矩形按旋转后的页面归一化，保留分行边界以免高亮跨过栏间空白。 */
internal data class PdfLine(val text: String, val box: Rect)

internal class PdfParagraph(val lines: List<PdfLine>, private val breakAt: Int = -1) {
    val box = Rect(lines.minOf { it.box.left }, lines.minOf { it.box.top },
        lines.maxOf { it.box.right }, lines.maxOf { it.box.bottom })
    val text = lines.joinToString(" ") { it.text }
    val anchors = sharedTerm.findAll(text).map { it.value.lowercase() }.toSet()
    val numbers = anchors.filter { it.first().isDigit() }.toSet()
    val length = text.sumOf { if (it.code in 0x3400..0x9fff) 2.5 else 1.0 }.toFloat()

    // 复制和提问只使用实际命中的行，不能用整块外接矩形再次提取其他栏或段间文字。
    val excerpt: String get() = lines.mapIndexed { i, line ->
        (if (i == breakAt) "\n" else "") + line.text.trim()
    }.joinToString("\n").joinPdfLines().replace('\u0000', ' ').trim()

    fun contains(point: Offset) = lines.any { line ->
        val box = line.box
        point.x in (box.left - 0.005f)..(box.right + 0.005f) &&
            point.y in (box.top - box.height * 0.18f)..(box.bottom + box.height * 0.25f)
    }

    private companion object {
        val sharedTerm = Regex("""\d+(?:[.,]\d+)*|[A-Za-z][A-Za-z0-9-]{2,}|[A-Z]{2}""")
    }
}

internal data class ParagraphPair(val source: PdfParagraph, val translated: PdfParagraph) {
    operator fun get(pane: BookPane) = if (pane == BookPane.SOURCE) source else translated
}

/** 先分离同行的不同栏，再从相邻的基线、缩进和行距恢复段落。这里的输入为 PDF 点。 */
internal fun groupParagraphs(glyphs: List<PdfLine>, width: Float, height: Float): List<PdfParagraph> {
    if (width <= 0 || height <= 0 || glyphs.isEmpty()) return emptyList()
    val lines = mutableListOf<PdfLine>()
    val sorted = glyphs.sortedBy { it.box.bottom }
    var start = 0
    while (start < sorted.size) {
        val first = sorted[start].box
        var end = start + 1
        while (end < sorted.size && sorted[end].box.bottom - first.bottom < first.height * 0.45f) end++
        var box = Rect.Zero
        val text = StringBuilder()
        fun finish() {
            if (text.isNotEmpty()) lines += PdfLine(text.toString(), box)
            text.clear()
        }
        for (glyph in sorted.subList(start, end).sortedBy { it.box.left }) {
            val g = glyph.box
            val gap = g.left - box.right
            if (text.isNotEmpty() && gap > max(box.height, g.height) * 1.7f) finish()
            if (text.isEmpty()) box = g else {
                if (gap > g.height * 0.22f) text.append(' ')
                box = Rect(box.left, min(box.top, g.top), max(box.right, g.right), max(box.bottom, g.bottom))
            }
            text.append(glyph.text)
        }
        finish()
        if (lines.size > 2000) return emptyList()
        start = end
    }
    val groups = mutableListOf<MutableList<PdfLine>>()
    for (line in lines) {
        val b = line.box
        val previous = groups.asReversed().firstOrNull { group ->
            val a = group.last().box
            val size = max(a.height, b.height)
            val distance = b.bottom - a.bottom
            distance in size * 0.55f..size * 1.95f &&
                min(a.height, b.height) >= size * 0.68f &&
                abs(b.left - a.left) < size * 2.6f && b.left - a.left < size * 0.9f &&
                min(a.right, b.right) > max(a.left, b.left) &&
                !(a.width < b.width * 0.68f && group.last().text.last() in ".!?。！？")
        }
        if (previous == null) groups.add(mutableListOf(line)) else previous.add(line)
        if (groups.size > 200) return emptyList()
    }
    return groups.map { group ->
        PdfParagraph(group.map {
            val b = it.box
            PdfLine(it.text, Rect(b.left / width, b.top / height, b.right / width, b.bottom / height))
        })
    }
}

// 在通栏标题、图表之间按先左栏后右栏阅读。只对页面中部有明确栏间空白的区段调整顺序。
private fun readingOrder(paragraphs: List<PdfParagraph>): List<PdfParagraph> = buildList {
    val right = mutableListOf<PdfParagraph>()
    for (p in paragraphs) {
        when {
            p.box.left >= 0.51f -> right.add(p)
            p.box.right <= 0.49f -> add(p)
            else -> {
                addAll(right)
                right.clear()
                add(p)
            }
        }
    }
    addAll(right)
}

internal class ParagraphMap(sourcePage: List<PdfParagraph>, translatedPage: List<PdfParagraph>) {
    private val source = readingOrder(sourcePage)
    private val translated = readingOrder(translatedPage)
    // 只把各自页面内唯一的编号和术语当作强证据，页眉、重复词和常见年份不能抢走配对。
    private val anchors = mutableSetOf<String>()
    private val ambiguous = mutableSetOf<String>()
    init {
        fun counts(paragraphs: List<PdfParagraph>) = paragraphs.flatMap { it.anchors }.groupingBy { it }.eachCount()
        val translatedCounts = counts(translated)
        for ((term, count) in counts(source)) {
            val other = translatedCounts[term] ?: continue
            if (count == 1 && other == 1) anchors.add(term)
            // 同一编号在两页中出现的段数不同，单靠位置无法判断哪一段是新增的说明。
            if (term.first().isDigit() && count != other) ambiguous.add(term)
        }
    }

    private val pairs = align()

    private fun similarity(a: PdfParagraph, b: PdfParagraph) = min(a.length, b.length) / max(a.length, b.length)

    // 只在同栏向下寻找相邻的第二段。保留原行框，段间空白不参与命中和绘制。
    private fun join(first: PdfParagraph, second: PdfParagraph): PdfParagraph? {
        val end = first.lines.last().box
        val start = second.lines.first().box
        val lineHeight = max(end.height, start.height)
        val gap = start.top - end.bottom
        if (gap !in 0f..lineHeight * 8f || min(end.height, start.height) < lineHeight * 0.7f) return null
        if (abs(first.box.left - second.box.left) > 0.08f ||
            min(first.box.right, second.box.right) <= max(first.box.left, second.box.left)) return null
        return PdfParagraph(first.lines + second.lines, first.lines.size)
    }

    private fun splitScore(i: Int, j: Int, joined: PdfParagraph, mergeSource: Boolean): Float {
        val a = if (mergeSource) translated[j] else source[i]
        val many = if (mergeSource) source else translated
        val end = if (mergeSource) i else j
        val first = many[end - 1]
        val second = many[end]
        // 任何一半有指向其他原文段落的唯一术语，都不能并入当前配对。
        if (joined.anchors.any { it in anchors && it !in a.anchors }) return -1f
        if (joined.numbers.any { it !in a.numbers }) return -1f
        fun supported(p: PdfParagraph) = p.anchors.any { it in anchors && it in a.anchors }
        val weight = if (mergeSource) score(i, j, a = joined) else score(i, j, b = joined)
        if (weight < 0.65f) return -1f
        if (supported(first) && supported(second)) return weight + 0.5f

        // 缺少独立证据时，要求拆段侧段数更多、间距小，且合并后长度明显更接近。
        if (many.size <= min(source.size, translated.size) || joined.numbers.any { it in ambiguous }) return -1f
        if (second.box.top - first.box.bottom > first.lines.last().box.height * 3.5f) return -1f
        val length = similarity(a, joined)
        val bestSingle = max(similarity(a, first), similarity(a, second))
        if (length < 0.65f || length < bestSingle + 0.16f) return -1f
        return weight
    }

    private fun score(i: Int, j: Int, a: PdfParagraph = source[i], b: PdfParagraph = translated[j]): Float {
        val common = a.anchors.count { it in anchors && it in b.anchors }
        if (common == 0 && (a.anchors.any { it in anchors || it in ambiguous } ||
                b.anchors.any { it in anchors || it in ambiguous })) return -1f
        // 两侧各有不同的数字时，共同年份或术语不能掩盖图号等冲突。
        if (a.numbers.any { it !in b.numbers } && b.numbers.any { it !in a.numbers }) return -1f
        val dx = abs(a.box.left - b.box.left)
        val dy = abs(a.box.center.y - b.box.center.y)
        val leftCenter = if (a === source[i]) i + 0.5f else i.toFloat()
        val rightCenter = if (b === translated[j]) j + 0.5f else j.toFloat()
        val order = abs(leftCenter / source.size - rightCenter / translated.size)
        val length = similarity(a, b)
        if (common > 0) return 4f + min(common, 4) + length - dx - dy
        if (dx > 0.23f || dy > 0.35f || length < 0.25f) return -1f
        if (source.size != translated.size && dy > 0.10f) return -1f
        return 1.1f + length - dx * 3f - dy * 2f - order * 2f
    }

    /** 单调序列对齐，允许任意一边插入标题或少一个段落，不强制按下标配对。 */
    private fun align(): List<ParagraphPair> {
        if (source.isEmpty() || translated.isEmpty()) return emptyList()
        fun joined(page: List<PdfParagraph>) = page.mapIndexed { k, p -> if (k == 0) null else join(page[k - 1], p) }
        val left = joined(source)
        val right = joined(translated)
        val totals = Array(source.size + 1) { FloatArray(translated.size + 1) }
        val merged = Array(source.size) { arrayOfNulls<BookPane>(translated.size) }
        for (i in source.indices) for (j in translated.indices) {
            val bestSkip = max(totals[i][j + 1], totals[i + 1][j])
            val weight = score(i, j)
            totals[i + 1][j + 1] = if (weight < 0.65f) bestSkip else max(bestSkip, totals[i][j] + weight)
            // 一次消费同一侧的两段，保持一对一、二对一和一对二互斥。平分时优先保留单段。
            fun consider(candidate: PdfParagraph?, pane: BookPane) {
                if (candidate == null) return
                val fromLeft = pane == BookPane.SOURCE
                val combined = splitScore(i, j, candidate, fromLeft)
                val previous = if (fromLeft) totals[i - 1][j] else totals[i][j - 1]
                if (combined >= 0.65f && previous + combined > totals[i + 1][j + 1]) {
                    totals[i + 1][j + 1] = previous + combined
                    merged[i][j] = pane
                }
            }
            consider(right[j], BookPane.TRANSLATED)
            consider(left[i], BookPane.SOURCE)
        }
        var i = source.size
        var j = translated.size
        return buildList {
            while (i > 0 && j > 0) {
                when (totals[i][j]) {
                    totals[i - 1][j] -> i--
                    totals[i][j - 1] -> j--
                    else -> {
                        i--
                        j--
                        when (merged[i][j]) {
                            BookPane.SOURCE -> {
                                add(ParagraphPair(checkNotNull(left[i]), translated[j]))
                                i--
                            }
                            BookPane.TRANSLATED -> {
                                add(ParagraphPair(source[i], checkNotNull(right[j])))
                                j--
                            }
                            null -> add(ParagraphPair(source[i], translated[j]))
                        }
                    }
                }
            }
        }
    }

    fun at(pane: BookPane, point: Offset): ParagraphPair? {
        return pairs.firstOrNull { it[pane].contains(point) }
    }
}
