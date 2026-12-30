package com.retainpdf.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookPane
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal data class ParagraphTarget(val page: Int, val pane: BookPane, val pair: ParagraphPair, val anchor: Offset) {
    val excerpt get() = pair[pane].excerpt
    val bilingual get() = pair.source.excerpt + "\n\n" + pair.translated.excerpt
}

internal enum class ParagraphAction { FAVORITE, NOTE, ASK, HIGHLIGHT }

private const val MENU_EXIT_MS = 120

/**
 * 放在 PDF 视窗内，不跟随 PDF 的缩放图层，也不覆盖右侧的对话。
 * 出现时淡入并轻微放大;关闭或点动作时先播完收起过渡,再执行关闭或动作。
 */
@Composable
internal fun ParagraphMenu(
    initial: ParagraphTarget, origin: Offset, onDismiss: () -> Unit,
    onAction: (ParagraphTarget, ParagraphAction) -> Unit,
) {
    val skin = LocalRetainColors.current
    val context = LocalContext.current
    var target by remember(initial) { mutableStateOf(initial) }
    var shown by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var afterClose by remember { mutableStateOf<(() -> Unit)?>(null) }
    val dismiss by rememberUpdatedState(onDismiss)
    val act by rememberUpdatedState(onAction)
    fun close(then: (() -> Unit)? = null) {
        if (closing) return
        afterClose = then
        closing = true
    }
    fun copy(text: String) {
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("论文摘录", text))
        close()
    }
    LaunchedEffect(Unit) { shown = true }
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        delay(MENU_EXIT_MS.toLong())
        val then = afterClose
        afterClose = null
        closing = false
        if (then != null) then() else dismiss()
    }
    BackHandler { close() }
    Box(Modifier.fillMaxSize().clickable(
        interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = { close() },
    ).padding(8.dp)) {
        Box(Modifier.layout { measurable, constraints ->
            val child = measurable.measure(constraints)
            val gap = 24.dp.roundToPx()
            val at = initial.anchor - origin - Offset(8.dp.toPx(), 8.dp.toPx())
            val top = at.y.roundToInt() - child.height - gap
            val y = if (top >= 0) top else at.y.roundToInt() + gap
            layout(constraints.maxWidth, constraints.maxHeight) {
                child.place((at.x.roundToInt() - child.width / 2).coerceIn(0, constraints.maxWidth - child.width),
                    y.coerceIn(0, constraints.maxHeight - child.height))
            }
        }) {
            AnimatedVisibility(
                visible = shown && !closing,
                enter = fadeIn(tween(140)) + scaleIn(tween(140), initialScale = 0.94f),
                exit = fadeOut(tween(MENU_EXIT_MS)) + scaleOut(tween(MENU_EXIT_MS), targetScale = 0.96f),
            ) {
                Column(
                    Modifier.width(352.dp).paperCard(skin, elevated = true)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (pane in BookPane.entries) {
                            RetainChip(pane.label, selected = pane == target.pane, onClick = { target = target.copy(pane = pane) })
                        }
                        Spacer(Modifier.weight(1f))
                        Text("第 ${target.page + 1} 页", fontSize = 12.sp, color = skin.muted)
                        RetainIconButton(RetainIcons.Close, "关闭段落菜单", { close() })
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        @Composable
                        fun action(label: String, icon: ImageVector, click: () -> Unit) {
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClick = click)
                                .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(icon, null, Modifier.size(19.dp), tint = skin.accent)
                                Text(label, color = skin.ink, fontSize = 12.sp)
                            }
                        }
                        action("复制", RetainIcons.Copy) { copy(target.excerpt) }
                        action("复制双语", RetainIcons.Compare) { copy(target.bilingual) }
                        if (target.pane == BookPane.SOURCE) {
                            action("高亮", InkIcons.Highlight) { close { act(target, ParagraphAction.HIGHLIGHT) } }
                        }
                        action("收藏", RetainIcons.BookmarkPlus) { close { act(target, ParagraphAction.FAVORITE) } }
                        action("笔记", RetainIcons.Edit) { close { act(target, ParagraphAction.NOTE) } }
                        action("询问 AI", RetainIcons.Message) { close { act(target, ParagraphAction.ASK) } }
                    }
                }
            }
        }
    }
}
