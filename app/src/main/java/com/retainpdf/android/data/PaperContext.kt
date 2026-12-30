package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql

internal const val MAX_PAPER_CHARS = 12_000
private const val MAX_ABSTRACT_CHARS = 2_400

/** 页码与 PDF 阅读器的显示一致，从 1 开始。 */
internal data class PaperPage(val pane: BookPane, val page: Int, val text: String, val current: Boolean)

internal data class PaperReference(val title: String, val abstractText: String) {
    // 导入时标题默认为文件名，不能把 05 或 05.pdf 当作题名。
    val label = title.trim().replace(Regex("(?i)\\.pdf$"), "").trim().takeIf { it.any(Char::isLetter) }
}

/** 按对话绑定的文档读取，不能依赖可能正被搜索条件过滤的书架列表。 */
internal fun Sql.paperReference(conversationId: String, documentId: String?): PaperReference? {
    val row = query(
        """SELECT c.document_id, substr(r.title, 1, 200), substr(r.abstract, 1, $MAX_ABSTRACT_CHARS + 1)
           FROM ask_conversations c LEFT JOIN item_files f ON f.file_id = c.document_id
           LEFT JOIN item_references r ON r.item_id = f.item_id
           WHERE c.conversation_id = ?""", listOf(conversationId),
    ).rows.singleOrNull()
    check(row != null && row[0] == documentId) { "对话关联的论文已变化，请重新打开对话" }
    if (documentId == null) return null
    return PaperReference((row[1] as? String).orEmpty(), (row[2] as? String).orEmpty())
}

private fun String.quoted(limit: Int): String {
    val value = replace('\u0000', ' ').trim().prependIndent("> ")
    if (value.length <= limit) return value
    val end = if (value[limit - 2].isHighSurrogate()) limit - 2 else limit - 1
    return value.take(end) + "…"
}

/** 仅用于本轮请求。给每个有文字的栏位和首页预留空间，避免过长的原文挤掉译文或摘要。 */
internal fun PaperReference.context(pages: List<PaperPage>): String = buildString {
    append("【当前论文参考资料】\n")
    label?.let { append("书架标签（可能是文件名）\n${it.quoted(200)}\n") }
    val summary = abstractText.replace("\u0000", "").trim()
    if (summary.isNotEmpty()) append("【书库摘要】\n${summary.quoted(MAX_ABSTRACT_CHARS)}\n")
    val available = pages.filter { it.text.isNotBlank() }
        .sortedByDescending { it.current }.distinctBy { it.pane to it.page }
    if (available.isEmpty() && summary.isEmpty()) {
        append("本机未能提取到这篇论文的正文或摘要。")
    }
    for ((index, page) in available.withIndex()) {
        val heading = "【${page.pane.label}第 ${page.page} 页】" + if (page.current) "（当前页）" else ""
        val budget = (MAX_PAPER_CHARS - length) / (available.size - index) - heading.length - 2
        if (budget < 4) break
        append(heading).append('\n').append(page.text.quoted(budget)).append('\n')
    }
}.trimEnd()
