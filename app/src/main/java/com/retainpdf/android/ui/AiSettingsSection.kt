package com.retainpdf.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.core.ai.AiModelList
import com.retainpdf.android.core.ai.AiProviders

/**
 * 设置 → AI 接口:与电脑版「接口设置」同一套服务商名单(Qwen / DeepSeek /
 * Anthropic / OpenAI / 智谱 / OpenCode Go / 自定义),Key 只存本机、不参与同步。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSettingsSection(vm: AppViewModel) {
    val skin = LocalRetainColors.current
    val saved by vm.aiSettings.collectAsState()
    val testing by vm.aiTesting.collectAsState()
    val fetching by vm.aiFetchingModels.collectAsState()
    val fetched by vm.aiModelList.collectAsState()
    var provider by remember(saved.provider) { mutableStateOf(saved.provider) }
    var baseUrl by remember(saved.provider) { mutableStateOf(saved.baseUrl) }
    var model by remember(saved.provider) { mutableStateOf(saved.model) }
    var protocol by remember(saved.provider) { mutableStateOf(saved.protocol) }
    var apiKey by remember { mutableStateOf("") }
    val definition = AiProviders.byId(provider)

    Column(Modifier.fillMaxWidth().paperCard(skin).padding(16.dp)) {
        Text("AI 接口", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = skin.ink)
        Spacer(Modifier.height(4.dp))
        Text(
            "与电脑版相同的服务商与协议。API Key 只存这台平板、不同步出去;对话内容会通过同步文件夹与电脑版互通。",
            fontSize = 11.5.sp, color = skin.muted,
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AiProviders.ALL.forEach { option ->
                FilterChip(
                    selected = provider == option.id,
                    onClick = {
                        provider = option.id
                        baseUrl = ""
                        model = option.defaultModel
                        protocol = option.protocol
                    },
                    label = { Text(option.label) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text(if (saved.hasKey && provider == saved.provider) "API Key(已保存,留空不改)" else "API Key") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("接口地址") },
                placeholder = { Text(definition.baseUrl.ifBlank { "https://…/v1" }) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("模型") },
                placeholder = { Text(definition.defaultModel.ifBlank { "模型名" }) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("协议", fontSize = 12.sp, color = skin.muted)
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = protocol != AiProviders.PROTOCOL_ANTHROPIC,
                onClick = { protocol = AiProviders.PROTOCOL_RESPONSES },
                label = { Text("OpenAI Responses") },
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = protocol == AiProviders.PROTOCOL_ANTHROPIC,
                onClick = { protocol = AiProviders.PROTOCOL_ANTHROPIC },
                label = { Text("Anthropic") },
            )
        }
        if (AiProviders.isZhipuBaseUrl(baseUrl.ifBlank { definition.baseUrl }) && protocol != AiProviders.PROTOCOL_ANTHROPIC) {
            Spacer(Modifier.height(4.dp))
            Text("智谱接口没有 /responses,自动走 OpenAI chat 格式(与电脑版一致)。", fontSize = 11.sp, color = skin.muted)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { vm.saveAiSettings(provider, baseUrl, model.ifBlank { definition.defaultModel }, protocol, apiKey.ifBlank { null }) },
                enabled = model.isNotBlank() || definition.defaultModel.isNotBlank(),
            ) { Text("保存设置") }
            OutlinedButton(
                onClick = { vm.testAiConnection(provider, baseUrl, model.ifBlank { definition.defaultModel }, protocol, apiKey.ifBlank { null }) },
                enabled = !testing && (apiKey.isNotBlank() || saved.hasKey),
            ) { Text(if (testing) "检测中…" else "检测接口") }
            OutlinedButton(
                onClick = { vm.fetchAiModels(provider, baseUrl, protocol, apiKey.ifBlank { null }) },
                enabled = !fetching && (apiKey.isNotBlank() || saved.hasKey),
            ) { Text(if (fetching) "拉取中…" else "拉取模型") }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (saved.ready) "已配置好,到「AI 问答」页开始提问。" else "填好 API Key 与模型后保存,即可在「AI 问答」页提问。",
            fontSize = 11.sp, color = if (saved.ready) skin.ok else skin.muted,
        )
    }
    val result = fetched
    if (result != null && result.ok) {
        ModelPickerDialog(
            result = result,
            currentModel = model,
            onDismiss = { vm.dismissAiModels() },
            onPick = { picked ->
                model = picked
                vm.dismissAiModels()
            },
        )
    }
}

/** 从服务商拉到的模型里挑一个:默认只列对话模型,可搜索、可显示全部。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelPickerDialog(
    result: AiModelList,
    currentModel: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val skin = LocalRetainColors.current
    var query by remember { mutableStateOf("") }
    var showAll by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(currentModel.takeIf { id -> result.models.any { it.id == id } } ?: "") }
    val needle = query.trim().lowercase()
    val visible = result.models.filter { model ->
        (showAll || model.kind == "chat") &&
            (needle.isEmpty() || model.id.lowercase().contains(needle) ||
                (model.displayName ?: "").lowercase().contains(needle))
    }
    RetainDialog(
        onDismiss = onDismiss,
        title = "选择模型",
        confirmLabel = "使用该模型",
        confirmEnabled = picked.isNotBlank(),
        onConfirm = { onPick(picked) },
    ) {
        Text(result.summary, fontSize = 12.sp, color = skin.ok)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("搜索模型") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth().clickable { showAll = !showAll },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = showAll, onCheckedChange = { showAll = it })
            Text("显示全部(含向量、语音、画图等非对话模型)", fontSize = 12.sp, color = skin.muted)
        }
        Spacer(Modifier.height(4.dp))
        if (visible.isEmpty()) {
            Text("没有匹配的模型,换个关键词或勾选「显示全部」。", fontSize = 12.sp, color = skin.muted)
        }
        visible.forEach { model ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { picked = model.id }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.RadioButton(selected = picked == model.id, onClick = { picked = model.id })
                Spacer(Modifier.width(4.dp))
                Column(Modifier.weight(1f)) {
                    Text(model.id, fontSize = 13.sp, color = skin.ink)
                    val caption = listOfNotNull(
                        model.displayName,
                        if (model.kind == "other") "非对话模型" else null,
                    ).joinToString(" · ")
                    if (caption.isNotBlank()) Text(caption, fontSize = 11.sp, color = skin.muted)
                }
            }
        }
    }
}
