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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import com.retainpdf.android.data.GlossaryEntry
import com.retainpdf.android.data.GlossaryRow

@Composable
fun GlossariesScreen(vm: AppViewModel) {
    val glossaries by vm.glossaries.collectAsState()
    var editTarget by remember { mutableStateOf<GlossaryRow?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { showCreate = true }) { Icon(Icons.Default.Add, "新建术语表") }
        },
    ) { padding ->
        if (glossaries.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Default.MenuBook, null, tint = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(8.dp))
                Text("还没有术语表", color = MaterialTheme.colorScheme.outline)
                Text("术语表在电脑版翻译时生效,这里编辑后同步回去", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
                items(glossaries, key = { it.glossaryId }) { glossary ->
                    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(glossary.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${glossary.entries.size} 条 · ${glossary.sourceLang.ifBlank { "?" }} → ${glossary.targetLang.ifBlank { "?" }}" +
                                        if (glossary.enabled) "" else " · 已停用",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.outline,
                                )
                            }
                            IconButton(onClick = { editTarget = glossary }) { Icon(Icons.Default.Edit, "编辑") }
                            IconButton(onClick = { vm.deleteGlossary(glossary.glossaryId) }) { Icon(Icons.Default.Delete, "删除") }
                        }
                    }
                }
            }
        }
    }
    if (showCreate) {
        GlossaryEditor(initial = null, onDismiss = { showCreate = false }) { name, source, target, enabled, entries ->
            vm.saveGlossary(null, name, source, target, enabled, entries)
            showCreate = false
        }
    }
    editTarget?.let { target ->
        GlossaryEditor(initial = target, onDismiss = { editTarget = null }) { name, source, lang, enabled, entries ->
            vm.saveGlossary(target.glossaryId, name, source, lang, enabled, entries)
            editTarget = null
        }
    }
}

@Composable
private fun GlossaryEditor(
    initial: GlossaryRow?,
    onDismiss: () -> Unit,
    onSave: (String, String, String, Boolean, List<GlossaryEntry>) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var sourceLang by remember { mutableStateOf(initial?.sourceLang ?: "en") }
    var targetLang by remember { mutableStateOf(initial?.targetLang ?: "zh") }
    var enabled by remember { mutableStateOf(initial?.enabled ?: true) }
    var entries by remember { mutableStateOf(initial?.entries ?: listOf(GlossaryEntry("", "", ""))) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新建术语表" else "编辑术语表") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = sourceLang, onValueChange = { sourceLang = it }, label = { Text("源语言") }, singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(value = targetLang, onValueChange = { targetLang = it }, label = { Text("目标语言") }, singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("启用", style = MaterialTheme.typography.labelSmall)
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                }
                Spacer(Modifier.height(12.dp))
                entries.forEachIndexed { index, entry ->
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = entry.source,
                            onValueChange = { value -> entries = entries.toMutableList().also { it[index] = entry.copy(source = value) } },
                            label = { Text("原文") }, singleLine = true, modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        OutlinedTextField(
                            value = entry.target,
                            onValueChange = { value -> entries = entries.toMutableList().also { it[index] = entry.copy(target = value) } },
                            label = { Text("译文") }, singleLine = true, modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { entries = entries.filterIndexed { i, _ -> i != index } }) {
                            Icon(Icons.Default.Delete, "删除条目")
                        }
                    }
                }
                TextButton(onClick = { entries = entries + GlossaryEntry("", "", "") }) {
                    Icon(Icons.Default.Add, null)
                    Text("加一条")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name.trim(), sourceLang.trim(), targetLang.trim(), enabled, entries.filter { it.source.isNotBlank() }) },
                enabled = name.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
