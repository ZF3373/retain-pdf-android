package com.retainpdf.android.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookRow
import com.retainpdf.android.data.ConversationRow
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class ReaderMode(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    TRANSLATED("译文", RetainIcons.Translate),
    SIDE_BY_SIDE("对照", RetainIcons.Compare),
    SOURCE("原文", RetainIcons.BookOpen),
}

private enum class ReaderPanel { SIDEBAR, AI }
private enum class ReaderSidebarTab(val label: String) { SEARCH("搜索"), BOOKMARKS("书签"), VISITED("去过") }
private data class PdfSearchHit(val page: Int, val snippet: String)

/**
 * 阅读器 chrome 照搬电脑版 reader-workspace-bar:
 * 顶栏纸面毛玻璃、居中 pill 场景分栏(译文/对照/原文),左返回+书名,右页码+收藏;
 * 页面底色用皮肤 reader-page,双栏中缝细线。
 */
@Composable
fun ReaderScreen(vm: AppViewModel, documentId: String, onBack: () -> Unit) {
    val books by vm.books.collectAsState()
    val book: BookRow? = books.firstOrNull { it.documentId == documentId } ?: remember { vm.library.book(documentId) }
    val skin = LocalRetainColors.current
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<File?>(null) }
    var translated by remember { mutableStateOf<Pair<String, File>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var mode by remember { mutableStateOf(ReaderMode.TRANSLATED) }
    var panel by remember { mutableStateOf<ReaderPanel?>(null) }
    var sidebarTab by remember { mutableStateOf(ReaderSidebarTab.SEARCH) }
    var sidebarQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PdfSearchHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var currentPage by remember { mutableStateOf(0) }
    var visitedPages by remember { mutableStateOf<List<Int>>(emptyList()) }
    var showFavoriteDialog by remember { mutableStateOf(false) }
    val sourceListState = rememberLazyListState()
    val translatedListState = rememberLazyListState()
    var syncing by remember { mutableStateOf(false) }

    LaunchedEffect(documentId) {
        loading = true
        sourceListState.scrollToItem(0)
        translatedListState.scrollToItem(0)
        currentPage = 0
        visitedPages = emptyList()
        panel = null
        source = vm.sourcePdf(documentId)
        translated = vm.translatedPdf(documentId)
        if (translated == null && source != null) mode = ReaderMode.SOURCE
        loading = false
        vm.touchOpened(documentId)
        if (book?.readingStatus == "unread") vm.updateReadingStatus(documentId, "reading")
    }

    val pageCount = maxOf(source?.let { countPages(it) } ?: 0, translated?.second?.let { countPages(it) } ?: 0, 1)
    val searchFile = when (mode) {
        ReaderMode.SOURCE -> source
        ReaderMode.TRANSLATED, ReaderMode.SIDE_BY_SIDE -> translated?.second ?: source
    }

    LaunchedEffect(panel, sidebarTab, sidebarQuery, searchFile) {
        val query = sidebarQuery.trim()
        if (panel != ReaderPanel.SIDEBAR || sidebarTab != ReaderSidebarTab.SEARCH || query.length < 2 || searchFile == null) {
            searchResults = emptyList()
            searching = false
            return@LaunchedEffect
        }
        delay(250)
        searching = true
        searchResults = withContext(Dispatchers.IO) { searchPdf(context, searchFile, query) }
        searching = false
    }

    LaunchedEffect(mode, sourceListState, translatedListState) {
        snapshotFlow {
            when (mode) {
                ReaderMode.SOURCE, ReaderMode.SIDE_BY_SIDE -> sourceListState.firstVisibleItemIndex
                ReaderMode.TRANSLATED -> translatedListState.firstVisibleItemIndex
            }
        }.distinctUntilChanged().collect { page ->
            currentPage = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            visitedPages = (listOf(currentPage) + visitedPages).distinct().take(20)
        }
    }
    LaunchedEffect(sourceListState, mode) {
        snapshotFlow { sourceListState.firstVisibleItemIndex }.distinctUntilChanged().collect { page ->
            if (!syncing && mode == ReaderMode.SIDE_BY_SIDE && translatedListState.firstVisibleItemIndex != page) {
                syncing = true
                translatedListState.scrollToItem(page)
                syncing = false
            }
        }
    }
    LaunchedEffect(translatedListState, mode) {
        snapshotFlow { translatedListState.firstVisibleItemIndex }.distinctUntilChanged().collect { page ->
            if (!syncing && mode == ReaderMode.SIDE_BY_SIDE && sourceListState.firstVisibleItemIndex != page) {
                syncing = true
                sourceListState.scrollToItem(page)
                syncing = false
            }
        }
    }

    fun jumpToPage(page: Int) {
        val target = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        scope.launch {
            when (mode) {
                ReaderMode.SOURCE -> sourceListState.animateScrollToItem(target)
                ReaderMode.TRANSLATED -> translatedListState.animateScrollToItem(target)
                ReaderMode.SIDE_BY_SIDE -> {
                    syncing = true
                    sourceListState.animateScrollToItem(target)
                    translatedListState.animateScrollToItem(target)
                    syncing = false
                }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val panelWidth = if (maxWidth < 600.dp) maxWidth * 0.9f else 360.dp
        Column(Modifier.fillMaxSize().background(skin.bg)) {
            Box(
                Modifier.fillMaxWidth().background(skin.paper.copy(alpha = 0.94f))
                    .border(width = 1.dp, color = skin.line.copy(alpha = 0.6f), shape = androidx.compose.foundation.shape.RoundedCornerShape(0.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ReaderChromeButton(RetainIcons.Back, "返回", onBack)
                    Text(book?.title ?: "阅读", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = skin.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.28f))
                }
                Row(Modifier.align(Alignment.Center).background(skin.selection.copy(alpha = 0.6f), CircleShape).border(1.dp, skin.line.copy(alpha = 0.7f), CircleShape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    ReaderMode.entries.forEach { entry ->
                        val selected = mode == entry
                        val enabled = when (entry) {
                            ReaderMode.TRANSLATED, ReaderMode.SIDE_BY_SIDE -> translated != null
                            ReaderMode.SOURCE -> source != null
                        }
                        val interaction = remember { MutableInteractionSource() }
                        val pressed by interaction.collectIsPressedAsState()
                        Row(
                            Modifier.scale(if (pressed) 0.97f else 1f).clip(CircleShape).background(if (selected) skin.paper else Color.Transparent, CircleShape).then(if (selected) Modifier.border(1.dp, skin.line, CircleShape) else Modifier).clickable(interaction, indication = null, enabled = enabled) { mode = entry; panel = null }.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(entry.icon, null, Modifier.size(14.dp), tint = if (!enabled) skin.muted.copy(alpha = 0.35f) else if (selected) skin.ink else skin.muted)
                            Text(entry.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (!enabled) skin.muted.copy(alpha = 0.35f) else if (selected) skin.ink else skin.muted)
                        }
                    }
                }
                Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${currentPage + 1} / $pageCount", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = skin.muted)
                    ReaderChromeButton(RetainIcons.Search, "打开侧栏") { sidebarTab = ReaderSidebarTab.SEARCH; panel = if (panel == ReaderPanel.SIDEBAR) null else ReaderPanel.SIDEBAR }
                    if (translated != null) ReaderChromeButton(RetainIcons.BookmarkPlus, "收藏本页") { showFavoriteDialog = true }
                    ReaderChromeButton(RetainIcons.Message, "AI 问答") { panel = if (panel == ReaderPanel.AI) null else ReaderPanel.AI }
                }
            }
            if (loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = skin.accent) }
            } else {
                when (mode) {
                    ReaderMode.TRANSLATED -> PdfPane(translated?.second, Modifier.fillMaxSize(), emptyText = "这本书还没有译文。在电脑版翻译后同步过来。", listState = translatedListState)
                    ReaderMode.SOURCE -> PdfPane(source, Modifier.fillMaxSize(), emptyText = "原文文件还没同步到本机", listState = sourceListState)
                    ReaderMode.SIDE_BY_SIDE -> Row(Modifier.fillMaxSize()) {
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            PaneLabel("原文")
                            PdfPane(source, Modifier.fillMaxSize(), emptyText = "原文还没同步到本机", listState = sourceListState)
                        }
                        Box(Modifier.width(1.dp).fillMaxHeight().background(skin.line))
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            PaneLabel("译文")
                            PdfPane(translated?.second, Modifier.fillMaxSize(), emptyText = "译文还没同步到本机", listState = translatedListState)
                        }
                    }
                }
            }
        }
        if (panel != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.18f)).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { panel = null })
            Surface(Modifier.align(if (panel == ReaderPanel.SIDEBAR) Alignment.CenterStart else Alignment.CenterEnd).width(panelWidth).fillMaxHeight().shadow(18.dp), color = skin.paper) {
                when (panel) {
                    ReaderPanel.SIDEBAR -> ReaderSidebar(vm, documentId, currentPage, pageCount, visitedPages, sidebarTab, { sidebarTab = it }, sidebarQuery, { sidebarQuery = it }, searchResults, searching, { panel = null }, ::jumpToPage)
                    ReaderPanel.AI -> AiConversationPane(vm, documentId, book, { panel = null })
                    null -> Unit
                }
            }
        }
    }

    if (showFavoriteDialog && book != null && translated != null) {
        FavoriteDialog(pageIdx = currentPage, onDismiss = { showFavoriteDialog = false }, onConfirm = { quote, translatedQuote -> vm.addFavorite(documentId, currentPage, quote, translatedQuote); showFavoriteDialog = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiConversationPane(vm: AppViewModel, documentId: String, book: BookRow?, onBack: () -> Unit) {
    val conversations by vm.conversations.collectAsState()
    val settings by vm.aiSettings.collectAsState()
    val bookConversations = conversations.filter { it.documentId == documentId }
    var openId by remember(documentId) { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<ConversationRow?>(null) }
    var newDialogOpen by remember { mutableStateOf(false) }
    val current = bookConversations.firstOrNull { it.conversationId == openId }
    if (current != null) {
        ChatPane(vm, current, settings.ready, onBack = { openId = null })
        return
    }
    Box(modifier = Modifier.fillMaxSize()) {
        val skin = LocalRetainColors.current
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(title = { Text("AI 问答", color = skin.ink, maxLines = 1) }, navigationIcon = { IconButton(onClick = onBack) { Icon(RetainIcons.Back, "返回", tint = skin.ink) } }, colors = TopAppBarDefaults.topAppBarColors(containerColor = skin.paper, navigationIconContentColor = skin.ink, titleContentColor = skin.ink))
                if (bookConversations.isEmpty()) {
                    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(if (settings.ready) "还没有这本书的 AI 对话" else "请先在设置中配置 AI 接口", color = skin.muted)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { if (settings.ready) newDialogOpen = true else vm.toast("先到设置 → AI 接口填好 API Key 与模型") }) { Text("新对话") }
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(), contentPadding = PaddingValues(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        items(bookConversations, key = { it.conversationId }) { conversation -> ConversationItem(conversation, onOpen = { openId = conversation.conversationId; vm.loadChat(conversation.conversationId) }, onDelete = { deleteTarget = conversation }) }
                        item { Spacer(Modifier.height(8.dp)); Button(onClick = { if (settings.ready) newDialogOpen = true else vm.toast("先到设置 → AI 接口填好 API Key 与模型") }) { Text("新对话") }; Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
        deleteTarget?.let { target -> DeleteConversationDialog(target, onDismiss = { deleteTarget = null }, onConfirm = { if (openId == target.conversationId) openId = null; vm.deleteConversation(target.conversationId); deleteTarget = null }) }
        if (newDialogOpen) NewConversationDialog(documentId, book?.title ?: "新对话", onDismiss = { newDialogOpen = false }, onConfirm = { title -> vm.newConversation(documentId, title) { id -> openId = id; newDialogOpen = false; vm.loadChat(id) } })
    }
}

@Composable
private fun ReaderSidebar(vm: AppViewModel, documentId: String, currentPage: Int, pageCount: Int, visitedPages: List<Int>, tab: ReaderSidebarTab, onTab: (ReaderSidebarTab) -> Unit, query: String, onQuery: (String) -> Unit, searchResults: List<PdfSearchHit>, searching: Boolean, onClose: () -> Unit, onJumpToPage: (Int) -> Unit) {
    val favorites by vm.favorites.collectAsState()
    val skin = LocalRetainColors.current
    val bookFavorites = favorites.filter { it.documentId == documentId }
    Column(Modifier.fillMaxSize().background(skin.paper)) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("阅读侧栏", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = skin.ink); Text("${currentPage + 1} / $pageCount", fontSize = 11.sp, color = skin.muted) }
            IconButton(onClick = onClose) { Icon(RetainIcons.Close, "收起侧栏", tint = skin.ink) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ReaderSidebarTab.entries.forEach { entry ->
                val selected = tab == entry
                TextButton(onClick = { onTab(entry) }, modifier = Modifier.weight(1f)) { Text(entry.label, color = if (selected) skin.ink else skin.muted, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(skin.line))
        when (tab) {
            ReaderSidebarTab.SEARCH -> Column(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                OutlinedTextField(value = query, onValueChange = onQuery, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("搜索原文或译文") }, placeholder = { Text("输入至少两个字") })
                Spacer(Modifier.height(10.dp))
                when {
                    searching -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), color = skin.accent) }
                    query.trim().length < 2 -> Text("搜索结果会列出页码，点击即可跳转。", color = skin.muted, fontSize = 12.sp)
                    searchResults.isEmpty() -> Text("没有找到匹配内容。", color = skin.muted, fontSize = 12.sp)
                    else -> LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(searchResults, key = { "${it.page}:${it.snippet}" }) { hit -> Card(onClick = { onJumpToPage(hit.page) }, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = skin.bg)) { Column(Modifier.padding(12.dp)) { Text("第 ${hit.page + 1} 页", fontSize = 11.sp, color = skin.accent, fontWeight = FontWeight.SemiBold); Text(hit.snippet, fontSize = 12.sp, color = skin.ink, maxLines = 3, overflow = TextOverflow.Ellipsis) } } }
                    }
                }
            }
            ReaderSidebarTab.BOOKMARKS -> if (bookFavorites.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { EmptyState(RetainIcons.Bookmark, "还没有书签", "在阅读页点书签按钮保存选段") }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(bookFavorites, key = { it.favoriteId }) { favorite -> Card(onClick = { onJumpToPage(favorite.pageIdx) }, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = skin.bg)) { Column(Modifier.padding(12.dp)) { Text("第 ${favorite.pageIdx + 1} 页", fontSize = 11.sp, color = skin.accent, fontWeight = FontWeight.SemiBold); Text(favorite.quoteText, fontSize = 12.sp, color = skin.ink, maxLines = 4, overflow = TextOverflow.Ellipsis); if (favorite.note.isNotBlank()) Text(favorite.note, fontSize = 11.sp, color = skin.muted, maxLines = 2) } } }
                }
            }
            ReaderSidebarTab.VISITED -> if (visitedPages.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { EmptyState(RetainIcons.Clock, "还没有阅读足迹", "翻页后会记录最近访问的页面") }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(visitedPages, key = { it }) { page -> TextButton(onClick = { onJumpToPage(page) }, modifier = Modifier.fillMaxWidth()) { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("第 ${page + 1} 页", color = if (page == currentPage) skin.accent else skin.ink); Spacer(Modifier.weight(1f)); if (page == currentPage) Text("当前", fontSize = 11.sp, color = skin.accent) } } }
                }
            }
        }
    }
}

@Composable
private fun ConversationItem(conversation: ConversationRow, onOpen: () -> Unit, onDelete: () -> Unit) {
    val skin = LocalRetainColors.current
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = skin.paper)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(conversation.title.ifBlank { "未命名对话" }, color = skin.ink); Text(conversation.updatedAt, fontSize = 11.sp, color = skin.muted) }
            IconButton(onClick = onDelete) { Icon(RetainIcons.Trash, "删除", tint = skin.danger) }
        }
    }
}

@Composable
private fun DeleteConversationDialog(row: ConversationRow, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    RetainDialog(onDismiss = onDismiss, title = "删除对话", confirmLabel = "删除", onConfirm = onConfirm) { Text("确定要删除「${row.title}」吗？删除后其他设备也会同步删除。", color = LocalRetainColors.current.danger) }
}

@Composable
private fun NewConversationDialog(documentId: String, title: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(title) }
    RetainDialog(onDismiss = onDismiss, title = "新对话", confirmLabel = "开始", onConfirm = { onConfirm(name) }, confirmEnabled = name.isNotBlank()) { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("对话标题") }, modifier = Modifier.fillMaxWidth()) }
}

private fun searchPdf(context: Context, file: File, query: String): List<PdfSearchHit> = runCatching {
    PDFBoxResourceLoader.init(context)
    val needle = query.trim().lowercase()
    if (needle.length < 2) return@runCatching emptyList()
    PDDocument.load(file).use { document ->
        val stripper = PDFTextStripper()
        buildList {
            for (page in 1..document.numberOfPages) {
                stripper.startPage = page
                stripper.endPage = page
                val text = stripper.getText(document).replace(Regex("\\s+"), " ").trim()
                val at = text.lowercase().indexOf(needle)
                if (at >= 0) {
                    val start = (at - 48).coerceAtLeast(0)
                    val end = (at + needle.length + 96).coerceAtMost(text.length)
                    add(PdfSearchHit(page - 1, text.substring(start, end)))
                }
                if (size >= 200) break
            }
        }
    }
}.getOrDefault(emptyList())

@Composable
private fun ReaderChromeButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier
            .scale(if (pressed) 0.94f else 1f)
            .size(34.dp)
            .clip(CircleShape)
            .border(1.dp, skin.line, CircleShape)
            .background(skin.paper, CircleShape)
            .clickable(interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(16.dp), tint = skin.ink)
    }
}

@Composable
private fun PaneLabel(text: String) {
    val skin = LocalRetainColors.current
    Box(
        Modifier.fillMaxWidth().background(skin.paper.copy(alpha = 0.7f)).padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = skin.muted)
    }
}

@Composable
private fun FavoriteDialog(pageIdx: Int, onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    var quote by remember { mutableStateOf("") }
    var translatedQuote by remember { mutableStateOf("") }
    RetainDialog(
        onDismiss = onDismiss,
        title = "收藏第 ${pageIdx + 1} 页的选段",
        confirmLabel = "收藏",
        onConfirm = { onConfirm(quote, translatedQuote) },
        confirmEnabled = quote.isNotBlank(),
    ) {
        Column {
                OutlinedTextField(
                    value = quote, onValueChange = { quote = it },
                    label = { Text("原文摘录") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = translatedQuote, onValueChange = { translatedQuote = it },
                    label = { Text("备注 / 译文摘录(可选)") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
        }
    }
}

private fun countPages(file: File): Int = try {
    PdfDocumentHolder(file).use { it.pageCount }
} catch (e: Exception) {
    0
}
