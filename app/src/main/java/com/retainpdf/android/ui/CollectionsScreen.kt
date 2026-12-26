package com.retainpdf.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import com.retainpdf.android.data.BookRow
import com.retainpdf.android.data.CollectionRow

@Composable
fun CollectionsScreen(vm: AppViewModel, onOpenCollection: (String) -> Unit) {
    val collections by vm.collections.collectAsState()
    var showCreate by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<CollectionRow?>(null) }
    val skin = LocalRetainColors.current
    Scaffold(
        containerColor = skin.bg,
        floatingActionButton = {
            FloatingActionButton(onClick = { showCreate = true }, containerColor = skin.accent, contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onPrimary, shape = androidx.compose.foundation.shape.CircleShape) { Icon(RetainIcons.Plus, "新建合集") }
        },
    ) { padding ->
        if (collections.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                EmptyState(RetainIcons.Layers, "还没有合集", "把同主题的书收进一个合集,同步到电脑版")
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp, vertical = 12.dp)) {
                items(collections, key = { it.collectionId }) { collection ->
                    Card(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp).clickable { onOpenCollection(collection.collectionId) },
                        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = skin.paper),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(RetainIcons.Layers, null, tint = skin.accent)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(collection.name, style = MaterialTheme.typography.titleMedium)
                                Text("${collection.count} 本", style = MaterialTheme.typography.bodySmall, color = skin.muted)
                            }
                            IconButton(onClick = { renameTarget = collection }) { Icon(RetainIcons.Edit, "重命名", Modifier.size(18.dp), tint = skin.muted) }
                            IconButton(onClick = { vm.deleteCollection(collection.collectionId) }) { Icon(RetainIcons.Trash, "删除", Modifier.size(18.dp), tint = skin.muted) }
                        }
                    }
                }
            }
        }
    }
    if (showCreate) {
        NameDialog(title = "新建合集", onDismiss = { showCreate = false }) { name ->
            vm.createCollection(name)
            showCreate = false
        }
    }
    renameTarget?.let { target ->
        NameDialog(title = "重命名合集", initial = target.name, onDismiss = { renameTarget = null }) { name ->
            vm.renameCollection(target.collectionId, name)
            renameTarget = null
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String = "", onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true)
        },
        confirmButton = {
            Button(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun MembershipDialog(vm: AppViewModel, book: BookRow, onDismiss: () -> Unit) {
    val collections by vm.collections.collectAsState()
    var selected by remember { mutableStateOf(book.collectionIds.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("《${book.title}》的合集") },
        text = {
            if (collections.isEmpty()) {
                Text("还没有合集,先到「合集」页新建。")
            } else {
                Column {
                    collections.forEach { collection ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                selected = if (collection.collectionId in selected) selected - collection.collectionId else selected + collection.collectionId
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = collection.collectionId in selected,
                                onCheckedChange = { checked ->
                                    selected = if (checked) selected + collection.collectionId else selected - collection.collectionId
                                },
                            )
                            Text(collection.name)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val original = book.collectionIds.toSet()
                (selected - original).forEach { vm.setMembership(it, book.documentId, true) }
                (original - selected).forEach { vm.setMembership(it, book.documentId, false) }
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
