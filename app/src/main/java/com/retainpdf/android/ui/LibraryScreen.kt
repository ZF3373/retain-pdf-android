package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.retainpdf.android.data.BookRow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val cardDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd").withZone(ZoneId.systemDefault())

fun formatCardDate(iso: String?): String {
    val raw = iso?.trim().orEmpty()
    if (raw.isEmpty()) return "-"
    return runCatching { cardDateFormatter.format(Instant.parse(raw)) }.getOrDefault(raw)
}

/** 书架卡徽标决策表照搬 library-card-badge.ts:翻译成功不挂角标,只给例外状态挂;存档 = active_job_id 为空。 */
private fun badgeFor(book: BookRow): Triple<String, androidx.compose.ui.graphics.vector.ImageVector, BadgeKind>? = when {
    book.jobStatus == "failed" && book.hasTranslation -> Triple("更新失败", RetainIcons.Alert, BadgeKind.DANGER_OUTLINE)
    book.jobStatus == "failed" -> Triple("失败", RetainIcons.Alert, BadgeKind.DANGER)
    book.jobStatus == "canceled" || book.jobStatus == "cancelled" -> Triple("已取消", RetainIcons.Clock, BadgeKind.MUTED)
    book.activeJobId == null -> Triple("存档", RetainIcons.Archive, BadgeKind.ARCHIVE)
    book.jobStatus == "succeeded" && !book.hasTranslation -> Triple("OCR 完成", RetainIcons.ScanText, BadgeKind.SECONDARY)
    else -> null
}

private fun isProcessing(book: BookRow): Boolean =
    book.jobStatus in setOf("running", "queued", "pending", "processing", "validating")

/**
 * 书架页照搬电脑版 RecentJobsLibrary + LibraryToolbar + BookCard:
 * 工具栏(标题+数量 / 筛选 / 排序 / 网格·列表切换)+ 3:4 封面卡(阴影、右上徽标、
 * 中央处理动画、标题两行 + 「N 页 · 日期」副标题)。
 */
@Composable
fun LibraryScreen(
    vm: AppViewModel,
    onOpenBook: (String) -> Unit,
    onEditTitle: (BookRow) -> Unit,
    onDeleteBook: (BookRow) -> Unit,
    onManageCollections: (BookRow) -> Unit,
    onBackup: (BookRow) -> Unit,
) {
    val books by vm.books.collectAsState()
    val skin = LocalRetainColors.current
    var viewMode by remember { mutableStateOf("grid") }
    var sortMode by remember { mutableStateOf("updated") }
    val sorted = remember(books, sortMode) {
        when (sortMode) {
            "created" -> books.sortedByDescending { it.addedAt }
            "opened" -> books.sortedByDescending { it.lastOpenedAt ?: "" }
            "title" -> books.sortedBy { it.title }
            else -> books.sortedByDescending { it.updatedAt }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        // ---- 工具栏 ----
        Row(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionTitle(
                if (vm.collectionFilter != null) "合集" else "全部书库",
                count = sorted.size,
            )
            if (vm.collectionFilter != null) {
                Text(
                    "· 显示全部",
                    Modifier.padding(start = 8.dp).clickable { vm.updateCollectionFilter(null) },
                    fontSize = 12.sp, color = skin.accent, fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.weight(1f))
            FilterMenu(vm)
            Spacer(Modifier.width(6.dp))
            SortMenu(sortMode) { sortMode = it }
            Spacer(Modifier.width(10.dp))
            Box(Modifier.height(20.dp).width(1.dp).background(skin.line))
            Spacer(Modifier.width(10.dp))
            ViewToggle(viewMode) { viewMode = it }
        }
        HorizontalDivider(color = skin.line.copy(alpha = 0.5f), thickness = 1.dp)

        if (sorted.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    RetainIcons.File,
                    if (vm.searchQuery != null) "没有匹配的书" else "书架还是空的",
                    if (vm.searchQuery != null) "换个关键词,或清除搜索回到全量列表"
                    else "在「设置 → 同步」连接电脑版的网盘同步文件夹,\n或点左下角 + 导入本地 PDF",
                )
            }
        } else if (viewMode == "grid") {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 150.dp),
                contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(sorted, key = { it.documentId }) { book ->
                    BookCard(
                        book = book,
                        thumbnail = vm.library.thumbnail(book.documentId),
                        onClick = { onOpenBook(book.documentId) },
                        onEditTitle = { onEditTitle(book) },
                        onDelete = { onDeleteBook(book) },
                        onCollections = { onManageCollections(book) },
                        onBackup = { onBackup(book) },
                        onStatus = { vm.updateReadingStatus(book.documentId, it) },
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(sorted, key = { it.documentId }) { book ->
                    BookListRow(
                        book = book,
                        thumbnail = vm.library.thumbnail(book.documentId),
                        onClick = { onOpenBook(book.documentId) },
                        onEditTitle = { onEditTitle(book) },
                        onDelete = { onDeleteBook(book) },
                        onCollections = { onManageCollections(book) },
                        onBackup = { onBackup(book) },
                        onStatus = { vm.updateReadingStatus(book.documentId, it) },
                    )
                    HorizontalDivider(color = skin.line.copy(alpha = 0.4f), thickness = 1.dp)
                }
            }
        }
    }
}

@Composable
private fun FilterMenu(vm: AppViewModel) {
    val skin = LocalRetainColors.current
    var expanded by remember { mutableStateOf(false) }
    val label = when (vm.statusFilter) {
        "unread" -> "未读"
        "reading" -> "在读"
        "done" -> "读完"
        else -> "筛选"
    }
    Box {
        ToolbarButton(RetainIcons.Filter, label, active = vm.statusFilter != null) { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, containerColor = skin.paper) {
            listOf(null to "全部", "unread" to "未读", "reading" to "在读", "done" to "读完").forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text, fontSize = 13.sp) },
                    trailingIcon = if (vm.statusFilter == value) {
                        { Icon(RetainIcons.Check, null, Modifier.size(14.dp), tint = skin.accent) }
                    } else null,
                    onClick = { vm.updateStatusFilter(value); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun SortMenu(sortMode: String, onChange: (String) -> Unit) {
    val skin = LocalRetainColors.current
    var expanded by remember { mutableStateOf(false) }
    val options = listOf("updated" to "最近更新", "created" to "最近上传", "opened" to "最近阅读", "title" to "标题")
    Box {
        ToolbarButton(RetainIcons.Sort, options.first { it.first == sortMode }.second) { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, containerColor = skin.paper) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text, fontSize = 13.sp) },
                    trailingIcon = if (sortMode == value) {
                        { Icon(RetainIcons.Check, null, Modifier.size(14.dp), tint = skin.accent) }
                    } else null,
                    onClick = { onChange(value); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun ToolbarButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    val skin = LocalRetainColors.current
    Row(
        Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(skin.btnRadius))
            .background(if (active) skin.selection else Color.Transparent, RoundedCornerShape(skin.btnRadius))
            .then(if (active) Modifier else Modifier.border(1.dp, skin.line, RoundedCornerShape(skin.btnRadius)))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, Modifier.size(14.dp), tint = skin.ink.copy(alpha = 0.7f))
        Text(label, fontSize = 12.sp, color = skin.ink.copy(alpha = 0.9f))
    }
}

@Composable
private fun ViewToggle(viewMode: String, onChange: (String) -> Unit) {
    val skin = LocalRetainColors.current
    Row(
        Modifier
            .height(32.dp)
            .background(skin.selection.copy(alpha = 0.5f), RoundedCornerShape(skin.btnRadius))
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf("grid" to RetainIcons.Grid, "list" to RetainIcons.List).forEach { (mode, icon) ->
            val selected = viewMode == mode
            Box(
                Modifier
                    .size(28.dp)
                    .shadow(if (selected) 1.dp else 0.dp, RoundedCornerShape(skin.btnRadius))
                    .background(if (selected) skin.paper else Color.Transparent, RoundedCornerShape(skin.btnRadius))
                    .clickable { onChange(mode) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, if (mode == "grid") "网格视图" else "列表视图", Modifier.size(14.dp), tint = if (selected) skin.ink else skin.muted.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun BookCard(
    book: BookRow,
    thumbnail: java.io.File?,
    onClick: () -> Unit,
    onEditTitle: () -> Unit,
    onDelete: () -> Unit,
    onCollections: () -> Unit,
    onBackup: () -> Unit,
    onStatus: (String) -> Unit,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var menu by remember { mutableStateOf(false) }
    Column(
        Modifier.scale(if (pressed) 0.99f else 1f).clickable(interaction, indication = null, onClick = onClick),
    ) {
        // 封面:3:4、16dp 圆角、轻阴影(BookCard aspect-[3/4] rounded-2xl)
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .shadow(6.dp, RoundedCornerShape(16.dp), ambientColor = skin.ink.copy(alpha = 0.07f), spotColor = skin.ink.copy(alpha = 0.07f))
                .clip(RoundedCornerShape(16.dp))
                .background(skin.paper),
        ) {
            if (thumbnail != null) {
                AsyncImage(
                    model = thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().background(skin.readerPage),
                )
            } else {
                Column(
                    Modifier.fillMaxSize().background(skin.selection.copy(alpha = 0.5f)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(RetainIcons.File, null, Modifier.size(34.dp), tint = skin.muted.copy(alpha = 0.5f))
                    Spacer(Modifier.height(6.dp))
                    Text("PDF", fontSize = 10.sp, color = skin.muted.copy(alpha = 0.6f))
                }
            }
            if (isProcessing(book)) {
                Box(Modifier.fillMaxSize().background(skin.paper.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp, color = skin.accent)
                }
            } else {
                badgeFor(book)?.let { (label, icon, kind) ->
                    StatusBadge(label, icon, kind, Modifier.align(Alignment.TopEnd).padding(8.dp))
                }
            }
            // 阅读状态点:读完 = ok 圆点(不抢徽标位)
            if (book.readingStatus == "done") {
                Box(
                    Modifier.align(Alignment.TopStart).padding(8.dp).size(18.dp)
                        .background(skin.ok, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(RetainIcons.Check, "读完", Modifier.size(11.dp), tint = skin.paper)
                }
            }
            // 更多菜单钮:右下角,轻纸面
            Box(Modifier.align(Alignment.BottomEnd).padding(6.dp)) {
                Box(
                    Modifier.size(26.dp)
                        .background(skin.paper.copy(alpha = 0.9f), CircleShape)
                        .border(1.dp, skin.line.copy(alpha = 0.6f), CircleShape)
                        .clickable { menu = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(RetainIcons.More, "更多", Modifier.size(14.dp), tint = skin.ink)
                }
                BookMenu(menu, { menu = false }, onEditTitle, onCollections, onStatus, onBackup, onDelete)
            }
        }
        // 标题两行 + 「N 页 · 日期」(BookCard mt-2)
        Column(Modifier.padding(top = 8.dp)) {
            Text(
                book.title,
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp,
                color = skin.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                buildString {
                    append("${book.pageCount} 页 · ${formatCardDate(book.updatedAt)}")
                    if (book.readingStatus == "reading") append(" · 在读")
                },
                fontSize = 10.sp, color = skin.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BookListRow(
    book: BookRow,
    thumbnail: java.io.File?,
    onClick: () -> Unit,
    onEditTitle: () -> Unit,
    onDelete: () -> Unit,
    onCollections: () -> Unit,
    onBackup: () -> Unit,
    onStatus: (String) -> Unit,
) {
    val skin = LocalRetainColors.current
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.width(44.dp).aspectRatio(0.75f)
                .clip(RoundedCornerShape(6.dp))
                .background(skin.selection.copy(alpha = 0.5f)),
        ) {
            if (thumbnail != null) {
                AsyncImage(model = thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(RetainIcons.File, null, Modifier.size(18.dp), tint = skin.muted.copy(alpha = 0.5f))
                }
            }
        }
        Column(Modifier.weight(1f)) {
            Text(book.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = skin.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                buildString {
                    append("${book.pageCount} 页 · ${formatCardDate(book.updatedAt)}")
                    if (book.hasTranslation) append(" · 已翻译")
                    if (book.readingStatus == "reading") append(" · 在读")
                    if (book.readingStatus == "done") append(" · 读完")
                },
                fontSize = 11.sp, color = skin.muted, maxLines = 1,
            )
        }
        if (isProcessing(book)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = skin.accent)
        } else {
            badgeFor(book)?.let { (label, icon, kind) -> StatusBadge(label, icon, kind) }
        }
        Box {
            Box(
                Modifier.size(30.dp).clip(CircleShape).clickable { menu = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(RetainIcons.More, "更多", Modifier.size(16.dp), tint = skin.muted)
            }
            BookMenu(menu, { menu = false }, onEditTitle, onCollections, onStatus, onBackup, onDelete)
        }
    }
}

@Composable
private fun BookMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onEditTitle: () -> Unit,
    onCollections: () -> Unit,
    onStatus: (String) -> Unit,
    onBackup: () -> Unit,
    onDelete: () -> Unit,
) {
    val skin = LocalRetainColors.current
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, containerColor = skin.paper) {
        DropdownMenuItem(text = { Text("重命名", fontSize = 13.sp) }, onClick = { onDismiss(); onEditTitle() })
        DropdownMenuItem(text = { Text("加入/移出合集", fontSize = 13.sp) }, onClick = { onDismiss(); onCollections() })
        DropdownMenuItem(text = { Text("本书批注备份", fontSize = 13.sp) }, onClick = { onDismiss(); onBackup() })
        DropdownMenuItem(text = { Text("标为未读", fontSize = 13.sp) }, onClick = { onDismiss(); onStatus("unread") })
        DropdownMenuItem(text = { Text("标为在读", fontSize = 13.sp) }, onClick = { onDismiss(); onStatus("reading") })
        DropdownMenuItem(text = { Text("标为读完", fontSize = 13.sp) }, onClick = { onDismiss(); onStatus("done") })
        HorizontalDivider(color = skin.line.copy(alpha = 0.5f))
        DropdownMenuItem(
            text = { Text("删除", fontSize = 13.sp, color = skin.danger) },
            onClick = { onDismiss(); onDelete() },
        )
    }
}
