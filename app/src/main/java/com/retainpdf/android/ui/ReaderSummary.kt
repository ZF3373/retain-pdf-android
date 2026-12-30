package com.retainpdf.android.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.*

@Composable
internal fun ReaderSummary(
    vm: AppViewModel, documentId: String, title: String, highlights: ReaderHighlights?, pages: ReaderPages,
    onPage: (Int, BookPane) -> Unit, onHighlight: (BookHighlight) -> Unit,
) {
    val skin = LocalRetainColors.current
    val favorites by vm.favorites.collectAsState()
    val entries = remember(documentId, favorites, highlights) {
        readingExcerpts(favorites.filter { it.documentId == documentId }, highlights?.items.orEmpty())
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) vm.exportMarkdown(documentId, uri)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("共 ${entries.size} 条", Modifier.weight(1f), color = skin.muted, fontSize = 13.sp)
            RetainChip(if (vm.exportingMarkdown) "导出中…" else "导出 Markdown", false, {
                try {
                    create.launch(markdownFileName(title))
                } catch (_: ActivityNotFoundException) {
                    vm.toast("设备没有可用的文件选择器")
                }
            }, enabled = entries.isNotEmpty() && highlights != null && !highlights.failed && !vm.exportingMarkdown)
        }
        if (highlights?.failed == true) Text("高亮读取失败，请重新打开文档后导出。", color = skin.danger)
        when {
            highlights == null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally), color = skin.accent)
            entries.isEmpty() -> EmptyState(RetainIcons.Bookmark, "还没有摘录", "本书的书签、笔记和文字高亮会按页列在这里")
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(entries) { index, item ->
                    if (entries.getOrNull(index - 1)?.page != item.page) {
                        Text("第 ${item.page + 1} 页", Modifier.padding(top = 6.dp, bottom = 8.dp),
                            fontSize = 14.sp, color = skin.ink, fontWeight = FontWeight.SemiBold)
                    }
                    val mark = item.highlight
                    val reason = when {
                        mark != null -> mark.unavailableReason(pages)
                        item.page !in 0 until pages.count(ReaderMode.single(item.pane)) -> "本机没有这一页"
                        else -> null
                    }
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(skin.bg)
                        .clickable(enabled = reason == null) {
                            if (mark != null) onHighlight(mark) else onPage(item.page, item.pane)
                        }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${item.pane.label} · ${item.label}" + if (item.important) " · 重要" else "",
                            color = skin.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        if (item.quote.isNotBlank()) Text(item.quote, color = skin.muted, fontSize = 13.sp,
                            maxLines = 4, overflow = TextOverflow.Ellipsis)
                        if (item.note.isNotBlank()) Text(item.note, color = skin.ink, fontSize = 14.sp,
                            maxLines = 5, overflow = TextOverflow.Ellipsis)
                        if (reason != null) Text("仅供查看 · $reason", color = skin.muted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
