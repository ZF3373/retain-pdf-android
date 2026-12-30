package com.retainpdf.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import com.retainpdf.android.data.GlossaryEntry
import com.retainpdf.android.data.GlossaryRow

@Composable
fun GlossariesScreen(vm: AppViewModel, bottomBar: @Composable BoxScope.() -> Unit = {}) {
    val glossaries by vm.glossaries.collectAsState()
    var editTarget by remember { mutableStateOf<GlossaryRow?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    val skin = LocalRetainColors.current
    RetainListWithFab(bottomBar, "新建术语表", { showCreate = true }) { bottomInset ->
        if (glossaries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(RetainIcons.Glossary, "还没有术语表", "术语表在电脑版翻译时生效,这里编辑后同步回去")
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = bottomInset),
            ) {
                items(glossaries, key = { it.glossaryId }) { glossary ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).paperCard(skin)) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(glossary.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (!glossary.editable) "词条格式暂不支持，请在电脑版编辑" else
                                        "${glossary.entries.size} 条 · ${glossary.sourceLang.ifBlank { "?" }} → ${glossary.targetLang.ifBlank { "?" }}" +
                                        if (glossary.enabled) "" else " · 已停用",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = skin.muted,
                                )
                            }
                            RetainIconButton(RetainIcons.Edit, "编辑", { editTarget = glossary }, enabled = glossary.editable)
                            RetainIconButton(RetainIcons.Trash, "删除", { vm.deleteGlossary(glossary.glossaryId) }, tone = RetainTone.DANGER)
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
    RetainDialog(
        onDismiss = onDismiss,
        title = if (initial == null) "新建术语表" else "编辑术语表",
        confirmLabel = "保存",
        onConfirm = { onSave(name.trim(), sourceLang.trim(), targetLang.trim(), enabled, entries.filter { it.source.isNotBlank() }) },
        confirmEnabled = name.isNotBlank(),
    ) {
        Column {
                RetainField(value = name, onValueChange = { name = it }, label = "名称", modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RetainField(value = sourceLang, onValueChange = { sourceLang = it }, label = "源语言", modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    RetainField(value = targetLang, onValueChange = { targetLang = it }, label = "目标语言", modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("启用", style = MaterialTheme.typography.labelSmall)
                        RetainSwitch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                }
                Spacer(Modifier.height(12.dp))
                entries.forEachIndexed { index, entry ->
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RetainField(
                            value = entry.source,
                            onValueChange = { value -> entries = entries.toMutableList().also { it[index] = entry.copy(source = value) } },
                            label = "原文", modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        RetainField(
                            value = entry.target,
                            onValueChange = { value -> entries = entries.toMutableList().also { it[index] = entry.copy(target = value) } },
                            label = "译文", modifier = Modifier.weight(1f),
                        )
                        RetainIconButton(RetainIcons.Trash, "删除条目", {
                            entries = entries.filterIndexed { i, _ -> i != index }
                        }, tone = RetainTone.DANGER)
                    }
                    RetainField(
                        value = entry.note,
                        onValueChange = { value -> entries = entries.toMutableList().also { it[index] = entry.copy(note = value) } },
                        label = "原句或备注", modifier = Modifier.fillMaxWidth(), maxLines = 4,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                RetainChip("加一条", selected = false, icon = RetainIcons.Plus, onClick = { entries = entries + GlossaryEntry("", "", "") })
        }
    }
}
