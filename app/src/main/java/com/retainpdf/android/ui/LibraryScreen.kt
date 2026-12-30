package com.retainpdf.android.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.retainpdf.android.data.BookEdit
import com.retainpdf.android.data.BookRow
import com.retainpdf.android.data.Library
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val cardDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd").withZone(ZoneId.systemDefault())

fun formatCardDate(iso: String?): String {
    val raw = iso?.trim().orEmpty()
    if (raw.isEmpty()) return "-"
    return runCatching { cardDateFormatter.format(Instant.parse(raw)) }.getOrDefault(raw)
}

/**
 * 书架卡徽标决策表照搬 library-card-badge.ts:翻译成功不挂角标,只给例外状态挂。
 * 本机直接导入、从未有过翻译任务的书不属于「存档」,同样不挂,书架保持干净。
 */
private fun badgeFor(book: BookRow): Triple<String, ImageVector, BadgeKind>? = when {
    book.jobStatus == "failed" && book.hasTranslation -> Triple("更新失败", RetainIcons.Alert, BadgeKind.DANGER_OUTLINE)
    book.jobStatus == "failed" -> Triple("失败", RetainIcons.Alert, BadgeKind.DANGER)
    book.jobStatus == "canceled" || book.jobStatus == "cancelled" -> Triple("已取消", RetainIcons.Clock, BadgeKind.MUTED)
    book.activeJobId == null && book.jobStatus != null -> Triple("存档", RetainIcons.Archive, BadgeKind.ARCHIVE)
    book.jobStatus == "succeeded" && !book.hasTranslation -> Triple("OCR 完成", RetainIcons.ScanText, BadgeKind.SECONDARY)
    else -> null
}

private fun isProcessing(book: BookRow): Boolean =
    book.jobStatus in setOf("running", "queued", "pending", "processing", "validating")

private fun bookMeta(book: BookRow): String = buildString {
    append("${book.pageCount} 页 · ${formatCardDate(book.updatedAt)}")
    if (book.hasTranslation) append(" · 已翻译")
    if (book.readingStatus == "reading") append(" · 在读")
    if (book.readingStatus == "done") append(" · 读完")
}

private val readingStatuses = listOf("unread" to "未读", "reading" to "在读", "done" to "读完")

/**
 * 书架页沿用电脑版 RecentJobsLibrary + LibraryToolbar + BookCard 的结构:
 * 工具栏(标题+数量 / 筛选 / 排序 / 网格·列表切换)+ 3:4 封面卡(右上徽标、中央处理动画、
 * 标题两行 + 「N 页 · 日期」副标题)。卡片支持长按打开菜单,更多钮热区 44dp。
 */
@Composable
fun LibraryScreen(
    vm: AppViewModel,
    onOpenBook: (String) -> Unit,
    onEditTitle: (BookRow) -> Unit,
    onDeleteBook: (BookRow) -> Unit,
    onManageCollections: (BookRow) -> Unit,
    onBackup: (BookRow) -> Unit,
    onSearchText: (List<BookRow>) -> Unit,
    onImport: (() -> Unit)? = null,
) {
    val books by vm.books.collectAsState()
    val sync by vm.sync.status.collectAsState()
    val skin = LocalRetainColors.current
    var viewMode by remember { mutableStateOf("grid") }
    var sortMode by remember { mutableStateOf("updated") }
    var selection by remember(vm.searchQuery, vm.statusFilter, vm.collectionFilter) {
        mutableStateOf<Set<String>?>(null)
    }
    val visibleIds = remember(books) { books.mapTo(mutableSetOf()) { it.documentId } }
    val selected = remember(selection, visibleIds) { selection?.intersect(visibleIds) }
    LaunchedEffect(visibleIds) {
        if (selection != null) selection = selected?.takeIf { visibleIds.isNotEmpty() }
    }
    BackHandler(enabled = selected != null) { selection = null }
    fun choose(id: String) {
        if (selected == null) onOpenBook(id)
        else selection = if (id in selected) selected - id else selected + id
    }
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("reader", Context.MODE_PRIVATE) }
    val recent = remember(books) {
        val last = preferences.getString("lastDocument", null)
        books.find { it.documentId == last && preferences.contains("$last.page") }
            ?: books.asSequence().filter { it.lastOpenedAt != null && preferences.contains("${it.documentId}.page") }
                .maxByOrNull { it.lastOpenedAt.orEmpty() }
    }
    val resume: @Composable () -> Unit = {
        if (recent != null) {
            ReadingProgress.load(preferences, recent)?.let { progress ->
                ResumeReading(recent, progress) { onOpenBook(recent.documentId) }
            }
        }
    }
    val sorted = remember(books, sortMode) {
        when (sortMode) {
            "created" -> books.sortedByDescending { it.addedAt }
            "opened" -> books.sortedByDescending { it.lastOpenedAt ?: "" }
            "title" -> books.sortedBy { it.title }
            else -> books.sortedByDescending { it.updatedAt }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val narrow = maxWidth < 520.dp
        val stacked = maxWidth < 520.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column(Modifier.fillMaxSize().padding(horizontal = if (narrow) 16.dp else RetainSize.page)) {
            if (selected == null) {
                LibraryToolbar(vm, sorted.size, stacked, sortMode, { sortMode = it }, viewMode, { viewMode = it },
                    onSelect = { selection = emptySet() }, onSearchText = { onSearchText(sorted) })
            } else {
                SelectionToolbar(vm, selected, visibleIds, stacked, onSelect = { selection = it },
                    onSearchText = { onSearchText(sorted.filter { it.documentId in selected }) })
            }
            HorizontalDivider(color = skin.line.fade(0.6f), thickness = 1.dp)

            if (sorted.isEmpty()) {
                val filtered = vm.searchQuery != null || vm.statusFilter != null || vm.collectionFilter != null
                Box(
                    Modifier.fillMaxSize().padding(bottom = 96.dp).verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        RetainIcons.File,
                        if (filtered) "没有匹配的书" else "书架还是空的",
                        if (filtered) "换个关键词，或清除筛选条件查看全部书籍"
                        else "导入本地 PDF 开始阅读，或点底部「同步」连接电脑版书库",
                        action = if (filtered || onImport == null) null else ({
                            RetainButton("导入 PDF", onClick = onImport, icon = RetainIcons.Plus)
                        }),
                    )
                }
            } else if (viewMode == "grid") {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = if (narrow) 150.dp else 172.dp),
                    contentPadding = PaddingValues(top = 20.dp, bottom = 120.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (narrow) 16.dp else 20.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (recent != null && selected == null) {
                        item(span = { GridItemSpan(maxLineSpan) }) { resume() }
                    }
                    items(sorted, key = { it.documentId }) { book ->
                        BookCard(
                            book = book,
                            progress = ReadingProgress.load(preferences, book),
                            selected = selected?.contains(book.documentId),
                            cover = { BookCover(vm.library, book, sync.lastRun) },
                            onClick = { choose(book.documentId) },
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
                    contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (recent != null && selected == null) item { resume() }
                    items(sorted, key = { it.documentId }) { book ->
                        BookListRow(
                            book = book,
                            progress = ReadingProgress.load(preferences, book),
                            selected = selected?.contains(book.documentId),
                            cover = { BookCover(vm.library, book, sync.lastRun, compact = true) },
                            onClick = { choose(book.documentId) },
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
}

@Composable
private fun LibraryToolbar(
    vm: AppViewModel,
    count: Int,
    stacked: Boolean,
    sortMode: String,
    onSort: (String) -> Unit,
    viewMode: String,
    onViewChange: (String) -> Unit,
    onSelect: () -> Unit,
    onSearchText: () -> Unit,
) {
    val skin = LocalRetainColors.current
    val title: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(if (vm.collectionFilter != null) "合集" else "全部书库", count = count)
            if (vm.collectionFilter != null) {
                Box(
                    Modifier.clickable { vm.updateCollectionFilter(null) }
                        .defaultMinSize(minHeight = RetainSize.control).padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("显示全部", fontSize = 13.sp, color = skin.accent, fontWeight = FontWeight.Medium)
                }
            }
            if (stacked) Spacer(Modifier.weight(1f)) else Spacer(Modifier.width(12.dp))
            RetainIconButton(RetainIcons.Search, "全文搜索", onSearchText)
            if (count > 0) RetainChip("多选", selected = false, onClick = onSelect)
        }
    }
    val actions: @Composable () -> Unit = {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterMenu(vm)
            SortMenu(sortMode, onSort)
            ViewToggle(viewMode, onViewChange)
        }
    }
    ShelfToolbarLayout(stacked, title, actions)
}

@Composable
private fun ShelfToolbarLayout(stacked: Boolean, title: @Composable () -> Unit, actions: @Composable () -> Unit) {
    if (stacked) {
        Column(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            title()
            actions()
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            title()
            Spacer(Modifier.weight(1f))
            actions()
        }
    }
}

@Composable
private fun SelectionToolbar(
    vm: AppViewModel, selected: Set<String>, visible: Set<String>, stacked: Boolean,
    onSelect: (Set<String>?) -> Unit,
    onSearchText: () -> Unit,
) {
    val skin = LocalRetainColors.current
    val collections by vm.collections.collectAsState()
    fun applyEdit(edit: BookEdit) {
        if (selected.isNotEmpty()) vm.editBooks(selected, edit)
        onSelect(null)
    }
    val title: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("已选 ${selected.size} 本", color = skin.ink, fontWeight = FontWeight.SemiBold)
            if (stacked) Spacer(Modifier.weight(1f))
            RetainIconButton(RetainIcons.Search, "全文搜索", onSearchText, enabled = selected.isNotEmpty())
            val all = selected == visible
            RetainChip(if (all) "清空" else "全选", false, { onSelect(if (all) emptySet() else visible) })
            RetainChip("取消", false, { onSelect(null) })
        }
    }
    val actions: @Composable () -> Unit = {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (add in listOf(true, false)) {
                var show by remember { mutableStateOf(false) }
                Box {
                    RetainChip(if (add) "加入合集" else "移出合集", false, { show = true }, enabled = selected.isNotEmpty())
                    DropdownMenu(expanded = show, onDismissRequest = { show = false }, containerColor = skin.paper) {
                        if (collections.isEmpty()) {
                            DropdownMenuItem(text = { Text("请先在「合集」页新建合集") }, enabled = false, onClick = {})
                        }
                        collections.forEach { collection ->
                            DropdownMenuItem(text = { Text(collection.name) }, onClick = {
                                show = false
                                applyEdit(BookEdit.Membership(collection.collectionId, add))
                            })
                        }
                    }
                }
            }
            var statusMenu by remember { mutableStateOf(false) }
            Box {
                RetainChip("阅读状态", false, { statusMenu = true }, enabled = selected.isNotEmpty())
                DropdownMenu(expanded = statusMenu, onDismissRequest = { statusMenu = false }, containerColor = skin.paper) {
                    for ((value, label) in readingStatuses) {
                        DropdownMenuItem(text = { Text("标为$label") }, onClick = {
                            statusMenu = false
                            applyEdit(BookEdit.Status(value))
                        })
                    }
                }
            }
        }
    }
    ShelfToolbarLayout(stacked, title, actions)
}

@Composable
private fun ResumeReading(book: BookRow, progress: ReadingProgress, onResume: () -> Unit) {
    val skin = LocalRetainColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(skin.accentWeak)
            .clickable(onClick = onResume).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(RetainIcons.BookOpen, null, Modifier.size(20.dp), tint = skin.accent)
        Column(Modifier.weight(1f)) {
            Text("继续阅读", color = skin.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(book.title.ifBlank { book.sourceFilename }, color = skin.ink, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(progress.label, color = skin.accent, fontSize = 12.sp)
    }
}

@Composable
private fun BookProgress(progress: ReadingProgress?) {
    if (progress == null) return
    val skin = LocalRetainColors.current
    Text(progress.label, color = skin.accent, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    progress.ratio?.let { ratio ->
        Box(Modifier.padding(top = 3.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(skin.line)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(ratio, 0f..1f) }) {
            Box(Modifier.fillMaxWidth(ratio).height(4.dp).background(skin.accent))
        }
    }
}

@Composable
private fun SelectionMark(checked: Boolean) {
    val skin = LocalRetainColors.current
    Box(Modifier.size(32.dp).background(if (checked) skin.accent else skin.paper, CircleShape)
        .border(1.dp, if (checked) skin.accent else skin.line, CircleShape), contentAlignment = Alignment.Center) {
        if (checked) Icon(RetainIcons.Check, null, Modifier.size(18.dp), tint = skin.paper)
    }
}

@Composable
private fun FilterMenu(vm: AppViewModel) {
    val skin = LocalRetainColors.current
    var expanded by remember { mutableStateOf(false) }
    val label = readingStatuses.find { it.first == vm.statusFilter }?.second ?: "筛选"
    Box {
        RetainChip(label, selected = vm.statusFilter != null, onClick = { expanded = true }, icon = RetainIcons.Filter)
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, containerColor = skin.paper) {
            (listOf(null to "全部") + readingStatuses).forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text, fontSize = 14.sp) },
                    trailingIcon = if (vm.statusFilter == value) {
                        { Icon(RetainIcons.Check, null, Modifier.size(16.dp), tint = skin.accent) }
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
        RetainChip(
            options.first { it.first == sortMode }.second,
            selected = false,
            onClick = { expanded = true },
            icon = RetainIcons.Sort,
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, containerColor = skin.paper) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text, fontSize = 14.sp) },
                    trailingIcon = if (sortMode == value) {
                        { Icon(RetainIcons.Check, null, Modifier.size(16.dp), tint = skin.accent) }
                    } else null,
                    onClick = { onChange(value); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun ViewToggle(viewMode: String, onChange: (String) -> Unit) {
    RetainSegmented(
        options = listOf(
            RetainSegment("grid", icon = RetainIcons.Grid, description = "网格视图"),
            RetainSegment("list", icon = RetainIcons.List, description = "列表视图"),
        ),
        selected = viewMode,
        onSelect = onChange,
    )
}

@Composable
private fun BookCover(library: Library, book: BookRow, lastSync: JSONObject?, compact: Boolean = false) {
    val id = book.documentId
    var thumbnail by remember(id) { mutableStateOf<File?>(null) }
    var failed by remember(id, lastSync) { mutableStateOf(emptySet<File>()) }
    LaunchedEffect(id, lastSync, failed) {
        thumbnail = library.thumbnail(id, failed)
    }
    val file = thumbnail
    if (file == null || file in failed) {
        BookCoverPlaceholder(book.title, Modifier.fillMaxSize(), compact = compact)
    } else key(lastSync) {
        // 同步可能原位替换同名封面，即使书目本身没变也要重新发起加载。
        AsyncImage(
            model = file,
            contentDescription = null,
            contentScale = if (compact) ContentScale.Crop else ContentScale.Fit,
            modifier = if (compact) Modifier.fillMaxSize()
                else Modifier.fillMaxSize().background(LocalRetainColors.current.readerPage),
            onError = { failed = failed + file },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookCard(
    book: BookRow,
    progress: ReadingProgress?,
    selected: Boolean?,
    cover: @Composable () -> Unit,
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
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(140), label = "cardPress")
    var menu by remember { mutableStateOf(false) }
    Column(
        Modifier
            .scale(scale)
            .semantics { if (selected != null) this.selected = selected }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onLongClick = if (selected == null) ({ menu = true }) else null,
                onClick = onClick,
            ),
    ) {
        // 封面:3:4、14dp 圆角、一层很淡的投影
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .shadow(8.dp, RoundedCornerShape(14.dp), ambientColor = skin.ink.copy(alpha = 0.08f), spotColor = skin.ink.copy(alpha = 0.08f))
                .clip(RoundedCornerShape(14.dp))
                .background(skin.paper),
        ) {
            cover()
            if (isProcessing(book)) {
                Box(Modifier.fillMaxSize().background(skin.paper.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp, color = skin.accent)
                }
            } else {
                badgeFor(book)?.let { (label, icon, kind) ->
                    StatusBadge(label, icon, kind, Modifier.align(Alignment.TopEnd).padding(8.dp))
                }
            }
            // 阅读状态:读完 = ok 圆点(不抢徽标位)
            if (book.readingStatus == "done") {
                Box(
                    Modifier.align(Alignment.TopStart).padding(8.dp).size(20.dp)
                        .background(skin.ok, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(RetainIcons.Check, "读完", Modifier.size(12.dp), tint = skin.paper)
                }
            }
            // 更多菜单钮:右下角 34dp 可见、46dp 热区(四周留 6dp);长按封面同样打开菜单
            if (selected != null) {
                Box(Modifier.align(Alignment.BottomEnd).padding(8.dp)) { SelectionMark(selected) }
            } else Box(Modifier.align(Alignment.BottomEnd).size(46.dp).clickable { menu = true }, contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(34.dp)
                        .background(skin.paper.copy(alpha = 0.92f), CircleShape)
                        .border(1.dp, skin.line.copy(alpha = 0.6f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(RetainIcons.More, "更多", Modifier.size(16.dp), tint = skin.ink)
                }
                BookMenu(menu, { menu = false }, onEditTitle, onCollections, onStatus, onBackup, onDelete)
            }
        }
        // 标题两行 + 「N 页 · 日期」
        Column(Modifier.padding(top = 10.dp)) {
            Text(
                book.title,
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp,
                color = skin.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                bookMeta(book),
                fontSize = 11.5.sp, color = skin.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            BookProgress(progress)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookListRow(
    book: BookRow,
    progress: ReadingProgress?,
    selected: Boolean?,
    cover: @Composable () -> Unit,
    onClick: () -> Unit,
    onEditTitle: () -> Unit,
    onDelete: () -> Unit,
    onCollections: () -> Unit,
    onBackup: () -> Unit,
    onStatus: (String) -> Unit,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .semantics { if (selected != null) this.selected = selected }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onLongClick = if (selected == null) ({ menu = true }) else null,
                onClick = onClick,
            )
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.width(52.dp).aspectRatio(0.75f)
                .clip(RoundedCornerShape(8.dp))
                .background(skin.paper),
        ) {
            cover()
        }
        Column(Modifier.weight(1f)) {
            Text(
                book.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = skin.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(bookMeta(book), fontSize = 12.sp, color = skin.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BookProgress(progress)
        }
        if (isProcessing(book)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = skin.accent)
        } else {
            badgeFor(book)?.let { (label, icon, kind) -> StatusBadge(label, icon, kind) }
        }
        if (selected != null) SelectionMark(selected) else Box {
            RetainIconButton(RetainIcons.More, "更多", onClick = { menu = true })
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
        DropdownMenuItem(text = { Text("重命名", fontSize = 14.sp) }, onClick = { onDismiss(); onEditTitle() })
        DropdownMenuItem(text = { Text("加入/移出合集", fontSize = 14.sp) }, onClick = { onDismiss(); onCollections() })
        DropdownMenuItem(text = { Text("本书批注备份", fontSize = 14.sp) }, onClick = { onDismiss(); onBackup() })
        for ((value, label) in readingStatuses) {
            DropdownMenuItem(text = { Text("标为$label", fontSize = 14.sp) }, onClick = { onDismiss(); onStatus(value) })
        }
        HorizontalDivider(color = skin.line.copy(alpha = 0.5f))
        DropdownMenuItem(
            text = { Text("删除", fontSize = 14.sp, color = skin.danger) },
            onClick = { onDismiss(); onDelete() },
        )
    }
}
