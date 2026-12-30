package com.retainpdf.android.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookPane
import kotlinx.coroutines.CancellationException

internal class PageBrowser(source: PdfDocumentHolder?, translated: PdfDocumentHolder?, mode: ReaderMode) {
    val documents = buildMap {
        if (source != null) put(BookPane.SOURCE, BrowseDocument(source))
        if (translated != null) put(BookPane.TRANSLATED, BrowseDocument(translated))
    }
    var pane by mutableStateOf(if (mode == ReaderMode.TRANSLATED) BookPane.TRANSLATED else documents.keys.first())

    fun follow(mode: ReaderMode) {
        if (mode != ReaderMode.SIDE_BY_SIDE) {
            pane = if (mode == ReaderMode.TRANSLATED) BookPane.TRANSLATED else BookPane.SOURCE
        }
    }
}

internal class BrowseDocument(val holder: PdfDocumentHolder) {
    var outline by mutableStateOf<PdfOutline?>(null)
    var collapsed by mutableStateOf(emptySet<Int>())
    var selected by mutableStateOf<Int?>(null)
}

@Composable
internal fun ReaderPageBrowser(
    browser: PageBrowser, currentPage: Int, thumbnails: Boolean, onJump: (Int, BookPane) -> Unit,
) {
    val skin = LocalRetainColors.current
    val pane = browser.pane
    val doc = browser.documents.getValue(pane)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (browser.documents.size > 1) {
                browser.documents.keys.forEach { option ->
                    RetainChip(option.label, option == pane, { browser.pane = option })
                }
            } else Text(pane.label, color = skin.ink, fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Text("共 ${doc.holder.pageCount} 页", color = skin.muted, fontSize = 12.sp)
        }
        key(doc) {
            if (thumbnails) PageThumbnails(doc.holder, pane, currentPage) { onJump(it, pane) }
            else ChapterList(doc, currentPage) { onJump(it, pane) }
        }
    }
}

@Composable
private fun ChapterList(doc: BrowseDocument, page: Int, onJump: (Int) -> Unit) {
    val skin = LocalRetainColors.current
    var failed by remember(doc) { mutableStateOf(false) }
    LaunchedEffect(doc) {
        if (doc.outline == null) try {
            doc.outline = doc.holder.readOutline()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val outline = doc.outline
    if (outline == null || outline.chapters.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
            when {
                failed -> Text("目录读取失败，请尝试缩略图或重新打开文档。", color = skin.danger)
                outline == null -> CircularProgressIndicator(color = skin.accent)
                else -> Text("这份 PDF 没有内置目录，可用缩略图翻页。", color = skin.muted)
            }
        }
        return
    }
    val current = remember(outline, page, doc.selected) {
        if (page < doc.holder.pageCount) outline.current(page, doc.selected) else null
    }
    val rows = remember(outline, doc.collapsed) { outline.visible(doc.collapsed) }
    // 当前子节被折叠时，将标记放在最近的可见祖先上。
    val active = current?.let { rows.lastOrNull { row -> row <= it } }
    val state = rememberLazyListState(rows.indexOf(active).coerceAtLeast(0))
    if (outline.incomplete) Text("仅显示部分目录", Modifier.padding(horizontal = 16.dp), color = skin.muted)
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(8.dp)) {
        items(rows, key = { it }) { index ->
            val chapter = outline.chapters[index]
            val selected = index == active
            val children = outline.hasChildren(index)
            val collapsed = index in doc.collapsed
            val toggle = {
                doc.collapsed = if (collapsed) doc.collapsed - index else doc.collapsed + index
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(skin.btnRadius))
                .then(if (selected) Modifier.background(skin.accentWeak) else Modifier)
                .clickable(enabled = chapter.page != null || children) {
                    if (chapter.page != null) {
                        doc.selected = index
                        onJump(chapter.page)
                    } else toggle()
                }.defaultMinSize(minHeight = 48.dp)
                .padding(start = (chapter.depth.coerceAtMost(5) * 12).dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (children) RetainIconButton(if (collapsed) RetainIcons.Forward else RetainIcons.Down,
                    (if (collapsed) "展开" else "折叠") + chapter.title, toggle)
                else Spacer(Modifier.width(RetainSize.control))
                Text(chapter.title, Modifier.weight(1f).padding(vertical = 8.dp),
                    color = if (selected) skin.accent else skin.ink, fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (selected) Text("当前", Modifier.padding(horizontal = 6.dp), color = skin.accent, fontSize = 11.sp)
                Text(chapter.page?.let { "${it + 1}" } ?: if (children) "" else "无页码",
                    color = skin.muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun PageThumbnails(holder: PdfDocumentHolder, pane: BookPane, current: Int, onJump: (Int) -> Unit) {
    val skin = LocalRetainColors.current
    val state = rememberLazyGridState(current.coerceIn(0, holder.pageCount - 1))
    LazyVerticalGrid(GridCells.Fixed(2), state = state, modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(holder.pageCount) { page ->
            var image by remember(holder, page) { mutableStateOf<RenderedPage?>(null) }
            var failed by remember(holder, page) { mutableStateOf(false) }
            LaunchedEffect(holder, page) {
                try {
                    image = holder.render(page, 240, thumbnail = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                }
            }
            val active = current == page
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(skin.btnRadius))
                .background(if (active) skin.accentWeak else skin.bg).clickable { onJump(page) }.padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(136.dp), contentAlignment = Alignment.Center) {
                    val rendered = image
                    when {
                        failed -> Text("预览失败", color = skin.muted, fontSize = 12.sp)
                        rendered == null -> CircularProgressIndicator(Modifier.size(20.dp), color = skin.accent)
                        else -> Image(rendered.bitmap.asImageBitmap(), "${pane.label}第 ${page + 1} 页缩略图", Modifier.fillMaxSize())
                    }
                }
                Text((if (active) "当前 · " else "") + "第 ${page + 1} 页",
                    Modifier.padding(top = 6.dp), color = if (active) skin.accent else skin.ink, fontSize = 12.sp)
            }
        }
    }
}
