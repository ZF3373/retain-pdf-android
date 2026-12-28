package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.InkEdit

internal val InkCanvasColor = Color(0xffe8eef6)
internal val InkBlue = Color(0xff2478ef)
internal val InkMuted = Color(0xff68768b)
internal val InkText = Color(0xff28354a)
private val InkRed = Color(inkColors.getValue("红色"))

@Composable
internal fun InkIcon(
    icon: ImageVector, label: String, selected: Boolean = false, enabled: Boolean = true,
    side: Dp = 42.dp, iconSize: Dp = 22.dp, tint: Color = InkText, onClick: () -> Unit,
) {
    Box(Modifier.size(side).clip(RoundedCornerShape(12.dp)).semantics { contentDescription = label }
        .background(if (selected) InkRed.copy(alpha = 0.09f) else Color.Transparent)
        .selectable(selected, enabled, Role.Button, onClick), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(iconSize), tint = when {
            !enabled -> InkMuted.copy(alpha = 0.32f)
            selected -> InkRed
            else -> tint
        })
    }
}

private fun ReaderInk.selectAction(action: InkAction) {
    clearTemporary()
    tools.panel = null
    tools.action = if (tools.action == action) InkAction.DRAW else action
}

@Composable
internal fun InkHeader(
    ink: ReaderInk, sheet: ReaderInk.InkSheet?, media: InkMedia, page: Int, count: Int,
    jump: () -> Unit, finish: () -> Unit, onBack: () -> Unit, modes: @Composable () -> Unit,
) {
    val tools = ink.tools
    BoxWithConstraints(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 6.dp, vertical = 4.dp)) {
        val side = (maxWidth / 8).coerceIn(34.dp, 44.dp)
        val wide = maxWidth >= 790.dp
        val showPage = maxWidth >= 470.dp
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                InkIcon(RetainIcons.Back, "返回书架", side = side, onClick = onBack)
                InkIcon(InkIcons.Undo, "撤销", enabled = sheet?.history?.canUndo == true, side = side) { sheet?.undo() }
                InkIcon(InkIcons.Redo, "重做", enabled = sheet?.history?.canRedo == true, side = side) { sheet?.redo() }
                InkIcon(InkIcons.Camera, "拍照插图", side = side, onClick = media.camera)
                InkIcon(InkIcons.Frame, "框选", tools.action == InkAction.SELECT, side = side) {
                    ink.selectAction(InkAction.SELECT)
                }
                InkIcon(InkIcons.Mic, if (media.audio.recording) "停止录音" else "录音", media.audio.recording, side = side) {
                    if (media.audio.recording) media.audio.finish() else media.record(sheet?.page)
                }
                if (media.audio.recording) RecordingTime(media.audio)
            }
            if (showPage) {
                Text("${page + 1} / $count", Modifier.clip(CircleShape).clickable(onClick = jump)
                    .padding(horizontal = 12.dp, vertical = 9.dp), color = InkMuted, fontSize = 13.sp)
            }
            if (wide) {
                modes()
                Spacer(Modifier.width(12.dp))
            }
            InkIcon(RetainIcons.Edit, "完成书写", selected = true, side = side, onClick = finish)
            InkIcon(RetainIcons.BookOpen, "阅读模式", side = side, onClick = finish)
        }
    }
}

@Composable
internal fun InkToolbar(
    ink: ReaderInk, sheet: ReaderInk.InkSheet?, media: InkMedia, toast: (String) -> Unit,
    onSearch: () -> Unit, onBookmark: () -> Unit, onChat: () -> Unit, onJump: () -> Unit,
    onSelection: (PdfSelection) -> Unit,
    modes: @Composable () -> Unit,
) {
    val tools = ink.tools
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 8.dp)) {
        val side = ((maxHeight - 27.dp) / 14).coerceIn(36.dp, 44.dp)
        val needsModes = maxWidth < 790.dp
        Surface(Modifier.align(Alignment.CenterEnd).width(52.dp), shape = RoundedCornerShape(25.dp),
            color = Color.White, shadowElevation = 5.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                InkIcon(RetainIcons.More, "更多工具", tools.panel == InkPanel.MORE, side = side) { tools.toggle(InkPanel.MORE) }
                InkIcon(InkIcons.Frame, "框选笔迹", tools.action == InkAction.SELECT, side = side) {
                    ink.selectAction(InkAction.SELECT)
                }
                InkIcon(InkIcons.Eraser, "橡皮擦", tools.action == InkAction.ERASE, side = side) {
                    ink.selectAction(InkAction.ERASE)
                }
                for (nib in Nib.entries) {
                    InkIcon(InkIcons.nib(nib), nib.label, tools.action == InkAction.DRAW && tools.brush.nib == nib, side = side) {
                        ink.clearTemporary()
                        tools.select(nib)
                    }
                }
                InkIcon(InkIcons.Picture, "插入图片", ink.photo != null, side = side, onClick = media.picture)
                InkIcon(InkIcons.Box, "笔盒", tools.panel == InkPanel.BOX, side = side) { tools.toggle(InkPanel.BOX) }
                HorizontalDivider(Modifier.width(26.dp).padding(vertical = 6.dp), color = InkCanvasColor)
                InkSwatches(ink, side, false)
                InkIcon(RetainIcons.Plus, "自定义颜色", side = side, tint = InkBlue) { tools.toggle(InkPanel.COLOR) }
            }
        }
        val selected = ink.selection
        if (ink.photo != null || selected != null) {
            Surface(Modifier.align(Alignment.TopCenter).padding(end = 58.dp), shape = CircleShape,
                shadowElevation = 4.dp, color = Color.White) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val n = selected?.strokes?.size ?: 0
                    Text(when {
                        ink.photo != null -> "轻点纸面放置图片"
                        n == 0 -> "已框选页面区域"
                        else -> "已选 $n 项"
                    }, color = InkText, fontSize = 13.sp)
                    if (selected != null && !selected.rect.isEmpty) {
                        TextButton(onClick = {
                            val page = selected.page.page
                            onSelection(PdfSelection(page.pane, page.index, selected.rect))
                        }) { Text("询问 AI", color = InkBlue) }
                    }
                    if (selected != null && n > 0) {
                        InkIcon(RetainIcons.Trash, "删除所选", tint = InkRed) {
                            selected.page.commit(InkEdit(selected.strokes, erase = true))
                        }
                    }
                    InkIcon(RetainIcons.Close, "取消选择") { ink.clearTemporary() }
                }
            }
        }
        val panel = tools.panel ?: return@BoxWithConstraints
        val title = when (panel) {
            InkPanel.BRUSH -> tools.brush.nib.label
            InkPanel.BOX -> "笔盒"
            InkPanel.MORE -> "更多工具"
            InkPanel.COLOR -> "自定义颜色"
            InkPanel.AUDIO -> "本页录音"
        }
        Surface(Modifier.align(Alignment.CenterEnd).padding(end = 64.dp).width(304.dp),
            shape = RoundedCornerShape(22.dp), color = Color.White, shadowElevation = 9.dp) {
            key(panel) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (panel == InkPanel.BRUSH) {
                            Icon(InkIcons.nib(tools.brush.nib), null, Modifier.size(24.dp), tint = InkRed)
                            Spacer(Modifier.width(9.dp))
                        }
                        Text(title, Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = InkText)
                        InkIcon(RetainIcons.Close, "收起面板", side = 34.dp, iconSize = 18.dp, tint = InkMuted) { tools.panel = null }
                    }
                    Spacer(Modifier.height(10.dp))
                    when (panel) {
                        InkPanel.BRUSH -> BrushPanel(ink, toast)
                        InkPanel.BOX -> BrushCase(ink)
                        InkPanel.COLOR -> CustomColor(ink)
                        InkPanel.AUDIO -> AudioPanel(media.audio, sheet?.page)
                        InkPanel.MORE -> {
                            if (needsModes) {
                                Box(Modifier.horizontalScroll(rememberScrollState())) { modes() }
                            }
                            MenuRow(if (tools.stylusOnly) RetainIcons.Check else InkIcons.Pen, "仅触控笔") {
                                tools.stylusOnly = !tools.stylusOnly
                                tools.panel = null
                                toast(if (tools.stylusOnly) "仅触控笔书写，手指翻页" else "可用手指和普通电容笔书写")
                            }
                            MenuRow(InkIcons.Mic, "本页录音") { tools.panel = InkPanel.AUDIO }
                            MenuRow(RetainIcons.File, "跳转页码") { tools.panel = null; onJump() }
                            MenuRow(RetainIcons.Search, "搜索与书签") { tools.panel = null; onSearch() }
                            MenuRow(RetainIcons.BookmarkPlus, "收藏本页") { tools.panel = null; onBookmark() }
                            MenuRow(RetainIcons.Message, "AI 问答") { tools.panel = null; onChat() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = InkBlue)
        Spacer(Modifier.width(10.dp))
        Text(label, color = InkText, fontSize = 14.sp)
    }
}

@Composable
internal fun InkSwatches(ink: ReaderInk, side: Dp, panel: Boolean) {
    val tools = ink.tools
    for ((name, value) in inkColors) {
        val selected = tools.action == InkAction.DRAW && tools.brush.color == value
        val color = Color(value)
        Box(Modifier.size(side).clip(CircleShape)
            .semantics { contentDescription = if (panel) "面板$name" else name }
            .selectable(selected, role = Role.RadioButton) {
                ink.clearTemporary()
                tools.brush = tools.brush.copy(color = value)
                if (!panel) tools.panel = null
            }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(if (panel) 36.dp else 31.dp)
                .border(1.8.dp, if (selected) color else Color.Transparent, CircleShape)
                .padding(4.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                if (selected) Icon(RetainIcons.Check, null, Modifier.size(17.dp), tint = Color.White)
            }
        }
    }
}
