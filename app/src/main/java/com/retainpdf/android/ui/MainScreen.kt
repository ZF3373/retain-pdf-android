package com.retainpdf.android.ui

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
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
    SETTINGS("settings", "设置"),
}

/**
 * 主页布局照搬电脑版 AppTopBar + AppBottomBar:
 * 顶栏透明——logo 左、白底 pill 分栏居中;添加/搜索/任务/设置收成底部一条居中玻璃浮动栏。
 * 平板宽度充裕,分栏放前四个主 tab;术语表/设置/同步走浮动栏与更多入口。
 */
@Composable
fun MainScreen(vm: AppViewModel) {
    var tab by remember { mutableStateOf(Tab.LIBRARY) }
    var readerBook by remember { mutableStateOf<ReaderRequest?>(null) }
    var search by remember { mutableStateOf("") }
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
    val importing by vm.importing.collectAsState()
    val syncStatus by vm.sync.status.collectAsState()
    val context = LocalContext.current
    val skin = LocalRetainColors.current

    LaunchedEffect(toast) {
        toast?.let {
            snackbar.showSnackbar(it)
            vm.clearToast()
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            var filename = "document.pdf"
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) filename = cursor.getString(index)
            }
            if (!filename.lowercase().endsWith(".pdf")) filename += ".pdf"
            vm.importPdf(uri, filename)
        }
    }

    val currentReader = readerBook
    if (currentReader != null) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ReaderScreen(vm, currentReader, onBack = { readerBook = null; vm.reload() })
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
        return
    }

    val background = if (modelPicker == null && backupTarget == null && !showGitHub) Modifier else {
        Modifier.clearAndSetSemantics { }.focusProperties { canFocus = false }
    }
    Box(Modifier.fillMaxSize().background(skin.bg)) {
        Column(background.fillMaxSize().statusBarsPadding()) {
            // ---- 顶栏:logo 左 + pill 分栏居中(透明,浮在灰底上) ----
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                Row(
                    Modifier.align(Alignment.CenterStart),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_brand_mark), null,
                        Modifier.size(26.dp), tint = skin.ink,
                    )
                    Text(
                        "RetainPDF",
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                        color = skin.ink, letterSpacing = (-0.4).sp,
                    )
                }
                RetainPillTabs(
                    tabs = listOf(
                        RetainTab(Tab.LIBRARY.key, Tab.LIBRARY.label, RetainIcons.Library),
                        RetainTab(Tab.COLLECTIONS.key, Tab.COLLECTIONS.label, RetainIcons.Layers),
                        RetainTab(Tab.FAVORITES.key, Tab.FAVORITES.label, RetainIcons.Bookmark),
                        RetainTab(Tab.GLOSSARIES.key, Tab.GLOSSARIES.label, RetainIcons.Glossary),
                        RetainTab(Tab.CONVERSATIONS.key, Tab.CONVERSATIONS.label, RetainIcons.Sparkles),
                    ),
                    active = tab.key,
                    onChange = { key -> tab = Tab.entries.first { it.key == key } },
                    modifier = Modifier.align(Alignment.Center),
                )
                if (tab == Tab.SETTINGS) {
                    Text(
                        "设置",
                        Modifier.align(Alignment.CenterEnd),
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = skin.ink,
                    )
                }
            }

            // ---- 内容 ----
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (tab) {
                    Tab.LIBRARY -> LibraryScreen(
                        vm,
                        onOpenBook = { readerBook = ReaderRequest(it) },
                        onEditTitle = { renameTarget = it },
                        onDeleteBook = { deleteTarget = it },
                        onManageCollections = { membershipTarget = it },
                        onBackup = { backupTarget = BackupScope(it.documentId, it.title) },
                    )
                    Tab.COLLECTIONS -> CollectionsScreen(vm, onOpenCollection = { collectionId ->
                        vm.updateCollectionFilter(collectionId)
                        tab = Tab.LIBRARY
                    })
                    Tab.FAVORITES -> FavoritesScreen(vm, onAction = { favoriteAction = it },
                        onOpenBook = { readerBook = ReaderRequest(it.documentId, it.pageIdx, it.pane) })
                    Tab.GLOSSARIES -> GlossariesScreen(vm)
                    Tab.CONVERSATIONS -> ConversationsScreen(vm)
                    Tab.SETTINGS -> SettingsScreen(
                        vm, onBack = { tab = Tab.LIBRARY },
                        onBackup = { backupTarget = BackupScope(null, "全书库") },
                        onGitHub = { showGitHub = true },
                        onShowModels = { request ->
                            focus.clearFocus()
                            keyboard?.hide()
                            modelPicker = request
                        },
                    )
                }
            }
        }

        // ---- 底部三合一浮动栏:添加(左) + 搜索(中) + 同步/设置(右) ----
        Row(
            background
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
                .shadow(18.dp, CircleShape, ambientColor = skin.ink.copy(alpha = 0.12f), spotColor = skin.ink.copy(alpha = 0.12f))
                .background(skin.paper.copy(alpha = 0.92f), CircleShape)
                .border(1.dp, skin.line.copy(alpha = 0.88f), CircleShape)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (importing) {
                Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = skin.accent)
                }
            } else {
                RetainDockButton(RetainIcons.Plus, "添加 PDF", onClick = { pdfPicker.launch(arrayOf("application/pdf")) }, primary = true)
            }
            if (tab == Tab.LIBRARY) {
                Row(
                    Modifier
                        .widthIn(min = 280.dp, max = 440.dp)
                        .height(42.dp)
                        .background(skin.bg.copy(alpha = 0.86f), CircleShape)
                        .border(1.dp, skin.line.copy(alpha = 0.7f), CircleShape)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(RetainIcons.Search, null, Modifier.size(15.dp), tint = skin.muted)
                    Box(Modifier.weight(1f)) {
                        if (search.isEmpty()) {
                            Text("搜索书籍、任务或日期", fontSize = 13.sp, color = skin.muted)
                        }
                        BasicTextField(
                            value = search,
                            onValueChange = {
                                search = it
                                vm.updateSearch(it)
                            },
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = skin.ink),
                            cursorBrush = SolidColor(skin.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (search.isNotEmpty()) {
                        Icon(
                            RetainIcons.Close, "清除搜索",
                            Modifier.size(15.dp).clickable {
                                search = ""
                                vm.updateSearch("")
                            },
                            tint = skin.muted,
                        )
                    }
                }
            }
            RetainDockButton(
                RetainIcons.CloudSync, "同步",
                onClick = { tab = Tab.SETTINGS },
                badge = if (syncStatus.running) "…" else if (syncStatus.pendingTotal > 0) syncStatus.pendingTotal.toString() else null,
            )
            RetainDockButton(RetainIcons.Settings, "设置", onClick = { tab = Tab.SETTINGS })
        }

        SnackbarHost(
            snackbar,
            background.align(Alignment.BottomCenter).padding(bottom = 84.dp),
        )

        // 遮罩必须与顶栏、浮动栏同层，不能放进设置页的滚动列。
        modelPicker?.let { request ->
            ModelPickerDialog(request, onDismiss = { modelPicker = null })
        }
        favoriteAction?.let { FavoriteActionDialog(vm, it) { favoriteAction = null } }
        backupTarget?.let { AnnotationBackupDialog(vm, it) { backupTarget = null } }
        if (showGitHub) GitHubPapersDialog(vm, onClose = { showGitHub = false })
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
