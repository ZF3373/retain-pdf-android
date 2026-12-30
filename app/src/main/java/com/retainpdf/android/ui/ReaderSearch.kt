package com.retainpdf.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookPane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal class ReaderSearch {
    var results by mutableStateOf<List<PdfSearchHit>?>(null)
        private set
    var message by mutableStateOf("")
        private set
    var selected by mutableStateOf<Int?>(null)
    private var byPage = emptyMap<Pair<BookPane, Int>, List<PdfSearchHit>>()

    fun page(pane: BookPane, page: Int): PageMatches? {
        val index = selected ?: return null
        val hits = byPage[pane to page] ?: return null
        val current = results?.getOrNull(index)?.takeIf { it.pane == pane && it.page == page && it.boxes.isNotEmpty() }
        return PageMatches(hits, current)
    }

    suspend fun load(query: String, documents: Map<BookPane, BrowseDocument>, mode: ReaderMode) {
        if (query.length < 2 || results != null) return
        delay(250)
        val hits = mutableListOf<PdfSearchHit>()
        val notices = mutableListOf<String>()
        for ((pane, doc) in documents) {
            if (mode != ReaderMode.SIDE_BY_SIDE && mode != ReaderMode.single(pane)) continue
            try {
                val result = doc.holder.searchPdf(pane, query)
                hits += result.hits
                if (!result.hasText) notices.add("${pane.label}没有可提取的文字层，扫描件需先做 OCR。")
                if (result.truncated) notices.add("${pane.label}仅显示前 ${result.hits.size} 处匹配。")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notices.add("无法提取${pane.label}文字，请重新打开文档。")
            }
        }
        message = notices.joinToString("\n")
        byPage = hits.filter { it.boxes.isNotEmpty() }.groupBy { it.pane to it.page }
        results = hits.sortedBy { it.page }
    }
}

@Composable
internal fun SearchResults(
    query: String, onQuery: (String) -> Unit, search: ReaderSearch, browser: PageBrowser, mode: ReaderMode,
    onMatch: (Int) -> Unit,
) {
    val skin = LocalRetainColors.current
    val hits = search.results
    LaunchedEffect(search) { search.load(query.trim(), browser.documents, mode) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        RetainSearchField(query, onQuery, "搜索原文或译文（至少两个字）", Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        if (search.message.isNotEmpty()) Text(search.message, color = skin.muted, fontSize = 12.sp)
        when {
            query.trim().length < 2 -> Text("点搜索结果可在正文中逐处查看。", color = skin.muted, fontSize = 12.sp)
            hits == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), color = skin.accent)
            }
            hits.isEmpty() -> if (search.message.isEmpty()) Text("没有找到匹配内容。", color = skin.muted, fontSize = 12.sp)
            else -> {
                Text("找到 ${hits.size} 处匹配", color = skin.muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = rememberLazyListState(search.selected ?: 0),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(hits) { index, hit ->
                        Card(onClick = { onMatch(index) }, modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = if (index == search.selected) skin.accentWeak else skin.bg)) {
                            Column(Modifier.padding(12.dp)) {
                                Text("${hit.pane.label}第 ${hit.page + 1} 页 · 第 ${index + 1} 处",
                                    fontSize = 12.sp, color = skin.accent, fontWeight = FontWeight.SemiBold)
                                Text(hit.snippet, fontSize = 12.sp, color = skin.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                if (hit.boxes.isEmpty()) Text("缺少文字坐标，仅可跳页", fontSize = 11.sp, color = skin.muted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun JumpControls(search: ReaderSearch, canReturn: Boolean, onReturn: () -> Unit, onMatch: (Int) -> Unit) {
    val selected = search.selected
    if (!canReturn && selected == null) return
    val skin = LocalRetainColors.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        if (canReturn) RetainChip("返回原处", false, onReturn, icon = InkIcons.Undo)
        if (selected != null) {
            val count = search.results.orEmpty().size
            RetainIconButton(RetainIcons.Back, "上一处", { onMatch((selected + count - 1) % count) })
            Text("${selected + 1} / $count 处", fontSize = 13.sp, color = skin.accent, maxLines = 1)
            RetainIconButton(RetainIcons.Forward, "下一处", { onMatch((selected + 1) % count) })
            RetainIconButton(RetainIcons.Close, "关闭搜索标记", { search.selected = null })
        }
    }
}

internal class PageMatches(val hits: List<PdfSearchHit>, val current: PdfSearchHit?) {
    val description = "有 ${hits.size} 处搜索标记" + if (current != null) "，包含当前匹配" else ""
}

@Composable
internal fun SearchOverlay(matches: PageMatches) {
    val accent = LocalRetainColors.current.accent
    Canvas(Modifier.fillMaxSize()) {
        for (hit in matches.hits) for (box in hit.boxes) {
            val area = box.pageBounds(size.width, size.height)
            val active = hit === matches.current
            drawRect(if (active) accent.fade(0.32f) else Color(0x68FFCB3D), area.topLeft, area.size)
            if (active) drawRect(accent, area.topLeft, area.size, style = Stroke(1.dp.toPx()))
        }
    }
}
