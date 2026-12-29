package com.retainpdf.android.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.FavoriteRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class FavoriteAction(val target: FavoriteRow, val deleting: Boolean = false)

internal enum class NoteFilter(val label: String) {
    ALL("全部"), NOTES("有笔记"), IMPORTANT("重要");

    fun matches(row: FavoriteRow, query: String, includeBook: Boolean): Boolean {
        if (this == NOTES && row.note.isBlank() || this == IMPORTANT && !row.important) return false
        val term = query.trim()
        return term.isEmpty() || row.note.contains(term, ignoreCase = true) ||
            row.quoteText.contains(term, ignoreCase = true) ||
            (includeBook && row.bookTitle?.contains(term, ignoreCase = true) == true)
    }
}

@Composable
internal fun FavoritesScreen(
    vm: AppViewModel, documentId: String? = null, onAction: (FavoriteAction) -> Unit, onOpenBook: (FavoriteRow) -> Unit,
) {
    val all by vm.favorites.collectAsState()
    val sidebar = documentId != null
    val favorites = remember(all, documentId) {
        if (sidebar) all.filter { it.documentId == documentId } else all
    }
    var query by remember(documentId) { mutableStateOf("") }
    var filter by remember(documentId) { mutableStateOf(NoteFilter.ALL) }
    val visible = remember(favorites, query, filter) {
        favorites.filter { filter.matches(it, query, includeBook = !sidebar) }
    }
    val skin = LocalRetainColors.current
    val inset = if (sidebar) 14.dp else 24.dp
    if (favorites.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(RetainIcons.Bookmark, if (sidebar) "还没有书签" else "还没有收藏", "阅读时点书签按钮保存摘录和笔记")
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = inset)) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            modifier = Modifier.padding(top = 10.dp).fillMaxWidth(),
            label = { Text(if (sidebar) "搜索本书摘录或笔记" else "搜索书名、摘录或笔记") },
            leadingIcon = { Icon(RetainIcons.Search, null, Modifier.size(18.dp)) },
            trailingIcon = if (query.isEmpty()) null else {
                { IconButton(onClick = { query = "" }) { Icon(RetainIcons.Close, "清除笔记搜索", Modifier.size(16.dp)) } }
            },
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoteFilter.entries.forEach { option ->
                FilterChip(selected = option == filter, onClick = { filter = option }, label = { Text(option.label) })
            }
            Text("${visible.size} 条", color = skin.muted, style = MaterialTheme.typography.labelMedium)
        }
        if (visible.isEmpty()) {
            Text("没有符合条件的收藏", color = skin.muted, modifier = Modifier.padding(vertical = 16.dp))
        }
        key(query, filter) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = if (sidebar) 16.dp else 100.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visible, key = { it.favoriteId }) { row ->
                    Card(onClick = { onOpenBook(row) }, modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = if (sidebar) skin.bg else skin.paper)) {
                        Column(Modifier.padding(start = 14.dp, end = 10.dp, bottom = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!sidebar) Text(row.bookTitle ?: "未命名", modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (row.important) Text("重要", Modifier.padding(end = 8.dp), color = skin.gold,
                                    style = MaterialTheme.typography.labelMedium)
                                Text(row.location, style = MaterialTheme.typography.labelMedium, color = skin.accent)
                                if (sidebar) Spacer(Modifier.weight(1f))
                                IconButton(onClick = { onAction(FavoriteAction(row)) }) {
                                    Icon(RetainIcons.Edit, "编辑笔记", Modifier.size(18.dp), tint = skin.muted)
                                }
                                IconButton(onClick = { onAction(FavoriteAction(row, deleting = true)) }) {
                                    Icon(RetainIcons.Trash, "删除收藏", Modifier.size(18.dp), tint = skin.muted)
                                }
                            }
                            if (row.quoteText.isNotBlank()) Text(row.quoteText,
                                style = MaterialTheme.typography.bodyMedium, color = skin.ink,
                                maxLines = if (sidebar) 4 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                            if (row.note.isNotBlank()) Text(row.note, Modifier.padding(top = 5.dp),
                                style = MaterialTheme.typography.bodySmall, color = skin.muted,
                                maxLines = if (sidebar) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                            if (!sidebar) TextButton(onClick = { onOpenBook(row) }, contentPadding = PaddingValues(0.dp)) {
                                Text("跳转到收藏页")
                            }
                        }
                    }
                }
            }
        }
    }
}

private val FavoriteRow.location get() = "${pane.label}第 ${pageIdx + 1} 页"

@Composable
internal fun FavoriteActionDialog(vm: AppViewModel, action: FavoriteAction, close: () -> Unit) {
    val (row, deleting) = action
    val skin = LocalRetainColors.current
    val scope = rememberCoroutineScope()
    var note by remember(action) { mutableStateOf(row.note) }
    var important by remember(action) { mutableStateOf(row.important) }
    var saving by remember(action) { mutableStateOf(false) }
    var stale by remember(action) { mutableStateOf(false) }
    var error by remember(action) { mutableStateOf<String?>(null) }
    val valid = deleting || ((note != row.note || important != row.important) &&
        (note.isNotBlank() || row.quoteText.isNotBlank()))
    RetainDialog(
        onDismiss = { if (!saving) close() },
        title = if (deleting) "删除这条收藏？" else "编辑笔记",
        confirmLabel = if (deleting) "确认删除" else "保存笔记",
        confirmEnabled = valid && !saving && !stale,
        onConfirm = {
            if (!saving && !stale && valid) {
                saving = true
                error = null
                scope.launch {
                    try {
                        val changed = if (deleting) vm.deleteFavorite(row) else vm.editFavorite(row, note, important)
                        if (changed) close() else stale = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "未能更新收藏，请重试。"
                    } finally {
                        saving = false
                    }
                }
            }
        },
    ) {
        Text("${row.bookTitle.orEmpty()} · ${row.location}", color = skin.accent)
        if (row.quoteText.isNotBlank()) Text(row.quoteText, Modifier.padding(vertical = 8.dp), color = skin.muted)
        if (deleting) {
            if (row.note.isNotBlank()) Text(row.note)
            Text("摘录和笔记将一起移入回收站。开启同步后，其他设备也会删除这条收藏。",
                Modifier.padding(top = 10.dp), color = skin.danger)
        } else {
            OutlinedTextField(value = note, onValueChange = { note = it }, enabled = !saving, readOnly = stale,
                label = { Text("笔记内容") }, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8)
            FilterChip(selected = important, onClick = { important = !important }, enabled = !saving && !stale,
                label = { Text(if (important) "已标为重要" else "标为重要") })
            if (note.isBlank()) Text(if (row.quoteText.isBlank()) "没有摘录时，请保留笔记内容。" else "清空笔记后仍保留摘录。", color = skin.muted)
        }
        if (stale) Text("收藏已更新或删除，请重新打开。" + if (deleting) "" else "可先复制上方草稿。", color = skin.danger)
        error?.let { Text(it, color = skin.danger) }
    }
}
