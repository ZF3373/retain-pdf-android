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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.core.ai.AiProviders

/**
 * 设置 → AI 接口:与电脑版「接口设置」同一套服务商名单(Qwen / DeepSeek /
 * Anthropic / OpenAI / 智谱 / OpenCode Go / 自定义),Key 只存本机、不参与同步。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiSettingsSection(vm: AppViewModel, onShowModels: (ModelPickerRequest) -> Unit) {
    val skin = LocalRetainColors.current
    val saved by vm.aiSettings.collectAsState()
    val testing by vm.aiTesting.collectAsState()
    var provider by remember(saved.provider) { mutableStateOf(saved.provider) }
    var baseUrl by remember(saved.provider) { mutableStateOf(saved.baseUrl) }
    var model by remember(saved.provider) { mutableStateOf(saved.model) }
    var protocol by remember(saved.provider) { mutableStateOf(saved.protocol) }
    var apiKey by remember { mutableStateOf("") }
    val definition = AiProviders.byId(provider)
    val hasKey = apiKey.isNotBlank() || (saved.hasKey && provider == saved.provider)
    val effectiveModel = model.trim().ifBlank { definition.defaultModel }
    val modelFocus = remember { FocusRequester() }
    var focusModel by remember { mutableStateOf(false) }
    if (focusModel) {
        LaunchedEffect(Unit) {
            modelFocus.requestFocus()
            focusModel = false
        }
    }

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
                RetainChip(
                    option.label,
                    selected = provider == option.id,
                    onClick = {
                        provider = option.id
                        baseUrl = ""
                        model = option.defaultModel
                        protocol = option.protocol
                    },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        RetainField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = if (saved.hasKey && provider == saved.provider) "API Key(已保存,留空不改)" else "API Key",
            modifier = Modifier.fillMaxWidth(),
            password = true,
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            RetainField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = "接口地址",
                placeholder = definition.baseUrl.ifBlank { "https://…/v1" },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            RetainField(
                value = model,
                onValueChange = { model = it },
                label = "模型",
                placeholder = definition.defaultModel.ifBlank { "模型名" },
                modifier = Modifier.weight(1f).focusRequester(modelFocus),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("协议", fontSize = 12.sp, color = skin.muted)
            RetainChip(
                "OpenAI Responses",
                selected = protocol != AiProviders.PROTOCOL_ANTHROPIC,
                onClick = { protocol = AiProviders.PROTOCOL_RESPONSES },
            )
            RetainChip(
                "Anthropic",
                selected = protocol == AiProviders.PROTOCOL_ANTHROPIC,
                onClick = { protocol = AiProviders.PROTOCOL_ANTHROPIC },
            )
        }
        if (AiProviders.isZhipuBaseUrl(baseUrl.ifBlank { definition.baseUrl }) && protocol != AiProviders.PROTOCOL_ANTHROPIC) {
            Spacer(Modifier.height(4.dp))
            Text("智谱接口没有 /responses,自动走 OpenAI chat 格式(与电脑版一致)。", fontSize = 11.sp, color = skin.muted)
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RetainButton(
                "保存设置",
                onClick = { vm.saveAiSettings(provider, baseUrl, effectiveModel, protocol, apiKey.ifBlank { null }) },
                enabled = effectiveModel.isNotBlank(),
            )
            RetainButton(
                if (testing) "检测中…" else "检测接口",
                onClick = { vm.testAiConnection(provider, baseUrl, effectiveModel, protocol, apiKey.ifBlank { null }) },
                enabled = !testing && hasKey && effectiveModel.isNotBlank(),
                tone = RetainTone.TONAL,
            )
            RetainButton(
                "拉取模型",
                onClick = {
                    onShowModels(
                        ModelPickerRequest(
                            currentModel = effectiveModel,
                            protocol = protocol,
                            load = { vm.fetchAiModels(provider, baseUrl, protocol, apiKey.ifBlank { null }) },
                            onPick = { model = it },
                            onManual = { focusModel = true },
                        ),
                    )
                },
                enabled = hasKey,
                tone = RetainTone.TONAL,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (saved.ready) "已配置好,到「AI 问答」页开始提问。" else "填好 API Key 与模型后保存,即可在「AI 问答」页提问。",
            fontSize = 11.sp, color = if (saved.ready) skin.ok else skin.muted,
        )
    }
}
