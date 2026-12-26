package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookRow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File

private enum class ReaderMode(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    TRANSLATED("译文", RetainIcons.Translate),
    SIDE_BY_SIDE("对照", RetainIcons.Compare),
    SOURCE("原文", RetainIcons.BookOpen),
}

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

    Column(Modifier.fillMaxSize().background(skin.bg)) {
        // ---- 顶栏:纸面 + 底部细缝线,居中场景 pill ----
        Box(
            Modifier.fillMaxWidth().background(skin.paper.copy(alpha = 0.94f))
                .border(width = 1.dp, color = skin.line.copy(alpha = 0.6f), shape = androidx.compose.foundation.shape.RoundedCornerShape(0.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(
                Modifier.align(Alignment.CenterStart),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReaderChromeButton(RetainIcons.Back, "返回", onBack)
                Text(
                    book?.title ?: "阅读",
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = skin.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(0.28f),
                )
            }
            // 场景 pill(reader-workspace-tabs):ink 3% 底 + 细描边,选中纸面实底
            Row(
                Modifier.align(Alignment.Center)
                    .background(skin.selection.copy(alpha = 0.6f), CircleShape)
                    .border(1.dp, skin.line.copy(alpha = 0.7f), CircleShape)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                ReaderMode.entries.forEach { entry ->
                    val selected = mode == entry
                    val enabled = when (entry) {
                        ReaderMode.TRANSLATED, ReaderMode.SIDE_BY_SIDE -> translated != null
                        ReaderMode.SOURCE -> source != null
                    }
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    Row(
                        Modifier
                            .scale(if (pressed) 0.97f else 1f)
                            .clip(CircleShape)
                            .background(if (selected) skin.paper else Color.Transparent, CircleShape)
                            .then(if (selected) Modifier.border(1.dp, skin.line, CircleShape) else Modifier)
                            .clickable(interaction, indication = null, enabled = enabled) { mode = entry }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            entry.icon, null, Modifier.size(14.dp),
                            tint = when {
                                !enabled -> skin.muted.copy(alpha = 0.35f)
                                selected -> skin.ink
                                else -> skin.muted
                            },
                        )
                        Text(
                            entry.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            color = when {
                                !enabled -> skin.muted.copy(alpha = 0.35f)
                                selected -> skin.ink
                                else -> skin.muted
                            },
                        )
                    }
                }
            }
            Row(
                Modifier.align(Alignment.CenterEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "${pagerA.currentPage + 1} / $pageCount",
                    fontSize = 12.sp, fontWeight = FontWeight.Medium, color = skin.muted,
                )
                if (translated != null) {
                    ReaderChromeButton(RetainIcons.BookmarkPlus, "收藏本页") { showFavoriteDialog = true }
                }
            }
        }

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = skin.accent)
            }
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
                    Box(Modifier.width(1.dp).fillMaxHeight().background(skin.line))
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
                vm.addFavorite(documentId, pagerA.currentPage, quote, translatedQuote)
                showFavoriteDialog = false
            },
        )
    }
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
                    label = { Text("备注 / 译文摘录(可选)") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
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
