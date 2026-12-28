package com.retainpdf.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookHighlight
import com.retainpdf.android.data.BookHighlights
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.TranslationPdf
import com.retainpdf.android.data.TranslationIssue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ReaderHighlights(val items: List<BookHighlight>, val failed: Boolean = false) {
    private val byPage = items.filter { it.rects.isNotEmpty() }.groupBy { it.pane to it.page }
    fun page(pane: BookPane, index: Int) = byPage[pane to index].orEmpty()
}

@Composable
internal fun rememberHighlights(
    vm: AppViewModel, id: String, translation: TranslationPdf?, renderer: PdfDocumentHolder?,
): ReaderHighlights? {
    val sync by vm.sync.status.collectAsState()
    val revision by vm.highlightRevision.collectAsState()
    var highlights by remember(id, translation, renderer) { mutableStateOf<ReaderHighlights?>(null) }
    LaunchedEffect(id, translation, renderer, revision, sync.lastRun?.optString("finished_at")) {
        highlights = try {
            withContext(Dispatchers.IO) {
                val opened = when {
                    translation == null || renderer == null -> null
                    renderer.file != translation.file || !renderer.matchesDiskFile() ->
                        translation.copy(issue = TranslationIssue.FILE_CHANGED)
                    else -> translation
                }
                ReaderHighlights(vm.db.use { BookHighlights(it).list(id, vm.db.dataRoot, opened) })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ReaderHighlights(emptyList(), failed = true)
        }
    }
    return highlights
}

@Composable
internal fun HighlightOverlay(items: List<BookHighlight>) {
    if (items.isEmpty()) return
    Canvas(Modifier.fillMaxSize()) {
        for (item in items) for (rect in item.rects) {
            drawRect(Color(0x70FFDF36), Offset(rect.x * size.width, rect.y * size.height),
                Size(rect.w * size.width, rect.h * size.height))
        }
    }
}

@Composable
internal fun HighlightList(
    highlights: ReaderHighlights?, pages: ReaderPages, onJump: (BookHighlight) -> Unit, onRemove: (BookHighlight) -> Unit,
) {
    val skin = LocalRetainColors.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            highlights == null -> CircularProgressIndicator(color = skin.accent)
            highlights.failed -> Text("高亮读取失败，请重新打开文档", color = skin.danger)
            highlights.items.isEmpty() -> EmptyState(InkIcons.Highlight, "还没有高亮", "在原文长按拖选文字，再点「高亮原文」")
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(highlights.items, key = { it.id }) { item ->
                    val reason = when {
                        item.page !in 0 until pages.count(ReaderMode.single(item.pane)) -> "本机没有这一页"
                        item.translationIssue == TranslationIssue.PREVIOUS_PDF -> "当前打开的是上一版译文"
                        item.translationIssue == TranslationIssue.FILE_CHANGED -> "译文文件已变化，请重新打开文档"
                        item.unknownVersion -> "译文版本无法确认"
                        item.rects.isEmpty() -> "缺少有效坐标"
                        else -> null
                    }
                    Card(onClick = { onJump(item) }, enabled = reason == null, modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = skin.bg, disabledContainerColor = skin.bg)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(12.dp)) {
                                Text("${item.pane.label}第 ${item.page + 1} 页", color = skin.accent,
                                    fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                Text(item.quote.ifBlank { "黄色高亮" }, color = skin.ink,
                                    fontSize = 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                if (reason != null) Text("仅供查看 · $reason", color = skin.muted, fontSize = 12.sp)
                            }
                            if (item.removable) IconButton(onClick = { onRemove(item) }) {
                                Icon(RetainIcons.Trash, "移除平板高亮", Modifier.size(18.dp), tint = skin.muted)
                            }
                        }
                    }
                }
            }
        }
    }
}
