package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun initialTabs(books: List<BookRow>, current: String): List<BookRow> {
    val active = books.find { it.documentId == current } ?: return emptyList()
    return books.filter { it.documentId != current }.sortedByDescending { it.lastOpenedAt ?: it.addedAt }
        .take(2).reversed() + active
}

internal class ReaderTabs(val tools: InkTools, initial: ReaderRequest) {
    var request by mutableStateOf(initial)
        private set
    var library by mutableStateOf(emptyList<BookRow>())
    var opened by mutableStateOf(emptyList<BookRow>())
    var picking by mutableStateOf(false)
    var immersive by mutableStateOf(false)
    private val histories = mutableMapOf<String, Pair<String?, ReaderInk>>()

    fun ink(vm: AppViewModel, job: String?): ReaderInk {
        val id = request.documentId
        val existing = histories[id]
        if (existing != null && existing.first == job) return existing.second
        return ReaderInk(vm, id, job, tools).also { histories[id] = job to it }
    }

    fun activate(book: BookRow) {
        picking = false
        if (book.documentId == request.documentId) return
        histories[request.documentId]?.second?.clearTemporary()
        if (opened.none { it.documentId == book.documentId }) opened = opened + book
        request = ReaderRequest(book.documentId)
    }

    fun close(book: BookRow) {
        if (opened.size == 1) return
        val index = opened.indexOf(book)
        opened = opened - book
        if (book.documentId == request.documentId) activate(opened[index.coerceAtMost(opened.lastIndex)])
        histories.remove(book.documentId)
    }
}

@Composable
internal fun ReaderWorkspace(vm: AppViewModel, tabs: ReaderTabs, content: @Composable (ReaderRequest) -> Unit) {
    val current = tabs.request
    LaunchedEffect(tabs) {
        if (tabs.opened.isEmpty()) {
            val books = withContext(Dispatchers.IO) { vm.library.books() }
            tabs.library = books
            tabs.opened = initialTabs(books, current.documentId)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (!tabs.immersive) TabStrip(tabs)
            Box(Modifier.weight(1f)) {
                key(current.documentId) { content(current) }
            }
        }
        if (tabs.picking) BookPicker(tabs)
    }
}

@Composable
private fun TabStrip(tabs: ReaderTabs) {
    val state = rememberLazyListState()
    val active = tabs.request.documentId
    val skin = LocalRetainColors.current
    // 资料加载期间保留相同高度。标签可见部分 36dp，整行热区 44dp。
    BoxWithConstraints(Modifier.fillMaxWidth().height(RetainSize.control).background(skin.bg).padding(start = 10.dp, end = 6.dp)) {
        val tabWidth = ((maxWidth - 54.dp) / 3).coerceIn(168.dp, 356.dp)
        val activeIndex = tabs.opened.indexOfFirst { it.documentId == active }
        LaunchedEffect(active, activeIndex, maxWidth) {
            if (activeIndex >= 0) state.scrollToItem(activeIndex)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            LazyRow(Modifier.weight(1f, fill = false), state, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(tabs.opened, key = { it.documentId }) { book ->
                    val selected = book.documentId == active
                    val color = if (selected) skin.accent else skin.muted
                    Box(Modifier.width(tabWidth).fillMaxHeight()) {
                        Box(
                            Modifier.fillMaxWidth().height(36.dp).align(Alignment.Center)
                                .background(if (selected) skin.paper else skin.paper.fade(0.45f),
                                    RoundedCornerShape(12.dp)),
                        )
                        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).fillMaxHeight().selectable(selected, role = Role.Tab) { tabs.activate(book) }
                                .padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(RetainIcons.File, null, Modifier.size(17.dp), tint = color)
                                Spacer(Modifier.width(7.dp))
                                Text(book.title.ifBlank { book.sourceFilename }, color = color, fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (tabs.opened.size > 1) InkIcon(RetainIcons.Close, "关闭标签 ${book.title}", side = RetainSize.control,
                                iconSize = 15.dp, tint = color) { tabs.close(book) }
                        }
                    }
                }
            }
            InkIcon(RetainIcons.Plus, "添加资料", side = RetainSize.control, tint = skin.accent) { tabs.picking = true }
        }
    }
}

@Composable
private fun BookPicker(tabs: ReaderTabs) {
    RetainDialog(onDismiss = { tabs.picking = false }, title = "打开资料", confirmLabel = null,
        onConfirm = {}, scrollContent = false) {
        LazyColumn(Modifier.fillMaxWidth()) {
            items(tabs.library, key = { it.documentId }) { book ->
                Row(Modifier.fillMaxWidth().clickable { tabs.activate(book) }.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(book.title.ifBlank { book.sourceFilename }, Modifier.weight(1f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis, color = LocalRetainColors.current.ink)
                    if (tabs.opened.any { it.documentId == book.documentId }) {
                        Text("已打开", color = InkBlue, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
