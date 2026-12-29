package com.retainpdf.android.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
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
import com.retainpdf.android.data.BookHighlight
import com.retainpdf.android.data.ConversationRow
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.TranslationPdf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class ReaderRequest(val documentId: String, val page: Int? = null, val pane: BookPane? = null)

private enum class ReaderPanel { SIDEBAR, AI }
private enum class ReaderSidebarTab(val label: String) { SEARCH("搜索"), BOOKMARKS("书签"), HIGHLIGHTS("高亮"), VISITED("去过") }

private data class OpenBook(
    val book: BookRow?,
    val source: PdfDocumentHolder?,
    val translated: PdfDocumentHolder?,
    val translation: TranslationPdf?,
    val mode: ReaderMode,
    val position: ReaderPosition,
    val error: String?,
)

@Composable
internal fun ReaderScreen(vm: AppViewModel, request: ReaderRequest, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val preferences = remember { context.getSharedPreferences("reader", Context.MODE_PRIVATE) }
    val tabs = remember(request) { ReaderTabs(InkTools(preferences), request) }
    BackHandler(onBack = onBack)
    ReaderWorkspace(vm, tabs) { current -> ReaderDocument(vm, current, tabs, preferences, onBack) }
}

@Composable
private fun ReaderDocument(
    vm: AppViewModel, request: ReaderRequest, tabs: ReaderTabs,
    preferences: android.content.SharedPreferences, onBack: () -> Unit,
) {
    val id = request.documentId
    val skin = LocalRetainColors.current
    var opened by remember(request) { mutableStateOf<OpenBook?>(null) }

    LaunchedEffect(request) {
        var source: PdfDocumentHolder? = null
        var translated: PdfDocumentHolder? = null
        var error: String? = null
        fun open(file: File?, label: String): PdfDocumentHolder? = try {
            file?.let { PdfDocumentHolder(it) }
        } catch (_: Exception) {
            error = "${label}无法打开，请检查文件是否完整或有密码保护"
            null
        }
        // 即使在打开大文件期间退出，也必须释放已经创建的渲染器。
        try {
            val result = withContext(Dispatchers.IO) {
                val book = vm.library.book(id)
                source = open(book?.let { vm.library.sourcePdf(it) }, "原文")
                val translation = vm.translatedPdf(id)
                translated = open(translation?.file, "译文")
                val pages = ReaderPages(source?.pageCount ?: 0, translated?.pageCount ?: 0)
                val savedMode = preferences.getString("$id.mode", null)
                val preferred = request.pane?.let { ReaderMode.single(it) }
                    ?: ReaderMode.entries.find { it.name == savedMode }
                val mode = pages.available(preferred)
                val initial = if (request.page != null) ReaderPosition(request.page) else ReaderPosition(
                    preferences.getInt("$id.page", 0), preferences.getFloat("$id.fraction", 0f),
                )
                if (request.pane != null && mode != preferred) error = "收藏所在的${request.pane.label}暂不可用，已打开${mode.label}"
                OpenBook(book, source, translated, translation, mode, initial.bounded(pages.count(mode)), error)
            }
            opened = result
            if (result.source != null || result.translated != null) {
                vm.touchOpened(id)
                result.error?.let(vm::toast)
            }
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                source?.close()
                translated?.close()
            }
        }
    }

    val session = opened
    if (session == null || (session.source == null && session.translated == null)) {
        Box(Modifier.fillMaxSize().background(skin.bg).padding(16.dp)) {
            ReaderChromeButton(RetainIcons.Back, "返回", onBack)
            if (session == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = skin.accent)
            } else {
                Text(session.error ?: "本机还没有可读的 PDF，请同步后再打开。", Modifier.align(Alignment.Center), color = skin.muted)
            }
        }
        return
    }
    key(request) {
        val ink = remember(session) { tabs.ink(vm, session.translation?.jobId) }
        ReaderContent(vm, id, session, ink, onBack) { mode, position ->
            preferences.edit().putString("$id.mode", mode.name)
                .putInt("$id.page", position.page).putFloat("$id.fraction", position.fraction).apply()
        }
    }
}

private fun LazyListState.position(): ReaderPosition? {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex } ?: return null
    if (item.size <= 0) return null
    return ReaderPosition(item.index, firstVisibleItemScrollOffset.toFloat() / item.size).bounded(layoutInfo.totalItemsCount)
}

@Composable
private fun ReaderContent(
    vm: AppViewModel,
    documentId: String,
    session: OpenBook,
    ink: ReaderInk,
    onBack: () -> Unit,
    save: (ReaderMode, ReaderPosition) -> Unit,
) {
    val skin = LocalRetainColors.current
    val scope = rememberCoroutineScope()
    val source = session.source
    val translated = session.translated
    val pages = ReaderPages(source?.pageCount ?: 0, translated?.pageCount ?: 0)
    val book = session.book
    val highlights = rememberHighlights(vm, documentId, session.translation, translated)
    var highlightJump by remember { mutableIntStateOf(0) }
    var centerHighlight by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(session.mode) }
    var position by remember { mutableStateOf(session.position) }
    val pageCount = pages.count(mode)
    var panel by remember { mutableStateOf<ReaderPanel?>(null) }
    var conversationId by remember { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<PdfSelection?>(null) }
    var questionPage by remember { mutableStateOf<Pair<BookPane, Int>?>(null) }
    var sidebarTab by remember { mutableStateOf(ReaderSidebarTab.SEARCH) }
    var sidebarQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PdfSearchHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var visitedPages by remember { mutableStateOf(listOf(position.page)) }
    var favoritePage by remember { mutableStateOf<Int?>(null) }
    var favoriteAction by remember { mutableStateOf<FavoriteAction?>(null) }
    var removingHighlight by remember { mutableStateOf<BookHighlight?>(null) }
    var paragraphNote by remember { mutableStateOf<ParagraphTarget?>(null) }
    var writingNote by remember { mutableStateOf(false) }
    var showJump by remember { mutableStateOf(false) }
    val tools = ink.tools
    val media = rememberInkMedia(vm, ink)
    fun finishWriting() {
        media.audio.finish()
        ink.clearTemporary()
        tools.panel = null
        tools.enabled = false
    }
    BackHandler(enabled = ink.enabled) {
        when {
            ink.photo != null || ink.selection != null -> ink.clearTemporary()
            tools.panel != null -> tools.panel = null
            else -> finishWriting()
        }
    }
    BackHandler(enabled = panel != null) { panel = null }
    // DisposableEffect 只创建一次，使用最新值避免快速返回时保存到初始页或初始模式。
    val latestMode by rememberUpdatedState(mode)
    val latestPosition by rememberUpdatedState(position)

    LaunchedEffect(panel, sidebarTab, sidebarQuery, mode) {
        val query = sidebarQuery.trim()
        searchResults = emptyList()
        searchError = null
        searching = panel == ReaderPanel.SIDEBAR && sidebarTab == ReaderSidebarTab.SEARCH && query.length >= 2
        if (!searching) return@LaunchedEffect
        delay(250)
        val results = mutableListOf<PdfSearchHit>()
        for (pane in pages.panes(mode, 0)) {
            val file = if (pane == BookPane.SOURCE) source?.file else translated?.file
            if (file == null) continue
            try {
                results += searchPdf(pane, file, query)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                searchError = "无法提取${pane.label}文字"
            }
        }
        searchResults = results.sortedBy { it.page }
        searching = false
    }

    DisposableEffect(Unit) {
        onDispose { save(latestMode, latestPosition) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val panelWidth = if (maxWidth < 600.dp) maxWidth * 0.9f else 360.dp
        // Reserve the split layout for a landscape tablet. This keeps a phone in
        // its familiar reader layout and gives a portrait tablet the full page.
        val tabletLandscape = maxWidth >= 840.dp && maxWidth > maxHeight
        val aiPanelWidth = if (tabletLandscape) minOf(400.dp, maxWidth * 0.40f) else panelWidth
        // On a landscape tablet keep the document and AI conversation visible at
        // the same time. On other window sizes the conversation remains a pane,
        // but it never dims the document with a modal black scrim.
        val splitAiPanel = panel == ReaderPanel.AI && tabletLandscape
        val compact = (if (splitAiPanel) maxWidth - aiPanelWidth else maxWidth) < 750.dp
        // 初始页由 LazyListState 构造器设置。没有挂载列表时调用 scrollToItem 会一直等待布局。
        val listState = remember(mode, maxWidth, splitAiPanel, ink.enabled, highlightJump) { LazyListState(position.page) }
        val initial = remember(listState) { position }
        var pendingPanes by remember(listState) {
            mutableStateOf(if (initial.fraction > 0f) pages.panes(mode, initial.page) else emptyList())
        }
        LaunchedEffect(listState) {
            val center = centerHighlight
            centerHighlight = false
            if (initial.fraction > 0f) {
                // 占位图沿用首页比例。等目标行的各栏实际排版后再换算偏移，用户先翻页则取消恢复。
                val height = snapshotFlow {
                    when {
                        listState.isScrollInProgress || listState.firstVisibleItemIndex != initial.page -> 0
                        pendingPanes.isNotEmpty() -> null
                        else -> listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == initial.page }?.size
                    }
                }.filterNotNull().first()
                pendingPanes = emptyList()
                if (height > 0) {
                    val inset = if (center) listState.layoutInfo.viewportSize.height / 2 else 0
                    listState.scrollToItem(initial.page, (initial.offset(height) - inset).coerceAtLeast(0))
                }
            }
            snapshotFlow { if (listState.isScrollInProgress) null else listState.position() }.collect { current ->
                if (current != null) {
                    position = current
                    save(mode, current)
                }
            }
        }
        var currentPage by remember(listState) { mutableIntStateOf(position.page) }
        LaunchedEffect(listState) {
            snapshotFlow { listState.firstVisibleItemIndex }.collect { page ->
                currentPage = page.coerceIn(0, pageCount - 1)
                visitedPages = (listOf(currentPage) + visitedPages).distinct().take(20)
            }
        }
        fun changeMode(next: ReaderMode, target: ReaderPosition) {
            ink.clearTemporary()
            selecting = false
            position = target.bounded(pages.count(next))
            mode = next
            if (!splitAiPanel) panel = null
        }
        fun jumpToPage(page: Int, pane: BookPane? = null) {
            val preferred = pane?.let { ReaderMode.single(it) }
            val next = if (preferred == null || mode == ReaderMode.SIDE_BY_SIDE) mode else pages.available(preferred)
            if (pane != null && pane !in pages.panes(next, page)) {
                vm.toast("本机没有${pane.label}第 ${page + 1} 页")
                return
            }
            if (!splitAiPanel) panel = null
            if (next != mode) changeMode(next, ReaderPosition(page))
            else scope.launch { listState.scrollToItem(page.coerceIn(0, pageCount - 1)) }
        }
        fun jumpToHighlight(mark: BookHighlight) {
            val first = mark.rects.minByOrNull { it.y } ?: return
            val next = if (mode == ReaderMode.SIDE_BY_SIDE) mode else ReaderMode.single(mark.pane)
            // 与恢复页位一样等真实行高。重复定位同一页时也要清除上一次缩放和临时对照。
            centerHighlight = true
            highlightJump++
            changeMode(next, ReaderPosition(mark.page, first.y + first.h / 2))
        }

        val modeButtons: @Composable () -> Unit = {
            ReaderModes(mode, pages) { next ->
                if (mode != next) changeMode(next, listState.position() ?: position)
            }
        }
        val askButton: @Composable () -> Unit = {
            Row(Modifier.clip(CircleShape).background(skin.accentWeak).clickable { selecting = true }
                .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(RetainIcons.ScanText, null, Modifier.size(16.dp), tint = skin.accent)
                Text("框选提问", color = skin.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        val aiPane: @Composable () -> Unit = {
            AiConversationPane(vm, documentId, book, conversationId, { conversationId = it },
                onAskPages = {
                    val available = pages.panes(mode, currentPage)
                    val pane = if (BookPane.SOURCE in available) BookPane.SOURCE else BookPane.TRANSLATED
                    questionPage = pane to currentPage
                },
                onJump = ::jumpToPage, onBack = { panel = null })
        }
        val lastVisible by remember(listState) {
            derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
        }
        val sheet = if (ink.enabled) ink.target(currentPage, mode, currentPage..(lastVisible ?: currentPage)) else null
        Row(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .then(if (splitAiPanel) Modifier.weight(1f) else Modifier.fillMaxWidth())
                    .fillMaxHeight()
                    .background(skin.bg),
            ) {
                if (ink.enabled) {
                    InkHeader(ink, sheet, media, currentPage, pageCount, { showJump = true }, ::finishWriting, onBack, modeButtons)
                } else Column(Modifier.fillMaxWidth().background(skin.paper).padding(horizontal = if (compact) 6.dp else 16.dp, vertical = 6.dp)) {
                    if (selecting) Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(RetainIcons.ScanText, null, Modifier.size(20.dp), tint = skin.accent)
                        Text("拖动框选段落、公式或图表", Modifier.weight(1f).padding(start = 8.dp), fontSize = 14.sp, color = skin.ink)
                        TextButton(onClick = { selecting = false }) { Text("取消框选") }
                    } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ReaderChromeButton(RetainIcons.Back, "返回", onBack)
                        Text(
                            book?.title ?: "阅读", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = skin.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        if (!compact) {
                            modeButtons()
                            Spacer(Modifier.weight(0.3f))
                        }
                        TextButton(onClick = { showJump = true }) {
                            Text("${currentPage + 1} / $pageCount", fontSize = 13.sp, color = skin.ink)
                        }
                        ReaderChromeButton(RetainIcons.Search, "打开侧栏") {
                            sidebarTab = ReaderSidebarTab.SEARCH
                            panel = ReaderPanel.SIDEBAR
                        }
                        ReaderChromeButton(RetainIcons.BookmarkPlus, "收藏本页") { favoritePage = currentPage }
                        ReaderChromeButton(RetainIcons.Edit, "手写批注") {
                            tools.enabled = true
                            tools.action = InkAction.DRAW
                            tools.panel = InkPanel.BRUSH
                        }
                        if (!compact) askButton()
                        ReaderChromeButton(RetainIcons.Message, "AI 问答") { panel = ReaderPanel.AI }
                    }
                    if (compact) Row(Modifier.align(Alignment.CenterHorizontally).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        modeButtons()
                        if (!selecting) askButton()
                    }
                }
                if (mode == ReaderMode.SIDE_BY_SIDE) {
                    Box(Modifier.fillMaxWidth().background(skin.paper.copy(alpha = 0.7f))) {
                        Row {
                            Box(Modifier.weight(1f)) { PaneLabel("原文") }
                            Box(Modifier.weight(1f)) { PaneLabel("译文") }
                        }
                        if (!ink.enabled && !selecting) Text(
                            if (pages.panes(mode, currentPage).size == 2) "点按段落对照" else "本页无对照",
                            Modifier.align(Alignment.Center), color = skin.muted, fontSize = 10.sp,
                        )
                    }
                }
                Box(Modifier.fillMaxSize().background(if (ink.enabled) InkCanvasColor else skin.bg)) {
                    PdfPages(
                        source.takeIf { mode != ReaderMode.TRANSLATED },
                        translated.takeIf { mode != ReaderMode.SOURCE },
                        listState,
                        ink,
                        highlights,
                        highlightJump,
                        selecting,
                        { selection = it },
                        { target, action ->
                            when (action) {
                                ParagraphAction.HIGHLIGHT -> vm.addSourceHighlight(documentId, target.page,
                                    target.pair.source.excerpt, target.pair.source.lines.map { it.box })
                                ParagraphAction.ASK -> selection = PdfSelection(
                                    target.pane, target.page, target.pair[target.pane].box, target.excerpt,
                                )
                                ParagraphAction.FAVORITE, ParagraphAction.NOTE -> {
                                    paragraphNote = target
                                    writingNote = action == ParagraphAction.NOTE
                                }
                            }
                        },
                        Modifier.fillMaxSize().padding(end = if (ink.enabled) 60.dp else 0.dp),
                        onPageReady = if (pendingPanes.isEmpty()) null else { pane, page ->
                            if (page == initial.page) pendingPanes = pendingPanes - pane
                        },
                    )
                    if (ink.enabled) {
                        InkToolbar(ink, sheet, media, vm::toast,
                            onSearch = { panel = ReaderPanel.SIDEBAR },
                            onBookmark = { favoritePage = currentPage },
                            onChat = { panel = ReaderPanel.AI },
                            onSelection = { selection = it },
                            onJump = { showJump = true }, modes = modeButtons)
                    }
                }
            }
            if (splitAiPanel) {
                Surface(
                    Modifier.width(aiPanelWidth).fillMaxHeight().shadow(18.dp),
                    color = skin.paper,
                ) {
                    aiPane()
                }
            }
        }
        if (panel != null && !splitAiPanel) {
            // The AI pane is intentionally non-modal so the document stays at
            // its normal brightness and remains usable beside the conversation.
            if (panel == ReaderPanel.SIDEBAR) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.18f)).clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                ) { panel = null })
            }
            Surface(
                Modifier.align(if (panel == ReaderPanel.SIDEBAR) Alignment.CenterStart else Alignment.CenterEnd)
                    .width(panelWidth).fillMaxHeight().shadow(18.dp), color = skin.paper,
            ) {
                when (panel) {
                    ReaderPanel.SIDEBAR -> ReaderSidebar(
                        vm, documentId, currentPage, pageCount, visitedPages.filter { it < pageCount }, sidebarTab,
                        { sidebarTab = it }, sidebarQuery, { sidebarQuery = it }, searchResults, searching, searchError,
                        { panel = null }, ::jumpToPage, highlights, pages, ::jumpToHighlight, { removingHighlight = it },
                        { favoriteAction = it },
                    )
                    ReaderPanel.AI -> aiPane()
                    null -> Unit
                }
            }
        }
        favoriteAction?.let { FavoriteActionDialog(vm, it) { favoriteAction = null } }
        removingHighlight?.let { mark ->
            RetainDialog(onDismiss = { removingHighlight = null }, title = "移除原文第 ${mark.page + 1} 页的高亮？",
                confirmLabel = "移除高亮", onConfirm = {
                    vm.removeSourceHighlight(documentId, mark)
                    removingHighlight = null
                }) {
                Text(mark.quote, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text("开启同步后，其他设备也会移除这条高亮。", color = skin.danger)
            }
        }
        if (showJump) {
            var input by remember { mutableStateOf("") }
            val target = input.toIntOrNull()?.takeIf { it in 1..pageCount }
            RetainDialog(
                onDismiss = { showJump = false }, title = "跳转到指定页", confirmLabel = "跳转",
                confirmEnabled = target != null,
                onConfirm = { if (target != null) { showJump = false; jumpToPage(target - 1) } },
            ) {
                OutlinedTextField(
                    value = input, onValueChange = { input = it.filter(Char::isDigit).take(9) },
                    singleLine = true, label = { Text("页码（1–$pageCount）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = input.isNotEmpty() && target == null,
                )
            }
        }
        favoritePage?.let { page ->
            FavoriteDialog(page, pages.panes(mode, page), onDismiss = { favoritePage = null }) { pane, quote, note ->
                vm.addFavorite(documentId, page, pane, quote, note)
                favoritePage = null
            }
        }
        paragraphNote?.let { target ->
            FavoriteDialog(target.page, listOf(target.pane), onDismiss = { paragraphNote = null },
                initialQuote = target.excerpt, writingNote = writingNote) { pane, quote, note ->
                vm.addFavorite(documentId, target.page, pane, quote, note)
                paragraphNote = null
            }
        }
        // 进入框选时再注册，优先于横屏右侧已打开的对话处理返回。
        if (selecting) BackHandler { selecting = false }
        questionPage?.let { (pane, page) ->
            PageQuestionDialog(vm, documentId, book, source, translated, pane, page,
                onDismiss = { questionPage = null }) { id ->
                questionPage = null
                conversationId = id
                ink.clearTemporary()
            }
        }
        selection?.let { selected ->
            val pdf = if (selected.pane == BookPane.SOURCE) source else translated
            if (pdf != null) key(selected) {
                SelectionDialog(vm, documentId, book, pdf, selected, onDismiss = {
                    selection = null
                    selecting = false
                }) { id ->
                    selection = null
                    selecting = false
                    ink.clearTemporary()
                    conversationId = id
                    panel = ReaderPanel.AI
                }
            }
        }
    }
}

@Composable
private fun ReaderModes(mode: ReaderMode, pages: ReaderPages, onSelect: (ReaderMode) -> Unit) {
    val skin = LocalRetainColors.current
    Row(
        Modifier.background(skin.selection.copy(alpha = 0.6f), CircleShape)
            .border(1.dp, skin.line, CircleShape).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ReaderMode.entries.forEach { entry ->
            val selected = mode == entry
            val enabled = pages.count(entry) > 0
            val icon = when (entry) {
                ReaderMode.TRANSLATED -> RetainIcons.Translate
                ReaderMode.SIDE_BY_SIDE -> RetainIcons.Compare
                ReaderMode.SOURCE -> RetainIcons.BookOpen
            }
            val tint = if (!enabled) skin.muted.copy(alpha = 0.35f) else if (selected) skin.ink else skin.muted
            Row(
                Modifier.clip(CircleShape).background(if (selected) skin.paper else Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(entry) }.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(icon, null, Modifier.size(14.dp), tint = tint)
                Text(entry.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = tint)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiConversationPane(
    vm: AppViewModel, documentId: String, book: BookRow?, openId: String?,
    onOpen: (String?) -> Unit, onAskPages: () -> Unit, onJump: (Int, BookPane) -> Unit, onBack: () -> Unit,
) {
    val conversations by vm.conversations.collectAsState()
    val settings by vm.aiSettings.collectAsState()
    val bookConversations = conversations.filter { it.documentId == documentId }
    var deleteTarget by remember { mutableStateOf<ConversationRow?>(null) }
    var newDialogOpen by remember { mutableStateOf(false) }
    val current = bookConversations.firstOrNull { it.conversationId == openId }
    if (current != null) {
        ChatPane(vm, current, settings.ready, onBack = { onOpen(null) },
            onAskPages = onAskPages.takeIf { current.status == "open" }, onJump = onJump)
        return
    }
    Box(modifier = Modifier.fillMaxSize()) {
        val skin = LocalRetainColors.current
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(title = { Text("AI 问答", color = skin.ink, maxLines = 1) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(RetainIcons.Back, "返回", tint = skin.ink) } },
                    actions = { TextButton(onClick = onAskPages) { Text("指定页提问") } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = skin.paper,
                        navigationIconContentColor = skin.ink, titleContentColor = skin.ink))
                if (bookConversations.isEmpty()) {
                    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(if (settings.ready) "还没有这本书的 AI 对话" else "请先在设置中配置 AI 接口", color = skin.muted)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { if (settings.ready) newDialogOpen = true else vm.toast("先到设置 → AI 接口填好 API Key 与模型") }) { Text("新对话") }
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(), contentPadding = PaddingValues(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        items(bookConversations, key = { it.conversationId }) { conversation -> ConversationCard(conversation, onClick = { onOpen(conversation.conversationId) }, onDelete = { deleteTarget = conversation }) }
                        item { Spacer(Modifier.height(8.dp)); Button(onClick = { if (settings.ready) newDialogOpen = true else vm.toast("先到设置 → AI 接口填好 API Key 与模型") }) { Text("新对话") }; Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
        deleteTarget?.let { target -> DeleteConversationDialog(target, onDismiss = { deleteTarget = null }, onConfirm = { if (openId == target.conversationId) onOpen(null); vm.deleteConversation(target.conversationId); deleteTarget = null }) }
        if (newDialogOpen) NewConversationDialog(book?.title ?: "新对话", onDismiss = { newDialogOpen = false }, onConfirm = { title -> vm.newConversation(documentId, title) { id -> onOpen(id); newDialogOpen = false } })
    }
}

@Composable
private fun ReaderSidebar(
    vm: AppViewModel, documentId: String, currentPage: Int, pageCount: Int, visitedPages: List<Int>,
    tab: ReaderSidebarTab, onTab: (ReaderSidebarTab) -> Unit, query: String, onQuery: (String) -> Unit,
    searchResults: List<PdfSearchHit>, searching: Boolean, searchError: String?, onClose: () -> Unit,
    onJumpToPage: (Int, BookPane?) -> Unit, highlights: ReaderHighlights?, pages: ReaderPages,
    onJumpToHighlight: (BookHighlight) -> Unit, onRemoveHighlight: (BookHighlight) -> Unit,
    onFavoriteAction: (FavoriteAction) -> Unit,
) {
    val skin = LocalRetainColors.current
    Column(Modifier.fillMaxSize().background(skin.paper)) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("阅读侧栏", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = skin.ink); Text("${currentPage + 1} / $pageCount", fontSize = 11.sp, color = skin.muted) }
            IconButton(onClick = onClose) { Icon(RetainIcons.Close, "收起侧栏", tint = skin.ink) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ReaderSidebarTab.entries.forEach { entry ->
                val selected = tab == entry
                TextButton(onClick = { onTab(entry) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 2.dp)) {
                    Text(entry.label, color = if (selected) skin.ink else skin.muted, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(skin.line))
        when (tab) {
            ReaderSidebarTab.HIGHLIGHTS -> HighlightList(highlights, pages, onJumpToHighlight, onRemoveHighlight)
            ReaderSidebarTab.SEARCH -> Column(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                OutlinedTextField(value = query, onValueChange = onQuery, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("搜索原文或译文") }, placeholder = { Text("输入至少两个字") })
                Spacer(Modifier.height(10.dp))
                when {
                    searching -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), color = skin.accent) }
                    query.trim().length < 2 -> Text("搜索结果会列出页码，点击即可跳转。", color = skin.muted, fontSize = 12.sp)
                    searchResults.isEmpty() -> Text(searchError ?: "没有找到匹配内容。", color = skin.muted, fontSize = 12.sp)
                    else -> LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(searchResults, key = { "${it.pane}:${it.page}" }) { hit -> Card(onClick = { onJumpToPage(hit.page, hit.pane) }, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = skin.bg)) { Column(Modifier.padding(12.dp)) { Text("${hit.pane.label}第 ${hit.page + 1} 页", fontSize = 11.sp, color = skin.accent, fontWeight = FontWeight.SemiBold); Text(hit.snippet, fontSize = 12.sp, color = skin.ink, maxLines = 3, overflow = TextOverflow.Ellipsis) } } }
                    }
                }
            }
            ReaderSidebarTab.BOOKMARKS -> FavoritesScreen(vm, documentId, onFavoriteAction) {
                onJumpToPage(it.pageIdx, it.pane)
            }
            ReaderSidebarTab.VISITED -> if (visitedPages.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { EmptyState(RetainIcons.Clock, "还没有阅读足迹", "翻页后会记录最近访问的页面") }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(visitedPages, key = { it }) { page -> TextButton(onClick = { onJumpToPage(page, null) }, modifier = Modifier.fillMaxWidth()) { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("第 ${page + 1} 页", color = if (page == currentPage) skin.accent else skin.ink); Spacer(Modifier.weight(1f)); if (page == currentPage) Text("当前", fontSize = 11.sp, color = skin.accent) } } }
                }
            }
        }
    }
}

@Composable
private fun DeleteConversationDialog(row: ConversationRow, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    RetainDialog(onDismiss = onDismiss, title = "删除对话", confirmLabel = "删除", onConfirm = onConfirm) { Text("确定要删除「${row.title}」吗？删除后其他设备也会同步删除。", color = LocalRetainColors.current.danger) }
}

@Composable
private fun NewConversationDialog(title: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(title) }
    RetainDialog(onDismiss = onDismiss, title = "新对话", confirmLabel = "开始", onConfirm = { onConfirm(name) }, confirmEnabled = name.isNotBlank()) { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("对话标题") }, modifier = Modifier.fillMaxWidth()) }
}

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
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = skin.muted)
    }
}

@Composable
private fun FavoriteDialog(
    pageIdx: Int,
    panes: List<BookPane>,
    onDismiss: () -> Unit,
    initialQuote: String = "",
    writingNote: Boolean = false,
    onConfirm: (BookPane, String, String) -> Unit,
) {
    var pane by remember { mutableStateOf(panes.first()) }
    var quote by remember { mutableStateOf(initialQuote) }
    var note by remember { mutableStateOf("") }
    RetainDialog(
        onDismiss = onDismiss,
        title = if (writingNote) "第 ${pageIdx + 1} 页笔记" else "收藏第 ${pageIdx + 1} 页的选段",
        confirmLabel = if (writingNote) "保存笔记" else "收藏",
        onConfirm = { onConfirm(pane, quote.trim(), note.trim()) },
        confirmEnabled = quote.isNotBlank() && (!writingNote || note.isNotBlank()),
    ) {
        if (panes.size > 1) {
            Row {
                panes.forEach { option ->
                    TextButton(onClick = { pane = option }) {
                        Text(if (option == pane) "✓ ${option.label}" else option.label)
                    }
                }
            }
        }
        OutlinedTextField(
            value = quote, onValueChange = { quote = it },
            label = { Text("${pane.label}摘录") }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = note, onValueChange = { note = it },
            label = { Text(if (writingNote) "笔记内容" else "备注（可选）") },
            modifier = Modifier.fillMaxWidth(), minLines = if (writingNote) 4 else 2, maxLines = 8,
        )
    }
}
