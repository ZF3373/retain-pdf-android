package com.retainpdf.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.FavoriteRow

@Composable
fun FavoritesScreen(vm: AppViewModel, onOpenBook: (String) -> Unit) {
    val favorites by vm.favorites.collectAsState()
    var noteTarget by remember { mutableStateOf<FavoriteRow?>(null) }
    if (favorites.isEmpty()) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Default.Bookmark, null, tint = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(8.dp))
            Text("还没有收藏", color = MaterialTheme.colorScheme.outline)
            Text("阅读时点书签按钮收藏选段;电脑版的收藏也会同步过来", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
    } else {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            items(favorites, key = { it.favoriteId }) { favorite ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                favorite.bookTitle ?: "已删除的书",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Text("第 ${favorite.pageIdx + 1} 页", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            IconButton(onClick = { noteTarget = favorite }) { Icon(Icons.Default.Edit, "备注") }
                            IconButton(onClick = { vm.deleteFavorite(favorite.favoriteId) }) { Icon(Icons.Default.Delete, "删除") }
                        }
                        Text(favorite.quoteText, style = MaterialTheme.typography.bodyMedium)
                        if (favorite.translatedQuoteText.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                favorite.translatedQuoteText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (favorite.note.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text("备注: ${favorite.note}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                        Spacer(Modifier.height(4.dp))
                        TextButton(onClick = { onOpenBook(favorite.documentId) }, contentPadding = PaddingValues(0.dp)) {
                            Text("打开这本书")
                        }
                    }
                }
            }
        }
    }
    noteTarget?.let { target ->
        var note by remember { mutableStateOf(target.note) }
        AlertDialog(
            onDismissRequest = { noteTarget = null },
            title = { Text("收藏备注") },
            text = {
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("备注") }, minLines = 2)
            },
            confirmButton = {
                Button(onClick = {
                    vm.updateFavoriteNote(target.favoriteId, note)
                    noteTarget = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { noteTarget = null }) { Text("取消") } },
        )
    }
}
