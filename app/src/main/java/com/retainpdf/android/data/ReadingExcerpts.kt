package com.retainpdf.android.data

/** 一条收藏同时有摘录和笔记时，只显示、导出一次。页码在展示时才转换成从 1 开始。 */
internal data class ReadingExcerpt(
    val page: Int, val pane: BookPane, val quote: String, val note: String = "",
    val important: Boolean = false, val highlight: BookHighlight? = null,
) {
    val label get() = when {
        highlight != null -> "高亮"
        note.isNotBlank() -> "笔记"
        else -> "书签"
    }
}

internal fun readingExcerpts(favorites: List<FavoriteRow>, highlights: List<BookHighlight>): List<ReadingExcerpt> =
    buildList {
        for (row in favorites) add(ReadingExcerpt(row.pageIdx, row.pane, row.quoteText, row.note, row.important))
        for (mark in highlights) add(ReadingExcerpt(mark.page, mark.pane, mark.quote, highlight = mark))
    }.sortedWith(compareBy(ReadingExcerpt::page, ReadingExcerpt::pane))

internal fun markdownFileName(title: String): String {
    val base = title.replace(Regex("""[\p{Cntrl}\\/:*?"<>|]"""), "_").trim(' ', '.')
        .take(64).trimEnd { it.isHighSurrogate() }.ifBlank { "阅读摘录" }
    return "$base.md"
}

// 摘录与笔记均按纯文本保存，保留换行，避免原文中的标题、图片或 HTML 改写文档结构。
private fun String.markdownText() = buildString {
    for (c in this@markdownText) when (c) {
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '&' -> append("&amp;")
        in "\\`*_{}[]()#+-!|~" -> append('\\').append(c)
        else -> append(c)
    }
}

internal fun Appendable.writeReadingMarkdown(title: String, entries: List<ReadingExcerpt>) {
    appendLine("# " + title.lineSequence().joinToString(" ").trim().ifBlank { "阅读摘录" }.markdownText())
    var lastPage: Int? = null
    for (entry in entries) {
        if (entry.page != lastPage) {
            appendLine()
            appendLine("## 第 ${entry.page + 1} 页")
            lastPage = entry.page
        }
        appendLine()
        appendLine("### ${entry.pane.label} · ${entry.label}" + if (entry.important) " · 重要" else "")
        if (entry.quote.isNotBlank()) {
            appendLine()
            for (line in entry.quote.lineSequence()) appendLine("> ${line.markdownText()}  ")
        }
        if (entry.note.isNotBlank()) {
            appendLine()
            for (line in entry.note.lineSequence()) appendLine("${line.markdownText()}  ")
        }
    }
}
