package com.retainpdf.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private const val DIALOG_EXIT_MS = 150

/**
 * 弹窗的关闭过程:先播完收起过渡,再执行真正移除。
 * 保存或发送成功后要关闭的弹窗,拿 [dismiss] 关闭,过渡才不会被截断。
 */
class RetainDialogState {
    var closing by mutableStateOf(false)
        private set
    private var afterClose: (() -> Unit)? = null

    /** 未指定 [then] 时由弹窗在动画结束后调用 onDismiss。 */
    fun dismiss(then: (() -> Unit)? = null) {
        if (closing) return
        afterClose = then
        closing = true
    }

    internal fun finish(): (() -> Unit)? {
        closing = false
        return afterClose.also { afterClose = null }
    }
}

@Composable
fun rememberRetainDialogState(): RetainDialogState = remember { RetainDialogState() }

/**
 * 弹窗不用系统的 Dialog 窗口:部分老系统(HarmonyOS 4.2)上独立窗口的
 * Surface 渲染成透明,内容直接叠在页面上。改为画在当前窗口里的全屏遮罩 + 卡片,
 * 外观与 Material AlertDialog 一致(28dp 圆角、paper 底、scrim 遮罩)。
 *
 * 出现和消失都走短过渡:挂载后下一帧淡入,关闭时先播完收起过渡再真正移除。
 * 取消、返回键和点遮罩都会走收起过渡;确认按钮默认也会([closeOnConfirm])。
 * 确认后要留在原地等结果的弹窗,把 [closeOnConfirm] 关掉,成功后用 [RetainDialogState.dismiss] 关闭。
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
    state: RetainDialogState = rememberRetainDialogState(),
    dismissEnabled: Boolean = true,
    closeOnConfirm: Boolean = true,
    confirmTone: RetainTone = RetainTone.SOLID,
    maxWidth: Dp = 560.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val skin = LocalRetainColors.current
    var shown by remember { mutableStateOf(false) }
    val dismiss by rememberUpdatedState(onDismiss)
    val confirm by rememberUpdatedState(onConfirm)
    val canDismiss by rememberUpdatedState(dismissEnabled)
    fun requestDismiss() {
        if (canDismiss) state.dismiss()
    }
    LaunchedEffect(Unit) { shown = true }
    LaunchedEffect(state.closing) {
        if (!state.closing) return@LaunchedEffect
        delay(DIALOG_EXIT_MS.toLong())
        val then = state.finish()
        if (then != null) then() else if (canDismiss) dismiss()
    }
    BackHandler(onBack = { requestDismiss() })
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = shown && !state.closing,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(DIALOG_EXIT_MS)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { requestDismiss() },
                    ),
            )
        }
        AnimatedVisibility(
            visible = shown && !state.closing,
            modifier = Modifier.fillMaxSize().safeDrawingPadding(),
            enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.96f),
            exit = fadeOut(tween(DIALOG_EXIT_MS)) + scaleOut(tween(DIALOG_EXIT_MS), targetScale = 0.97f),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    Modifier
                        .widthIn(min = 300.dp, max = maxWidth)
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
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(color = skin.ink)) {
                            content()
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        RetainButton(dismissLabel, { requestDismiss() }, tone = RetainTone.GHOST)
                        if (confirmLabel != null) {
                            Spacer(Modifier.width(10.dp))
                            RetainButton(
                                confirmLabel,
                                { if (closeOnConfirm) state.dismiss { confirm() } else confirm() },
                                enabled = confirmEnabled,
                                tone = confirmTone,
                            )
                        }
                    }
                }
            }
        }
    }
}
