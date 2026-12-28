package com.retainpdf.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 气泡里的一段富文本。不追求 CommonMark 全集，流式写到一半也要能稳定显示。 */
internal data class MdSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val strike: Boolean = false,
    val link: String? = null,
    val math: String? = null,
    val display: Boolean = false,
)

internal data class MdListItem(
    val indent: Int,
    val number: Int?,
    val task: Boolean?,
    val spans: List<MdSpan>,
)

internal sealed interface MdBlock {
    data class Paragraph(val lines: List<List<MdSpan>>) : MdBlock
    data class Heading(val level: Int, val spans: List<MdSpan>) : MdBlock
    data class Code(val language: String?, val lines: List<String>) : MdBlock
    data class ListBlock(val ordered: Boolean, val items: List<MdListItem>) : MdBlock
    data class Quote(val lines: List<List<MdSpan>>) : MdBlock
    data class Table(val header: List<List<MdSpan>>, val rows: List<List<List<MdSpan>>>, val align: List<Int>) : MdBlock
    data object Rule : MdBlock
}

internal fun parseMarkdownBlocks(text: String): List<MdBlock> {
    val source = text.replace("\r\n", "\n").replace("\r", "\n")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
    return BlockParser(joinDisplayLines(source.split('\n'))).parse()
}

private class BlockParser(private val lines: List<String>) {
    private var i = 0
    private val heading = Regex("^(#{1,6})\\s+(.+?)(\\s+#+\\s*)?$")
    private val bullet = Regex("^[-*+]\\s+(.+)$")
    private val ordered = Regex("^(\\d{1,4})[.)]\\s+(.+)$")

    fun parse(): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        while (i < lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            val fence = parseFence()
            if (fence != null) {
                blocks += fence
                continue
            }
            val heading = parseHeading()
            if (heading != null) {
                blocks += heading
                continue
            }
            val setext = parseSetext()
            if (setext != null) {
                blocks += setext
                continue
            }
            if (isThematicBreak(trimmed)) {
                blocks += MdBlock.Rule
                i++
                continue
            }
            val quote = parseQuote()
            if (quote != null) {
                blocks += quote
                continue
            }
            val listBlock = parseList()
            if (listBlock != null) {
                blocks += listBlock
                continue
            }
            val table = parseTable()
            if (table != null) {
                blocks += table
                continue
            }
            blocks += parseParagraph()
        }
        return blocks
    }

    private fun parseFence(): MdBlock? {
        val trimmed = lines[i].trim()
        if (!trimmed.startsWith("```") && !trimmed.startsWith("~~~")) return null
        val mark = trimmed.take(3)
        val language = trimmed.drop(3).trim().split(' ', '\t').firstOrNull()?.takeIf { it.isNotEmpty() }
        val body = mutableListOf<String>()
        val start = i
        i++
        while (i < lines.size && !lines[i].trim().startsWith(mark)) {
            body += lines[i]
            i++
        }
        val closed = i < lines.size
        if (closed) i++
        if (language?.lowercase() in setOf("latex", "tex", "math")) {
            val raw = lines.subList(start, i).joinToString("\n")
            val span = if (closed) mathFence(body.joinToString("\n"), raw) else MdSpan(raw, code = true)
            return MdBlock.Paragraph(listOf(listOf(span)))
        }
        return MdBlock.Code(language, body)
    }

    private fun parseHeading(): MdBlock.Heading? {
        val match = heading.matchEntire(lines[i].trim()) ?: return null
        i++
        return MdBlock.Heading(match.groupValues[1].length, parseMarkdownInline(match.groupValues[2]))
    }

    private fun parseSetext(): MdBlock? {
        if (i + 1 >= lines.size) return null
        val current = lines[i].trim()
        val next = lines[i + 1].trim()
        if (current.isEmpty() || current.startsWith("#") || current.startsWith("```")) return null
        if (next.isNotEmpty() && next.all { it == '=' }) {
            i += 2
            return MdBlock.Heading(1, parseMarkdownInline(current))
        }
        if (next.isNotEmpty() && next.all { it == '-' } && bullet.find(current) == null && ordered.find(current) == null) {
            i += 2
            return MdBlock.Heading(2, parseMarkdownInline(current))
        }
        return null
    }

    private fun parseQuote(): MdBlock.Quote? {
        if (!lines[i].trim().startsWith(">")) return null
        val body = mutableListOf<String>()
        while (i < lines.size && lines[i].trim().startsWith(">")) {
            body += lines[i].trim().drop(1).removePrefix(" ")
            i++
        }
        return MdBlock.Quote(body.map { parseMarkdownInline(it) })
    }

    private fun parseList(): MdBlock.ListBlock? {
        val start = lines[i].trim()
        val startOrdered = ordered.find(start)
        if (bullet.find(start) == null && startOrdered == null) return null
        val isOrdered = startOrdered != null
        val items = mutableListOf<MdListItem>()
        while (i < lines.size) {
            val line = lines[i]
            val text = line.trimStart()
            if (text.isEmpty()) break
            val indent = line.length - text.length
            val nextBullet = bullet.find(text)
            val nextOrdered = ordered.find(text)
            if (nextBullet == null && nextOrdered == null) {
                if (indent >= 2 && items.isNotEmpty()) {
                    val last = items.last()
                    items[items.lastIndex] = last.copy(spans = last.spans + parseMarkdownInline(text))
                    i++
                    continue
                }
                break
            }
            if ((nextOrdered != null) != isOrdered) break
            var content = nextOrdered?.groupValues?.get(2) ?: nextBullet!!.groupValues[1]
            var task: Boolean? = null
            Regex("^\\[( |x|X)\\]\\s+(.*)$").find(content)?.let { match ->
                task = match.groupValues[1].equals("x", ignoreCase = true)
                content = match.groupValues[2]
            }
            items += MdListItem(indent / 2, nextOrdered?.groupValues?.get(1)?.toIntOrNull(), task, parseMarkdownInline(content))
            i++
        }
        if (items.isEmpty()) return null
        return MdBlock.ListBlock(isOrdered, items)
    }

    private fun parseTable(): MdBlock.Table? {
        val headerLine = lines[i].trim()
        if (!headerLine.contains('|')) return null
        if (i + 1 >= lines.size || !isTableSeparator(lines[i + 1].trim())) return null
        val headerCells = splitTableRow(headerLine)
        val align = tableAlign(lines[i + 1], headerCells.size)
        if (align.isEmpty()) return null
        i += 2
        val rows = mutableListOf<List<List<MdSpan>>>()
        while (i < lines.size) {
            val row = lines[i].trim()
            if (row.isEmpty() || !row.contains('|')) break
            val cells = splitTableRow(row).padTo(headerCells.size)
            rows += cells.map { parseMarkdownInline(it) }
            i++
        }
        return MdBlock.Table(headerCells.map { parseMarkdownInline(it) }, rows, align)
    }

    private fun parseParagraph(): MdBlock.Paragraph {
        // 其它块都未匹配时，至少消费当前行。流式输出的「#」在标题写完前按原文显示。
        val para = mutableListOf(lines[i++].trim())
        while (i < lines.size) {
            val text = lines[i].trim()
            if (text.isEmpty()) break
            if (heading.matches(text) || text.startsWith("```") || text.startsWith("~~~") || text.startsWith(">")) break
            if (bullet.find(text) != null || ordered.find(text) != null) break
            if (isThematicBreak(text)) break
            if (text.contains('|') && i + 1 < lines.size && isTableSeparator(lines[i + 1].trim())) break
            para += text
            i++
        }
        return MdBlock.Paragraph(para.map { parseMarkdownInline(it) })
    }
}

private fun isThematicBreak(text: String): Boolean {
    val compact = text.replace(" ", "")
    if (compact.length < 3) return false
    return compact.all { it == '-' } || compact.all { it == '*' } || compact.all { it == '_' }
}

private fun isTableSeparator(text: String): Boolean {
    if (!text.contains('|') && !text.contains('-')) return false
    val cells = splitTableRow(text)
    if (cells.size < 2) return false
    return cells.all { cell ->
        val c = cell.replace(" ", "")
        c.isNotEmpty() && c.all { it == '-' || it == ':' }
    }
}

private fun splitTableRow(line: String): List<String> {
    var row = line.trim()
    if (row.startsWith("|")) row = row.drop(1)
    if (row.endsWith("|")) row = row.dropLast(1)
    if (row.isEmpty()) return emptyList()
    val cells = mutableListOf<String>()
    val current = StringBuilder()
    var escaped = false
    var pos = 0
    while (pos < row.length) {
        val ch = row[pos]
        if (!escaped && (ch == '\\' || ch == '$')) {
            val math = mathSpanAt(row, pos)
            if (math?.math != null) {
                current.append(math.text)
                pos += math.text.length
                continue
            }
        }
        pos++
        when {
            escaped -> {
                current.append(ch)
                escaped = false
            }
            ch == '\\' -> {
                current.append(ch)
                escaped = true
            }
            ch == '|' -> {
                cells += current.toString().trim()
                current.clear()
            }
            else -> current.append(ch)
        }
    }
    cells += current.toString().trim()
    return cells
}

private fun tableAlign(separator: String, columns: Int): List<Int> {
    val cells = splitTableRow(separator)
    if (cells.size != columns) return emptyList()
    return cells.map { cell ->
        val c = cell.replace(" ", "")
        when {
            c.startsWith(":") && c.endsWith(":") -> 2
            c.endsWith(":") -> 1
            else -> 0
        }
    }
}

private fun List<String>.padTo(size: Int): List<String> =
    if (size <= this.size) take(size) else this + List(size - this.size) { "" }

internal fun parseMarkdownInline(text: String): List<MdSpan> = InlineParser(text).parse()

private class InlineParser(private val src: String) {
    private var i = 0
    private val out = mutableListOf<MdSpan>()
    private val buf = StringBuilder()

    fun parse(): List<MdSpan> {
        out.clear()
        buf.clear()
        i = 0
        while (i < src.length) {
            when {
                src[i] == '\\' && i + 1 < src.length && src[i + 1] in "\\*_~#!|>$" -> {
                    buf.append(src[i + 1])
                    i += 2
                }
                (src[i] == '\\' || src[i] == '$') && tryMath() -> Unit
                src[i] == '`' -> {
                    val close = src.indexOf('`', i + 1)
                    if (close > i) {
                        flush()
                        out += MdSpan(src.substring(i + 1, close), code = true)
                        i = close + 1
                    } else {
                        buf.append(src[i])
                        i++
                    }
                }
                src.startsWith("***", i) -> wrap(3, out, buf) { MdSpan(it, bold = true, italic = true) }
                src.startsWith("**", i) -> wrap(2, out, buf) { MdSpan(it, bold = true) }
                src.startsWith("__", i) -> wrap(2, out, buf) { MdSpan(it, bold = true) }
                src.startsWith("~~", i) -> wrap(2, out, buf) { MdSpan(it, strike = true) }
                src[i] == '*' -> wrap(1, out, buf) { MdSpan(it, italic = true) }
                src.startsWith("<br>", i) || src.startsWith("<br/>", i) || src.startsWith("<br />", i) -> {
                    buf.append('\n')
                    i += when {
                        src.startsWith("<br>", i) -> 4
                        src.startsWith("<br/>", i) -> 5
                        else -> 6
                    }
                }
                src[i] == '<' && tryAutolink(out, buf) -> Unit
                src.startsWith("![", i) && tryLink(out, buf, image = true) -> Unit
                src[i] == '[' && tryLink(out, buf, image = false) -> Unit
                src.startsWith("http://", i) || src.startsWith("https://", i) -> tryBareUrl(out, buf)
                else -> {
                    buf.append(src[i])
                    i++
                }
            }
        }
        flush()
        return out
    }

    private fun tryMath(): Boolean {
        val span = mathSpanAt(src, i) ?: return false
        if (span.math == null) buf.append(span.text) else {
            flush()
            out += span
        }
        i += span.text.length
        return true
    }

    private fun flush() {
        if (buf.isNotEmpty()) {
            out += MdSpan(buf.toString())
            buf.clear()
        }
    }

    private fun wrap(len: Int, out: MutableList<MdSpan>, buf: StringBuilder, factory: (String) -> MdSpan) {
        val mark = src.substring(i, i + len)
        var close = src.indexOf(mark, i + len)
        while (close > i + len && (src[close - 1] == ' ' || src[close - 1] == '\n')) {
            close = src.indexOf(mark, close + len)
        }
        if (close < 0 || close + len > src.length) {
            buf.append(src[i])
            i++
            return
        }
        val body = src.substring(i + len, close)
        if (body.isEmpty()) {
            buf.append(src[i])
            i++
            return
        }
        flush()
        val styled = factory(body)
        if (body.contains('$') || body.contains("\\(") || body.contains("\\[")) {
            out += InlineParser(body).parse().map { span ->
                span.copy(bold = span.bold || styled.bold, italic = span.italic || styled.italic,
                    strike = span.strike || styled.strike)
            }
        } else out += styled
        i = close + len
    }

    private fun tryAutolink(out: MutableList<MdSpan>, buf: StringBuilder): Boolean {
        val end = src.indexOf('>', i + 1)
        if (end < 0) return false
        val url = src.substring(i + 1, end)
        if (!url.startsWith("http://") && !url.startsWith("https://") && !url.startsWith("mailto:")) return false
        flush()
        out += MdSpan(url, link = url)
        i = end + 1
        return true
    }

    private fun tryLink(out: MutableList<MdSpan>, buf: StringBuilder, image: Boolean): Boolean {
        val open = if (image) i + 2 else i + 1
        val close = src.indexOf(']', open)
        if (close < 0 || close + 1 >= src.length || src[close + 1] != '(') return false
        val end = src.indexOf(')', close + 2)
        if (end < 0) return false
        val label = src.substring(open, close)
        val url = src.substring(close + 2, end).trim()
        if (url.isEmpty()) return false
        flush()
        if (image) {
            out += MdSpan(if (label.isBlank()) "图片" else label, link = url)
        } else {
            val nested = InlineParser(label).parse()
            if (nested.isEmpty()) out += MdSpan(label, link = url)
            else out += nested.map { it.copy(link = url) }
        }
        i = end + 1
        return true
    }

    private fun tryBareUrl(out: MutableList<MdSpan>, buf: StringBuilder) {
        var end = i
        while (end < src.length && !src[end].isWhitespace() && src[end] !in ")]}>\"'") end++
        val url = src.substring(i, end).trimEnd('.', ',', ';', ':')
        if (url.isEmpty()) return
        flush()
        out += MdSpan(url, link = url)
        i += url.length
    }
}

@Composable
internal fun MarkdownText(text: String, color: Color, modifier: Modifier = Modifier, style: TextStyle = TextStyle(fontSize = 13.5.sp, lineHeight = 20.sp)) {
    val skin = LocalRetainColors.current
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { block -> MarkdownBlock(block, color, skin, style) }
        }
    }
}

@Composable
private fun MarkdownBlock(block: MdBlock, color: Color, skin: RetainColors, style: TextStyle) {
    when (block) {
        is MdBlock.Paragraph -> if (block.lines.any { line -> line.any { it.math != null } }) {
            // 同一段的行内公式、独立公式和正文共用排版器，流式更新只替换内容。
            MarkdownLine(buildList {
                block.lines.forEachIndexed { index, line ->
                    if (index > 0) add(MdSpan("\n"))
                    addAll(line)
                }
            }, color, style)
        } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.lines.forEach { line -> MarkdownLine(line, color, style) }
        }
        is MdBlock.Heading -> MarkdownLine(
            block.spans,
            color,
            when (block.level) {
                1 -> style.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
                2 -> style.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
                3 -> style.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                else -> style.copy(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
            },
        )
        is MdBlock.Code -> Surface(
            shape = RoundedCornerShape(8.dp),
            color = skin.bg,
            border = BorderStroke(1.dp, skin.line),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                block.language?.let {
                    Text(it, style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium), color = skin.muted)
                }
                Text(
                    block.lines.joinToString("\n"),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp),
                    color = color,
                )
            }
        }
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.items.forEach { item ->
                Row(Modifier.fillMaxWidth().padding(start = (item.indent * 14).dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val marker = when {
                        item.task == true -> "☑"
                        item.task == false -> "☐"
                        block.ordered -> "${item.number ?: 1}."
                        else -> "•"
                    }
                    Text(marker, style = style, color = if (item.task == true) skin.ok else color)
                    MarkdownLine(item.spans, color, style, Modifier.weight(1f))
                }
            }
        }
        is MdBlock.Quote -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(color = skin.accent.copy(alpha = 0.4f), shape = RoundedCornerShape(2.dp)) {
                Column(Modifier.padding(vertical = 8.dp).widthIn(min = 3.dp)) {}
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                block.lines.forEach { line ->
                    MarkdownLine(line, color, style.copy(fontStyle = FontStyle.Italic))
                }
            }
        }
        is MdBlock.Table -> MarkdownTable(block, color, skin, style)
        MdBlock.Rule -> HorizontalDivider(color = skin.line, thickness = 1.dp)
    }
}

@Composable
private fun MarkdownTable(block: MdBlock.Table, color: Color, skin: RetainColors, style: TextStyle) {
    Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Row(Modifier.background(skin.bg, RoundedCornerShape(6.dp)).padding(vertical = 4.dp, horizontal = 6.dp)) {
            block.header.forEachIndexed { index, cell ->
                MarkdownLine(cell, color, style.copy(fontWeight = FontWeight.SemiBold, fontSize = 12.sp), tableCell(cell), block.align.getOrElse(index) { 0 })
            }
        }
        block.rows.forEach { row ->
            Row(Modifier.padding(vertical = 3.dp, horizontal = 6.dp)) {
                row.forEachIndexed { index, cell ->
                    MarkdownLine(cell, color, style.copy(fontSize = 12.sp), tableCell(cell), block.align.getOrElse(index) { 0 })
                }
            }
        }
    }
}

// 表格可横向滑动。为其中的公式提供有限的测量宽度。
private fun androidx.compose.foundation.layout.RowScope.tableCell(cell: List<MdSpan>) =
    if (cell.any { it.math != null }) Modifier.widthIn(max = 240.dp) else Modifier.weight(1f)

@Composable
private fun MarkdownLine(
    spans: List<MdSpan>,
    color: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
    align: Int = 0,
) {
    val skin = LocalRetainColors.current
    val uri = LocalUriHandler.current
    if (spans.any { it.math != null }) {
        var fallback by remember { mutableStateOf(false) }
        if (!fallback) {
            MathText(spans, color, style, modifier, align, onFailure = { fallback = true })
            return
        }
    }
    val annotated = remember(spans, color, skin) { markdownAnnotated(spans, color, skin) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        annotated,
        modifier = modifier
            .then(if (align == 1) Modifier.fillMaxWidth() else Modifier)
            .pointerInput(annotated) {
                detectTapGestures { position ->
                    layout?.getOffsetForPosition(position)?.let { offset ->
                        annotated.getStringAnnotations("url", offset, offset).firstOrNull()?.item?.let { url ->
                            runCatching { uri.openUri(url) }
                        }
                    }
                }
            },
        style = style,
        color = color,
        onTextLayout = { layout = it },
        overflow = TextOverflow.Ellipsis,
        textAlign = when (align) {
            1 -> androidx.compose.ui.text.style.TextAlign.End
            2 -> androidx.compose.ui.text.style.TextAlign.Center
            else -> androidx.compose.ui.text.style.TextAlign.Start
        },
    )
}

private fun markdownAnnotated(spans: List<MdSpan>, color: Color, skin: RetainColors): AnnotatedString =
    buildAnnotatedString {
        spans.forEach { span ->
            val start = length
            withStyle(
                SpanStyle(
                    fontWeight = if (span.bold) FontWeight.SemiBold else null,
                    fontStyle = if (span.italic) FontStyle.Italic else null,
                    textDecoration = when {
                        span.strike -> TextDecoration.LineThrough
                        span.link != null -> TextDecoration.Underline
                        else -> null
                    },
                    color = when {
                        span.link != null -> skin.accent
                        span.code -> skin.ink
                        else -> color
                    },
                    background = if (span.code) skin.selection else Color.Unspecified,
                    fontFamily = if (span.code) FontFamily.Monospace else null,
                ),
            ) { append(span.text) }
            val end = length
            span.link?.let { url -> addStringAnnotation("url", url, start, end) }
        }
    }
