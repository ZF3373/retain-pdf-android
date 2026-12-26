package com.retainpdf.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.BookRow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File

private enum class ReaderMode(val label: String) { TRANSLATED("译文"), SIDE_BY_SIDE("对照"), SOURCE("原文") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(vm: AppViewModel, documentId: String, onBack: () -> Unit) {
    val books by vm.books.collectAsState()
    val book: BookRow? = books.firstOrNull { it.documentId == documentId } ?: remember { vm.library.book(documentId) }
    var source by remember { mutableStateOf<File?>(null) }
    var translated by remember { mutableStateOf<Pair<String, File>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var mode by remember { mutableStateOf(ReaderMode.TRANSLATED) }
    var showFavoriteDialog by remember { mutableStateOf(false) }

    LaunchedEffect(documentId) {
        source = vm.sourcePdf(documentId)
        translated = vm.translatedPdf(documentId)
        if (translated == null && source != null) mode = ReaderMode.SOURCE
        loading = false
        vm.touchOpened(documentId)
        if (book?.readingStatus == "unread") vm.updateReadingStatus(documentId, "reading")
    }

    val pageCount = maxOf(source?.let { countPages(it) } ?: 0, translated?.second?.let { countPages(it) } ?: 0, 1)
    val pagerA = rememberPagerState(pageCount = { pageCount })
    val pagerB = rememberPagerState(pageCount = { pageCount })
    var syncing by remember { mutableStateOf(false) }
    LaunchedEffect(pagerA) {
        snapshotFlow { pagerA.currentPage }.distinctUntilChanged().collect { page ->
            if (!syncing && mode == ReaderMode.SIDE_BY_SIDE && pagerB.currentPage != page) {
                syncing = true
                pagerB.scrollToPage(page)
                syncing = false
            }
        }
    }
    LaunchedEffect(pagerB) {
        snapshotFlow { pagerB.currentPage }.distinctUntilChanged().collect { page ->
            if (!syncing && mode == ReaderMode.SIDE_BY_SIDE && pagerA.currentPage != page) {
                syncing = true
                pagerA.scrollToPage(page)
                syncing = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(book?.title ?: "阅读", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            },
            actions = {
                Text(
                    "${pagerA.currentPage + 1} / $pageCount",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                if (translated != null) {
                    IconButton(onClick = { showFavoriteDialog = true }) {
                        Icon(Icons.Default.BookmarkAdd, "收藏本页")
                    }
                }
            },
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            ReaderMode.entries.forEachIndexed { index, entry ->
                SegmentedButton(
                    selected = mode == entry,
                    onClick = {
                        mode = entry
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, ReaderMode.entries.size),
                    enabled = when (entry) {
                        ReaderMode.TRANSLATED, ReaderMode.SIDE_BY_SIDE -> translated != null
                        ReaderMode.SOURCE -> source != null
                    },
                    icon = {
                        when (entry) {
                            ReaderMode.TRANSLATED -> Icon(Icons.Default.Translate, null)
                            ReaderMode.SIDE_BY_SIDE -> Icon(Icons.Default.CompareArrows, null)
                            ReaderMode.SOURCE -> Icon(Icons.Default.MenuBook, null)
                        }
                    },
                ) { Text(entry.label) }
            }
        }
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            when (mode) {
                ReaderMode.TRANSLATED -> PdfPane(
                    translated?.second, pagerA, Modifier.fillMaxSize(),
                    emptyText = "这本书还没有译文。在电脑版翻译后同步过来。",
                )
                ReaderMode.SOURCE -> PdfPane(source, pagerA, Modifier.fillMaxSize(), emptyText = "原文文件还没同步到本机")
                ReaderMode.SIDE_BY_SIDE -> Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        PaneLabel("原文")
                        PdfPane(source, pagerA, Modifier.fillMaxSize(), emptyText = "原文还没同步到本机")
                    }
                    Spacer(Modifier.width(2.dp))
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        PaneLabel("译文")
                        PdfPane(translated?.second, pagerB, Modifier.fillMaxSize(), emptyText = "译文还没同步到本机")
                    }
                }
            }
        }
    }

    if (showFavoriteDialog && book != null && translated != null) {
        FavoriteDialog(
            pageIdx = pagerA.currentPage,
            onDismiss = { showFavoriteDialog = false },
            onConfirm = { quote, translatedQuote ->
                vm.addFavorite(documentId, translated!!.first, pagerA.currentPage, quote, translatedQuote)
                showFavoriteDialog = false
            },
        )
    }
}

@Composable
private fun PaneLabel(text: String) {
    Box(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FavoriteDialog(pageIdx: Int, onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    var quote by remember { mutableStateOf("") }
    var translatedQuote by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("收藏第 ${pageIdx + 1} 页的选段") },
        text = {
            Column {
                OutlinedTextField(
                    value = quote, onValueChange = { quote = it },
                    label = { Text("原文摘录") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = translatedQuote, onValueChange = { translatedQuote = it },
                    label = { Text("译文摘录(可选)") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(quote, translatedQuote) }, enabled = quote.isNotBlank()) { Text("收藏") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun countPages(file: File): Int = try {
    PdfDocumentHolder(file).use { it.pageCount }
} catch (e: Exception) {
    0
}
