package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.BookRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_LIBRARY_PAGES = 500

internal data class LibraryMatches(
    val id: String, val title: String, val pane: BookPane, val version: String,
    val hits: List<IndexedPassage>, val notice: String?,
)

/** 搜索范围固定为点开时的书单，回到书架仍能继续点选其他匹配页。 */
internal class LibraryTextSearch(val books: List<BookRow>) {
    var query by mutableStateOf("")
    var results by mutableStateOf<List<LibraryMatches>?>(null)
    var message by mutableStateOf("")
    var scroll = LazyListState()

    suspend fun run(vm: AppViewModel, needle: String, progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        val results = mutableListOf<LibraryMatches>()
        var remaining = MAX_LIBRARY_PAGES + 1
        for ((position, original) in books.withIndex()) {
            ensureActive()
            val id = original.documentId
            val book = vm.library.book(id) ?: continue
            val title = book.title.ifBlank { book.sourceFilename }
            for (pane in BookPane.entries) {
                ensureActive()
                if (pane == BookPane.TRANSLATED && !book.hasTranslation) continue
                val label = "${position + 1} / ${books.size} · $title · ${pane.label}"
                try {
                    val pdf = if (pane == BookPane.SOURCE) vm.library.sourcePdf(book) else vm.translatedPdf(id)?.file
                    if (pdf == null) {
                        if (pane == BookPane.SOURCE || book.hasTranslation) {
                            results += LibraryMatches(id, title, pane, "", emptyList(), "本机没有可读文件")
                        }
                        continue
                    }
                    progress(label)
                    val matches = vm.db.fullText.indexed(id, pane, pdf, { page, total ->
                        progress("$label · $page / $total 页")
                    }) { index, version, job ->
                        val coverage = index.coverage()
                        val hits = index.search(needle, remaining, job)
                        LibraryMatches(id, title, pane, version, hits,
                            coverage.takeIf { needle.isBlank() || it.missing.isNotEmpty() }?.notice())
                    }
                    if (matches.hits.isNotEmpty() || matches.notice != null) results += matches
                    remaining -= matches.hits.size
                    if (remaining == 0) return@withContext results
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    results += LibraryMatches(id, title, pane, "", emptyList(), "索引失败，请检查文件和可用空间后重试")
                }
            }
        }
        results
    }
}

@Composable
internal fun LibrarySearchDialog(
    vm: AppViewModel, state: LibraryTextSearch, onDismiss: () -> Unit, onOpen: (ReaderRequest) -> Unit,
) {
    val skin = LocalRetainColors.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<String?>(null) }
    var clearCitations by remember { mutableStateOf<Boolean?>(null) }
    val clearing = clearCitations != null
    val needle = state.query.trim()
    val busy = progress != null
    fun start() {
        if (progress != null) return
        // 弹窗会保留确认回调。以实际点按时的输入为准，不能复用首次打开时的空查询。
        val search = state.query.trim()
        if (!clearing && search.length == 1) return
        keyboard?.hide()
        state.message = ""
        state.results = null
        progress = if (clearing) "正在清除…" else "准备索引…"
        scope.launch {
            try {
                state.scroll = LazyListState()
                if (clearing) {
                    val citations = clearCitations == true
                    val done = withContext(Dispatchers.IO) {
                        if (citations) vm.db.citations.clear() else vm.db.fullText.clear()
                    }
                    val label = if (citations) "引用摘录" else "全文索引"
                    state.message = if (done) "已清除本机$label" else "部分${label}未能清除，请重试"
                    clearCitations = null
                } else {
                    val results = state.run(vm, search) { progress = it }
                    val count = results.sumOf { it.hits.size }
                    state.message = when {
                        search.isEmpty() -> "已检查 ${state.books.size} 本书"
                        count == 0 -> "没有找到匹配内容"
                        count > MAX_LIBRARY_PAGES -> "仅显示前 $MAX_LIBRARY_PAGES 个匹配页，请缩小范围"
                        else -> "找到 ${results.filter { it.hits.isNotEmpty() }.distinctBy { it.id }.size} 本书 · $count 个匹配页"
                    }
                    state.results = results
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.message = "未能完成操作，请重试。"
            } finally {
                progress = null
            }
        }
    }
    if (clearing) {
        RetainDialog(onDismiss = { clearCitations = null },
            title = if (clearCitations == true) "清除引用摘录？" else "清除全文索引？",
            confirmLabel = "清除", confirmTone = RetainTone.DANGER, confirmEnabled = !busy,
            closeOnConfirm = false, dismissEnabled = !busy, onConfirm = { start() }) {
            Text(if (clearCitations == true) "所有书籍的本机引用摘录将被删除，旧的全文回答将无法核对或跳页。PDF、对话和笔记都会保留。"
                else "将清除本机所有书籍的全文索引。PDF、引用摘录、阅读进度和笔记都会保留。")
        }
        return
    }
    RetainDialog(
        title = "全文搜索", onDismiss = onDismiss, dismissLabel = if (busy) "停止" else "关闭",
        confirmLabel = if (needle.isEmpty()) "建立索引" else "搜索",
        confirmEnabled = !busy && state.books.isNotEmpty() && needle.length != 1,
        onConfirm = { start() }, closeOnConfirm = false, scrollContent = false,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("当前范围 · ${state.books.size} 本", Modifier.weight(1f), color = skin.muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RetainChip("清除索引", false, { clearCitations = false }, enabled = !busy)
            RetainChip("清除引用摘录", false, { clearCitations = true }, enabled = !busy)
        }
        RetainField(state.query, {
            state.query = it.take(200)
            state.message = ""
            state.results = null
        }, placeholder = "搜索正文，至少两个字", modifier = Modifier.fillMaxWidth(), enabled = !busy)
        val message = progress ?: state.message.ifEmpty {
            "在本机搜索原文和译文，首次搜索自动建索引。留空可提前建索引并查看缺页。"
        }
        Text(message, color = skin.muted, fontSize = 13.sp)
        val groups = remember(state.results) {
            state.results.orEmpty().groupBy { it.id }
        }
        if (groups.isNotEmpty()) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = state.scroll,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                var remaining = MAX_LIBRARY_PAGES
                for ((_, matches) in groups) {
                    if (remaining == 0) break
                    item { Text(matches.first().title, fontWeight = FontWeight.SemiBold, color = skin.ink) }
                    for (match in matches) {
                        match.notice?.let { notice ->
                            item { Text("${match.pane.label} · $notice", color = skin.muted, fontSize = 13.sp) }
                        }
                        val hits = match.hits.take(remaining)
                        remaining -= hits.size
                        items(hits) { hit ->
                            Column(Modifier.fillMaxWidth().background(skin.bg).clickable {
                                onOpen(ReaderRequest(match.id, hit.page - 1, match.pane, match.version))
                            }.padding(10.dp)) {
                                Text("${match.pane.label}第 ${hit.page} 页", color = skin.accent, fontWeight = FontWeight.Medium)
                                Text(hit.text, color = skin.ink, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
