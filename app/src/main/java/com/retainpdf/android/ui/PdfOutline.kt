package com.retainpdf.android.ui

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.IdentityHashMap
import kotlin.coroutines.CoroutineContext

internal data class PdfChapter(val title: String, val page: Int?, val depth: Int)

/** 保留 PDF 自身的顺序。折叠和当前章节都用索引区分重名、同页的条目。 */
internal class PdfOutline(val chapters: List<PdfChapter>, val incomplete: Boolean = false) {
    fun hasChildren(index: Int) = (chapters.getOrNull(index + 1)?.depth ?: 0) > chapters[index].depth

    fun current(page: Int, selected: Int?): Int? {
        if (selected != null && chapters.getOrNull(selected)?.page == page) return selected
        var result: Int? = null
        var start = -1
        for ((index, chapter) in chapters.withIndex()) {
            val target = chapter.page ?: continue
            if (target in start..page) {
                start = target
                result = index
            }
        }
        return result
    }

    fun visible(collapsed: Set<Int>): List<Int> = buildList {
        var hiddenBelow = Int.MAX_VALUE
        for ((index, chapter) in chapters.withIndex()) {
            if (chapter.depth > hiddenBelow) continue
            add(index)
            hiddenBelow = if (index in collapsed) chapter.depth else Int.MAX_VALUE
        }
    }
}

// 同步可能替换文件。侧栏只能使用与当前渲染器相同的 PDF，不能把新文件的页码套到旧文件。
internal suspend fun <T> PdfDocumentHolder.readPdf(block: (PDDocument, CoroutineContext) -> T): T =
    withContext(Dispatchers.IO) {
        check(matchesDiskFile())
        PDDocument.load(file).use { document ->
            ensureActive()
            check(document.numberOfPages == pageCount)
            block(document, coroutineContext).also { check(matchesDiskFile()) }
        }
    }

internal suspend fun PdfDocumentHolder.readOutline(): PdfOutline = readPdf { document, job ->
    val first = document.documentCatalog.documentOutline?.firstChild ?: return@readPdf PdfOutline(emptyList())
    val pages = IdentityHashMap<COSDictionary, Int>()
    document.pages.forEachIndexed { index, page ->
        job.ensureActive()
        pages[page.cosObject] = index
    }
    val chapters = mutableListOf<PdfChapter>()
    val seen = IdentityHashMap<COSDictionary, Boolean>()
    var incomplete = false
    // 使用显式栈，避免层级过深或损坏的兄弟链接导致递归溢出或死循环。
    val pending = ArrayDeque<Pair<PDOutlineItem, Int>>()
    pending.add(first to 0)
    while (pending.isNotEmpty() && chapters.size < 10_000) {
        job.ensureActive()
        val (item, depth) = pending.removeLast()
        if (seen.put(item.cosObject, true) != null) {
            incomplete = true
            continue
        }
        val page = try {
            item.findDestinationPage(document)?.let { pages[it.cosObject] }
        } catch (_: Exception) { null }
        val title = runCatching { item.title }.getOrNull()?.trim().orEmpty().ifBlank { "未命名章节" }
        chapters.add(PdfChapter(title, page, depth))
        runCatching { item.nextSibling }.onFailure { incomplete = true }.getOrNull()?.let { pending.add(it to depth) }
        runCatching { item.firstChild }.onFailure { incomplete = true }.getOrNull()?.let { pending.add(it to depth + 1) }
    }
    PdfOutline(chapters, incomplete || pending.isNotEmpty())
}
