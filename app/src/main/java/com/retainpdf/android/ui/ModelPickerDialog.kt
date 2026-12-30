package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.core.ai.AiModel
import com.retainpdf.android.core.ai.AiModelList
import com.retainpdf.android.core.ai.AiProviders

internal class ModelPickerRequest(
    val currentModel: String,
    val protocol: String,
    val load: suspend () -> AiModelList,
    val onPick: (String) -> Unit,
    val onManual: () -> Unit,
)

@Composable
internal fun ModelPickerDialog(request: ModelPickerRequest, onDismiss: () -> Unit) {
    val skin = LocalRetainColors.current
    var attempt by remember { mutableIntStateOf(0) }
    // 请求只属于本次弹窗。关闭时取消协程，晚到的结果不会重新打开弹窗。
    var result by remember(attempt) { mutableStateOf<AiModelList?>(null) }
    LaunchedEffect(attempt) { result = request.load() }

    val response = result
    if (response != null && response.ok && response.models.isNotEmpty()) {
        ModelChoices(response, request.currentModel, onDismiss) {
            request.onPick(it)
            onDismiss()
        }
        return
    }

    RetainDialog(
        onDismiss = onDismiss,
        title = "选择模型",
        confirmLabel = if (response == null) null else "重试",
        onConfirm = { attempt++ },
    ) {
        if (response == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("正在拉取模型…")
            }
        } else {
            Text(response.summary, color = skin.ink)
            Spacer(Modifier.height(8.dp))
            val protocol = when (request.protocol) {
                AiProviders.PROTOCOL_ANTHROPIC -> "Anthropic"
                AiProviders.PROTOCOL_CHAT -> "OpenAI Chat"
                else -> "OpenAI Responses"
            }
            Text("当前协议为 $protocol，请确认与接口地址匹配。", color = skin.muted)
            RetainChip("手动填写模型名", selected = false, onClick = {
                onDismiss()
                request.onManual()
            })
        }
    }
}

internal fun List<AiModel>.filterModels(query: String, showAll: Boolean): List<AiModel> {
    val needle = query.trim()
    return filter {
        (showAll || it.kind == "chat") &&
            (it.id.contains(needle, ignoreCase = true) || it.displayName?.contains(needle, ignoreCase = true) == true)
    }
}

@Composable
private fun ModelChoices(
    result: AiModelList,
    currentModel: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val skin = LocalRetainColors.current
    var query by remember { mutableStateOf("") }
    var showAll by remember {
        mutableStateOf(result.chatCount == 0 || result.models.any { it.id == currentModel && it.kind != "chat" })
    }
    // 服务商返回的列表经常不包含表单里原先手填的模型。此时不能让确认按钮
    // 永久禁用，否则“拉取模型”仍然会把配置流程卡死。优先保留当前模型，
    // 否则选择第一个对话模型；列表只有其它类型时再选择第一项。
    val initialPick = remember(result.models, currentModel) {
        result.models.firstOrNull { it.id == currentModel }?.id
            ?: result.models.firstOrNull { it.kind == "chat" }?.id
            ?: result.models.firstOrNull()?.id
            ?: ""
    }
    var picked by remember(result.models, currentModel) { mutableStateOf(initialPick) }
    val visible = remember(result, query, showAll) { result.models.filterModels(query, showAll) }
    RetainDialog(
        onDismiss = onDismiss,
        title = "选择模型",
        confirmLabel = "使用该模型",
        confirmEnabled = visible.any { it.id == picked },
        onConfirm = { onPick(picked) },
        scrollContent = false,
    ) {
        // 只有列表滚动，标题和操作按钮固定。搜索和筛选在小屏、软键盘弹出时也可滚动到。
        LazyColumn(Modifier.fillMaxWidth()) {
            item {
                Text(result.summary, fontSize = 12.sp, color = skin.ok)
                Spacer(Modifier.height(8.dp))
                RetainSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索模型",
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(showAll, role = Role.Checkbox, onValueChange = { showAll = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RetainSwitch(checked = showAll, onCheckedChange = { showAll = it })
                    Spacer(Modifier.width(10.dp))
                    Text("显示全部（含向量、语音、图像等非对话模型）", fontSize = 12.sp, color = skin.muted)
                }
            }
            if (visible.isEmpty()) {
                item {
                    Text(
                        if (showAll) "没有匹配的模型，请更换搜索词。" else "没有匹配的对话模型，请更换搜索词或勾选「显示全部」。",
                        fontSize = 13.sp, color = skin.muted,
                    )
                }
            }
            items(visible, key = { it.id }) { model ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(picked == model.id, role = Role.RadioButton, onClick = { picked = model.id })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(18.dp).clip(CircleShape)
                                .border(
                                    1.8.dp,
                                    if (picked == model.id) skin.accent else skin.line,
                                    CircleShape,
                                ),
                        )
                        if (picked == model.id) {
                            Box(Modifier.size(9.dp).background(skin.accent, CircleShape))
                        }
                    }
                    Spacer(Modifier.width(10.dp))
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
}
