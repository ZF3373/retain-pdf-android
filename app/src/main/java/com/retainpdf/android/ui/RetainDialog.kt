package com.retainpdf.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * 弹窗不用系统的 Dialog 窗口:部分老系统(HarmonyOS 4.2)上独立窗口的
 * Surface 渲染成透明,内容直接叠在页面上。改为画在当前窗口里的全屏遮罩 + 卡片,
 * 外观与 Material AlertDialog 一致(28dp 圆角、paper 底、scrim 遮罩)。
 */
@Composable
fun RetainDialog(
    onDismiss: () -> Unit,
    title: String,
    confirmLabel: String?,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    dismissLabel: String = "取消",
    scrollContent: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val skin = LocalRetainColors.current
    BackHandler(onBack = onDismiss)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(min = 300.dp, max = 560.dp)
                .padding(24.dp)
                .shadow(12.dp, MaterialTheme.shapes.extraLarge)
                .clip(MaterialTheme.shapes.extraLarge)
                .background(skin.paper)
                .semantics { dialog() }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(24.dp),
        ) {
            ProvideTextStyle(MaterialTheme.typography.headlineSmall) {
                Text(title, color = skin.ink)
            }
            Spacer(Modifier.height(16.dp))
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = 520.dp)
                    .then(if (scrollContent) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            ) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(color = skin.ink)) {
                    content()
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                androidx.compose.material3.TextButton(onClick = onDismiss) { Text(dismissLabel) }
                if (confirmLabel != null) {
                    Spacer(Modifier.width(8.dp))
                    androidx.compose.material3.Button(onClick = onConfirm, enabled = confirmEnabled) { Text(confirmLabel) }
                }
            }
        }
    }
}
