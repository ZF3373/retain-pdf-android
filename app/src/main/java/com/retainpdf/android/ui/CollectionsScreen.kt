package com.retainpdf.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.BookRow
import com.retainpdf.android.data.CollectionRow

@Composable
fun CollectionsScreen(
    vm: AppViewModel,
    bottomBar: @Composable BoxScope.() -> Unit = {},
    onOpenCollection: (String) -> Unit,
) {
    val collections by vm.collections.collectAsState()
    var showCreate by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<CollectionRow?>(null) }
    val skin = LocalRetainColors.current
    RetainListWithFab(bottomBar, "新建合集", { showCreate = true }) { bottomInset ->
        if (collections.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(RetainIcons.Layers, "还没有合集", "把同主题的书收进一个合集,同步到电脑版")
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = bottomInset),
            ) {
                items(collections, key = { it.collectionId }) { collection ->
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp)
                            .paperCard(skin)
                            .clickable { onOpenCollection(collection.collectionId) },
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(RetainIcons.Layers, null, tint = skin.accent)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(collection.name, style = MaterialTheme.typography.titleMedium)
                                Text("${collection.count} 本", style = MaterialTheme.typography.bodySmall, color = skin.muted)
                            }
                            RetainIconButton(RetainIcons.Edit, "重命名", { renameTarget = collection })
                            RetainIconButton(RetainIcons.Trash, "删除", { vm.deleteCollection(collection.collectionId) }, tone = RetainTone.DANGER)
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
    RetainDialog(
        onDismiss = onDismiss,
        title = title,
        confirmLabel = "确定",
        onConfirm = { onConfirm(name.trim()) },
        confirmEnabled = name.isNotBlank(),
    ) {
        RetainField(value = name, onValueChange = { name = it }, label = "名称", modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun MembershipDialog(vm: AppViewModel, book: BookRow, onDismiss: () -> Unit) {
    val collections by vm.collections.collectAsState()
    var selected by remember { mutableStateOf(book.collectionIds.toSet()) }
    RetainDialog(
        onDismiss = onDismiss,
        title = "《${book.title}》的合集",
        confirmLabel = "保存",
        onConfirm = {
            val original = book.collectionIds.toSet()
            (selected - original).forEach { vm.setMembership(it, book.documentId, true) }
            (original - selected).forEach { vm.setMembership(it, book.documentId, false) }
            onDismiss()
        },
    ) {
        if (collections.isEmpty()) {
            Text("还没有合集,先到「合集」页新建。")
        } else {
            Column {
                collections.forEach { collection ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            selected = if (collection.collectionId in selected) selected - collection.collectionId else selected + collection.collectionId
                        }.defaultMinSize(minHeight = 48.dp).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RetainSwitch(
                            checked = collection.collectionId in selected,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + collection.collectionId else selected - collection.collectionId
                            },
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(collection.name)
                    }
                }
            }
        }
    }
}
