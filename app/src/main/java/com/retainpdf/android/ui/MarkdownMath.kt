package com.retainpdf.android.ui

/** 保留分隔符在 text 中，公式错误、流式未结束或本机无法排版时仍可读。 */
internal fun mathSpanAt(source: String, start: Int): MdSpan? {
    val close = when {
        source.startsWith("\\(", start) -> "\\)"
        source.startsWith("\\[", start) -> "\\]"
        source.startsWith("$$", start) -> "$$"
        source[start] == '$' -> "$"
        else -> return null
    }
    val body = start + close.length
    val display = close == "$$" || close == "\\]"
    if (close == "$" && source.getOrNull(body)?.isWhitespace() != false) return null
    var pos = body
    while (pos < source.length) {
        if (source.startsWith(close, pos)) {
            val tex = source.substring(body, pos)
            if (close == "$" && (tex.lastOrNull()?.isWhitespace() != false ||
                    source.getOrNull(pos + 1)?.isDigit() == true || tex.all { it.isDigit() || it in ".," })) return null
            val raw = source.substring(start, pos + close.length)
            return MdSpan(raw, math = tex.takeIf { it.isNotBlank() }, display = display)
        }
        if (close == "$" && source[pos] == '`') return null
        pos += if (source[pos] == '\\') 2 else 1
    }
    // 未闭合的价格标记不能吞掉本行后面的 Markdown。
    return if (close == "$" && source[body].isDigit()) null else MdSpan(source.substring(start))
}

internal fun mathFence(body: String, raw: String): MdSpan {
    val text = body.trim()
    val wrapped = if (text.isEmpty()) null else mathSpanAt(text, 0)
    val math = if (wrapped?.text == text && wrapped.math != null) wrapped.math else text
    return MdSpan(raw, math = math.takeIf { it.isNotEmpty() }, display = true)
}

/** 在按行识别列表、表格之前合并独立公式，矩阵的 \\ 和 aligned 内的 & 都要原样保留。 */
internal fun joinDisplayLines(lines: List<String>): List<String> = buildList {
    var fence: String? = null
    var index = 0
    while (index < lines.size) {
        val line = lines[index++]
        val trimmed = line.trimStart()
        if (fence != null || trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            fence = if (fence == null) trimmed.take(3) else fence.takeUnless { trimmed.startsWith(it) }
            add(line)
            continue
        }
        var pos = 0
        var end: String? = null
        while (pos < line.length) {
            when {
                line[pos] == '`' -> {
                    val next = line.indexOf('`', pos + 1)
                    pos = if (next < 0) line.length else next + 1
                }
                line.startsWith("\\[", pos) || line.startsWith("$$", pos) -> {
                    val formula = mathSpanAt(line, pos)!!
                    if (!formula.display) end = if (line[pos] == '$') "$$" else "\\]"
                    pos += formula.text.length
                }
                line[pos] == '\\' -> pos += 2
                else -> pos++
            }
        }
        if (end == null) add(line) else add(buildString {
            append(line)
            while (index < lines.size) {
                val next = lines[index]
                if (next.trimStart().startsWith("```") || next.trimStart().startsWith("~~~")) break
                append('\n').append(next)
                index++
                if (next.contains(end)) break
            }
        })
    }
}
