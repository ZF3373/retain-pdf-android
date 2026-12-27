package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val penColors = listOf(
    "蓝色" to InkTool().color, "黑色" to 0xff181b20.toInt(),
    "红色" to 0xffd1313d.toInt(), "绿色" to 0xff168058.toInt(),
)

@Composable
internal fun InkToolbar(ink: ReaderInk, listState: LazyListState) {
    val skin = LocalRetainColors.current
    val tool = ink.tool
    val sheet by remember(ink, listState) {
        derivedStateOf {
            ink.target { page ->
                listState.layoutInfo.visibleItemsInfo.any { it.index == page }
            }
        }
    }
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        InkButton("画笔", !tool.eraser) { ink.tool = tool.copy(eraser = false) }
        InkButton("橡皮擦", tool.eraser) { ink.tool = tool.copy(eraser = true) }
        InkButton("撤销", enabled = sheet?.history?.canUndo == true) { sheet?.undo() }
        InkButton("重做", enabled = sheet?.history?.canRedo == true) { sheet?.redo() }
        InkButton("仅触控笔", tool.stylusOnly) { ink.tool = tool.copy(stylusOnly = !tool.stylusOnly) }
        for ((label, color) in penColors) {
            val selected = tool.color == color && !tool.eraser
            Box(
                Modifier.size(36.dp).clip(CircleShape).semantics { contentDescription = label }
                    .selectable(selected, role = Role.RadioButton) { ink.tool = tool.copy(color = color, eraser = false) }
                    .padding(4.dp).border(2.dp, if (selected) skin.accent else Color.Transparent, CircleShape)
                    .padding(5.dp).background(Color(color), CircleShape),
            )
        }
        for ((label, width) in listOf("细" to 0.0016f, "中" to 0.003f, "粗" to 0.0055f)) {
            InkButton(label, !tool.eraser && tool.width == width) { ink.tool = tool.copy(width = width, eraser = false) }
        }
        Text(if (tool.stylusOnly) "笔书写，手指翻页" else "支持普通电容笔和手指", fontSize = 12.sp, color = skin.muted)
    }
}

@Composable
private fun InkButton(label: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val skin = LocalRetainColors.current
    Text(
        label, fontSize = 13.sp, color = when {
            !enabled -> skin.muted.copy(alpha = 0.45f)
            selected -> skin.accent
            else -> skin.ink
        },
        modifier = Modifier.clip(CircleShape)
            .background(if (selected) skin.accentWeak else Color.Transparent)
            .selectable(selected, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}
