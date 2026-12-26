package com.retainpdf.android.ui

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.BookRow

private enum class Tab(val label: String) {
    LIBRARY("书架"), COLLECTIONS("合集"), FAVORITES("收藏"), GLOSSARIES("术语表"), CONVERSATIONS("AI 对话"), SYNC("同步"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: AppViewModel) {
    var tab by remember { mutableIntStateOf(0) }
    var readerBook by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<BookRow?>(null) }
    var deleteTarget by remember { mutableStateOf<BookRow?>(null) }
    var membershipTarget by remember { mutableStateOf<BookRow?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val toast by vm.toast.collectAsState()
    val importing by vm.importing.collectAsState()
    val syncStatus by vm.sync.status.collectAsState()
    val context = LocalContext.current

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
        ReaderScreen(vm, currentReader, onBack = { readerBook = null; vm.reload() })
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    if (tab == Tab.LIBRARY.ordinal) {
                        OutlinedTextField(
                            value = search,
                            onValueChange = {
                                search = it
                                vm.updateSearch(it)
                            },
                            placeholder = { Text("搜索书名或文件名") },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            singleLine = true,
                            modifier = Modifier.width(420.dp),
                        )
                    } else {
                        Text(Tab.entries[tab].label)
                    }
                },
                actions = {
                    if (importing) {
                        CircularProgressIndicator(Modifier.padding(horizontal = 12.dp).width(24.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { pdfPicker.launch(arrayOf("application/pdf")) }) {
                            Icon(Icons.Default.FileUpload, "导入 PDF")
                        }
                    }
                    IconButton(onClick = { tab = Tab.SYNC.ordinal }) {
                        BadgedBox(badge = {
                            if (syncStatus.running) Badge { Text("…") }
                            else if (syncStatus.pendingTotal > 0) Badge { Text(syncStatus.pendingTotal.toString()) }
                        }) {
                            Icon(Icons.Default.CloudSync, "同步")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding)) {
            NavigationRail {
                Tab.entries.forEachIndexed { index, entry ->
                    NavigationRailItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = {
                            when (entry) {
                                Tab.LIBRARY -> Icon(Icons.Default.LibraryBooks, entry.label)
                                Tab.COLLECTIONS -> Icon(Icons.Default.Folder, entry.label)
                                Tab.FAVORITES -> Icon(Icons.Default.Bookmark, entry.label)
                                Tab.GLOSSARIES -> Icon(Icons.Default.MenuBook, entry.label)
                                Tab.CONVERSATIONS -> Icon(Icons.Default.Chat, entry.label)
                                Tab.SYNC -> Icon(Icons.Default.CloudSync, entry.label)
                            }
                        },
                        label = { Text(entry.label) },
                    )
                }
            }
            Box(Modifier.fillMaxSize()) {
                when (Tab.entries[tab]) {
                    Tab.LIBRARY -> LibraryScreen(
                        vm,
                        onOpenBook = { readerBook = it },
                        onEditTitle = { renameTarget = it },
                        onDeleteBook = { deleteTarget = it },
                        onManageCollections = { membershipTarget = it },
                    )
                    Tab.COLLECTIONS -> CollectionsScreen(vm, onOpenCollection = { collectionId ->
                        vm.updateCollectionFilter(collectionId)
                        tab = Tab.LIBRARY.ordinal
                    })
                    Tab.FAVORITES -> FavoritesScreen(vm, onOpenBook = { readerBook = it })
                    Tab.GLOSSARIES -> GlossariesScreen(vm)
                    Tab.CONVERSATIONS -> ConversationsScreen(vm)
                    Tab.SYNC -> SyncScreen(vm)
                }
            }
        }
    }

    renameTarget?.let { target ->
        NameDialog(title = "重命名", initial = target.title, onDismiss = { renameTarget = null }) { name ->
            vm.updateTitle(target.documentId, name)
            renameTarget = null
        }
    }
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除《${target.title}》?") },
            text = { Text("原文、译文、收藏都会删除,并通过同步在其它设备上删除。此操作不可撤销。") },
            confirmButton = {
                Button(onClick = {
                    vm.deleteBook(target.documentId)
                    deleteTarget = null
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } },
        )
    }
    membershipTarget?.let { target ->
        MembershipDialog(vm, target, onDismiss = { membershipTarget = null })
    }
}
