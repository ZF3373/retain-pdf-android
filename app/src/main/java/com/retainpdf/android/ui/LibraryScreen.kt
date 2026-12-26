package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.retainpdf.android.data.BookRow

@Composable
fun LibraryScreen(
    vm: AppViewModel,
    onOpenBook: (String) -> Unit,
    onEditTitle: (BookRow) -> Unit,
    onDeleteBook: (BookRow) -> Unit,
    onManageCollections: (BookRow) -> Unit,
) {
    val books by vm.books.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = vm.statusFilter == null,
                onClick = { vm.updateStatusFilter(null) },
                label = { Text("全部 ${books.size}") },
            )
            FilterChip(
                selected = vm.statusFilter == "unread",
                onClick = { vm.updateStatusFilter("unread") },
                label = { Text("未读") },
            )
            FilterChip(
                selected = vm.statusFilter == "reading",
                onClick = { vm.updateStatusFilter("reading") },
                label = { Text("在读") },
            )
            FilterChip(
                selected = vm.statusFilter == "done",
                onClick = { vm.updateStatusFilter("done") },
                label = { Text("读完") },
            )
        }
        if (books.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Book, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(12.dp))
                    Text("书架还是空的", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "在「同步」页连接电脑版的网盘同步文件夹,\n或点右上角导入本地 PDF",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 180.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(books, key = { it.documentId }) { book ->
                    BookCard(
                        book = book,
                        thumbnail = vm.library.thumbnail(book.documentId),
                        onClick = { onOpenBook(book.documentId) },
                        onEditTitle = { onEditTitle(book) },
                        onDelete = { onDeleteBook(book) },
                        onCollections = { onManageCollections(book) },
                        onStatus = { vm.updateReadingStatus(book.documentId, it) },
                    )
                }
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
    onStatus: (String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column {
            Box(
                Modifier.fillMaxWidth().aspectRatio(0.75f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                if (thumbnail != null) {
                    AsyncImage(
                        model = thumbnail,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Column(
                        Modifier.fillMaxSize().padding(14.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.Default.Book, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            book.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (book.hasTranslation) {
                    Row(
                        Modifier.align(Alignment.TopStart).padding(8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.9f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Translate, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(4.dp))
                        Text("译文", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
                if (book.readingStatus == "done") {
                    Icon(
                        Icons.Default.CheckCircle, null,
                        Modifier.align(Alignment.TopEnd).padding(8.dp).size(20.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        book.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        buildString {
                            append("${book.pageCount} 页")
                            when (book.jobStatus) {
                                "running", "queued" -> append(" · 翻译中")
                                "failed" -> append(" · 翻译失败")
                            }
                            when (book.readingStatus) {
                                "reading" -> append(" · 在读")
                                "done" -> append(" · 读完")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, "更多")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; onEditTitle() })
                        DropdownMenuItem(text = { Text("加入/移出合集") }, onClick = { menu = false; onCollections() })
                        DropdownMenuItem(text = { Text("标为未读") }, onClick = { menu = false; onStatus("unread") })
                        DropdownMenuItem(text = { Text("标为在读") }, onClick = { menu = false; onStatus("reading") })
                        DropdownMenuItem(text = { Text("标为读完") }, onClick = { menu = false; onStatus("done") })
                        DropdownMenuItem(text = { Text("删除") }, onClick = { menu = false; onDelete() })
                    }
                }
            }
        }
    }
}
