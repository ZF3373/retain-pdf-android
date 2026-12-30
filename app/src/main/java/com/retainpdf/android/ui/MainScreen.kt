package com.retainpdf.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.R
import com.retainpdf.android.data.BookRow

private enum class Tab(val key: String, val label: String) {
    LIBRARY("library", "图书馆"),
    COLLECTIONS("categories", "合集"),
    FAVORITES("favorites", "收藏"),
    GLOSSARIES("glossaries", "术语表"),
    CONVERSATIONS("ask", "AI 问答"),
    SYNC("sync", "书库同步"),
    SETTINGS("settings", "设置"),
}

/**
 * 主页布局沿用电脑版 AppTopBar + AppBottomBar 的结构:
 * 顶栏只放品牌和主分栏,添加/搜索/同步/设置收进底部一条浮动栏,
 * 高频操作都在拇指或食指自然可达的屏幕下缘和上缘。
 */
@Composable
fun MainScreen(vm: AppViewModel) {
    var tab by remember { mutableStateOf(Tab.LIBRARY) }
    var readerBook by remember { mutableStateOf<ReaderRequest?>(null) }
    var search by remember(vm) { mutableStateOf(vm.searchQuery.orEmpty()) }
    var textSearch by remember { mutableStateOf<LibraryTextSearch?>(null) }
    var renameTarget by remember { mutableStateOf<BookRow?>(null) }
    var deleteTarget by remember { mutableStateOf<BookRow?>(null) }
    var membershipTarget by remember { mutableStateOf<BookRow?>(null) }
    var backupTarget by remember { mutableStateOf<BackupScope?>(null) }
    var showGitHub by remember { mutableStateOf(false) }
    var modelPicker by remember { mutableStateOf<ModelPickerRequest?>(null) }
    var favoriteAction by remember { mutableStateOf<FavoriteAction?>(null) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val snackbar = remember { SnackbarHostState() }
    val toast by vm.toast.collectAsState()
    val localImport by vm.localImport.collectAsState()
    val importing = localImport as? LocalImport.Running
    // 批量导入期间仍可浏览书库。其它弹窗关闭后再展示结果，避免遮住正在编辑的内容。
    val report = (localImport as? LocalImport.Complete)?.takeIf {
        renameTarget == null && deleteTarget == null && membershipTarget == null &&
            backupTarget == null && modelPicker == null && favoriteAction == null && !showGitHub && textSearch == null
    }
    val syncStatus by vm.sync.status.collectAsState()
    val skin = LocalRetainColors.current

    LaunchedEffect(toast) {
        toast?.let {
            snackbar.showSnackbar(it)
            vm.clearToast()
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), vm::importPdfs)
    val openPicker: () -> Unit = {
        if (localImport == null) pdfPicker.launch(arrayOf("application/pdf"))
    }

    val currentReader = readerBook
    if (currentReader != null) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ReaderScreen(vm, currentReader, onBack = { readerBook = null; vm.reload() })
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
        return
    }

    val background = if (modelPicker == null && backupTarget == null && !showGitHub && report == null && textSearch == null) Modifier else {
        Modifier.clearAndSetSemantics { }.focusProperties { canFocus = false }
    }
    // 把浮动栏交给列表绘制。进入聊天时不占输入区，弹窗也能盖住整条浮动栏。
    val dock: @Composable BoxScope.() -> Unit = {
        Row(
            Modifier.align(Alignment.BottomCenter)
                .imePadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 16.dp)
                .shadow(20.dp, CircleShape, ambientColor = skin.ink.copy(alpha = 0.10f), spotColor = skin.ink.copy(alpha = 0.10f))
                .background(skin.paper.copy(alpha = 0.97f), CircleShape)
                .border(1.dp, skin.line.copy(alpha = 0.9f), CircleShape)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (importing != null) {
                Column(Modifier.padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = skin.accent)
                    Text("${importing.current} / ${importing.total}", color = skin.accent, fontSize = 11.sp)
                }
            } else {
                RetainDockButton(RetainIcons.Plus, "添加 PDF", onClick = openPicker, primary = true)
            }
            if (tab == Tab.LIBRARY) {
                RetainSearchField(
                    value = search,
                    onValueChange = {
                        search = it
                        vm.updateSearch(it)
                    },
                    placeholder = "搜索书籍、任务或日期",
                    modifier = Modifier.weight(1f, fill = false).widthIn(max = 460.dp),
                    onClear = {
                        search = ""
                        vm.updateSearch("")
                    },
                )
            }
            RetainDockButton(
                RetainIcons.CloudSync, "同步",
                onClick = { tab = Tab.SYNC },
                badge = if (syncStatus.pendingTotal > 0) syncStatus.pendingTotal.toString() else null,
                busy = syncStatus.running,
                selected = tab == Tab.SYNC,
            )
            RetainDockButton(
                RetainIcons.Settings, "设置",
                onClick = { tab = Tab.SETTINGS },
                selected = tab == Tab.SETTINGS,
            )
        }
    }
    Box(Modifier.fillMaxSize().background(skin.bg)) {
        Column(background.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            MainHeader(tab) { tab = it }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                val width = if (tab == Tab.LIBRARY) Modifier else Modifier.widthIn(max = 880.dp)
                Box(width.fillMaxSize()) {
                    when (tab) {
                        Tab.LIBRARY -> {
                            LibraryScreen(
                                vm,
                                onOpenBook = { readerBook = ReaderRequest(it) },
                                onEditTitle = { renameTarget = it },
                                onDeleteBook = { deleteTarget = it },
                                onManageCollections = { membershipTarget = it },
                                onBackup = { backupTarget = BackupScope(it.documentId, it.title) },
                                onSearchText = { textSearch = LibraryTextSearch(it) },
                                onImport = openPicker.takeIf { importing == null },
                            )
                            Box(
                                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(130.dp)
                                    .background(Brush.verticalGradient(listOf(Color.Transparent, skin.bg.fade(0.9f), skin.bg))),
                            )
                            dock()
                        }
                        Tab.COLLECTIONS -> CollectionsScreen(vm, dock) { collectionId ->
                            vm.updateCollectionFilter(collectionId)
                            tab = Tab.LIBRARY
                        }
                        Tab.FAVORITES -> {
                            FavoritesScreen(vm, onAction = { favoriteAction = it },
                                onOpenBook = { readerBook = ReaderRequest(it.documentId, it.pageIdx, it.pane) })
                            dock()
                        }
                        Tab.GLOSSARIES -> GlossariesScreen(vm, dock)
                        Tab.CONVERSATIONS -> ConversationsScreen(vm, dock) { readerBook = it }
                        Tab.SETTINGS, Tab.SYNC -> {
                            SettingsScreen(
                                vm, onBack = { tab = Tab.LIBRARY },
                                syncOnly = tab == Tab.SYNC,
                                onBackup = { backupTarget = BackupScope(null, "全书库") },
                                onGitHub = { showGitHub = true },
                                onShowModels = { request ->
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    modelPicker = request
                                },
                            )
                            dock()
                        }
                    }
                }
            }
        }

        SnackbarHost(
            snackbar,
            background.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 96.dp),
        )

        // 遮罩必须与顶栏、浮动栏同层，不能放进设置页的滚动列。
        modelPicker?.let { request ->
            ModelPickerDialog(request, onDismiss = { modelPicker = null })
        }
        favoriteAction?.let { FavoriteActionDialog(vm, it) { favoriteAction = null } }
        backupTarget?.let { AnnotationBackupDialog(vm, it) { backupTarget = null } }
        if (showGitHub) GitHubPapersDialog(vm, onClose = { showGitHub = false })
        textSearch?.let { state ->
            LibrarySearchDialog(vm, state, onDismiss = { textSearch = null }, onOpen = { readerBook = it })
        }
        if (report != null) ImportReportDialog(report, vm::retryFailedImports, vm::dismissImport)
    }

    renameTarget?.let { target ->
        NameDialog(title = "重命名", initial = target.title, onDismiss = { renameTarget = null }) { name ->
            vm.updateTitle(target.documentId, name)
            renameTarget = null
        }
    }
    deleteTarget?.let { target ->
        RetainDialog(
            onDismiss = { deleteTarget = null },
            title = "删除《${target.title}》?",
            confirmLabel = "删除",
            onConfirm = {
                vm.deleteBook(target.documentId)
                deleteTarget = null
            },
        ) {
            Text("原文、译文、收藏都会删除,并通过同步在其它设备上删除。此操作不可撤销。")
        }
    }
    membershipTarget?.let { target ->
        MembershipDialog(vm, target, onDismiss = { membershipTarget = null })
    }
}

@Composable
private fun ImportReportDialog(report: LocalImport.Complete, onRetry: () -> Unit, onClose: () -> Unit) {
    val skin = LocalRetainColors.current
    val groups = remember(report) { report.files.groupBy { it.outcome } }
    RetainDialog(
        title = "导入结果", dismissLabel = "关闭", onDismiss = onClose,
        confirmLabel = if (report.failures.isNotEmpty()) "重试失败项" else null,
        onConfirm = onRetry, scrollContent = false,
    ) {
        Text(ImportOutcome.entries.joinToString(" · ") { "${it.label} ${groups[it].orEmpty().size}" })
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (outcome in listOf(ImportOutcome.FAILED, ImportOutcome.DUPLICATE, ImportOutcome.ADDED)) {
                val files = groups[outcome] ?: continue
                item {
                    Text(outcome.label, color = if (outcome == ImportOutcome.FAILED) skin.danger else skin.accent,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                }
                items(files) { file ->
                    Column {
                        Text(file.name)
                        file.error?.let { Text(it, color = skin.muted, fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MainHeader(tab: Tab, onChange: (Tab) -> Unit) {
    val skin = LocalRetainColors.current
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val stacked = maxWidth < 760.dp * fontScale
        val showBrand = maxHeight >= 480.dp
        val tabs: @Composable (Modifier) -> Unit = { modifier ->
            RetainPillTabs(
                tabs = listOf(
                    RetainTab(Tab.LIBRARY.key, Tab.LIBRARY.label, RetainIcons.Library),
                    RetainTab(Tab.COLLECTIONS.key, Tab.COLLECTIONS.label, RetainIcons.Layers),
                    RetainTab(Tab.FAVORITES.key, Tab.FAVORITES.label, RetainIcons.Bookmark),
                    RetainTab(Tab.GLOSSARIES.key, Tab.GLOSSARIES.label, RetainIcons.Glossary),
                    RetainTab(Tab.CONVERSATIONS.key, Tab.CONVERSATIONS.label, RetainIcons.Sparkles),
                ),
                active = tab.key,
                onChange = { key -> onChange(Tab.entries.first { it.key == key }) },
                modifier = modifier,
                scrollable = stacked,
            )
        }
        if (stacked) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 低矮的横屏窗口把高度留给内容。
                if (showBrand) BrandMark()
                tabs(Modifier)
            }
        } else {
            BrandMark(Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            tabs(Modifier.align(Alignment.Center))
            if (tab == Tab.SETTINGS || tab == Tab.SYNC) {
                Text(
                    tab.label, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = skin.ink,
                )
            }
        }
    }
}

@Composable
private fun BrandMark(modifier: Modifier = Modifier) {
    val skin = LocalRetainColors.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_brand_mark), null, Modifier.size(26.dp), tint = skin.ink)
        Text("RetainPDF", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = skin.ink, letterSpacing = (-0.4).sp)
    }
}
