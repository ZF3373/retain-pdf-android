package com.retainpdf.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
internal fun BrushPanel(ink: ReaderInk, toast: (String) -> Unit) {
    val tools = ink.tools
    val brush = tools.brush
    BrushPreview(brush)
    InkSlider("压力灵敏度", brush.sensitivity) { tools.brush = brush.copy(sensitivity = it) }
    InkSlider("粗细", brush.width, brush.nib.minWidth, brush.nib.maxWidth, brush.widthLabel) {
        tools.brush = brush.copy(width = it)
    }
    InkSlider("笔画稳定", brush.stability) { tools.brush = brush.copy(stability = it) }
    InkSlider("出墨速度", brush.flow) { tools.brush = brush.copy(flow = it) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("颜色", color = InkText, fontSize = 14.sp)
        if (brush.color !in inkColors.values) {
            Spacer(Modifier.width(10.dp))
            Box(Modifier.size(18.dp).background(Color(brush.color), CircleShape))
            Text(hex(brush.color), Modifier.padding(start = 6.dp), fontSize = 12.sp, color = InkMuted)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        val side = (maxWidth / 5).coerceIn(36.dp, 44.dp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.SpaceBetween) { InkSwatches(ink, side, true) }
    }
    Spacer(Modifier.height(8.dp))
    OutlineAction("添加到笔盒") {
        val exists = brush in tools.presets
        tools.updatePresets(listOf(brush) + tools.presets)
        toast(if (exists) "这支笔已在笔盒中" else "已添加到笔盒")
    }
}

@Composable
private fun BrushPreview(brush: InkBrush) {
    // 用和纸面相同的采样及绘制逻辑，模拟从轻到重再提笔的一条曲线。
    val points = remember(brush) {
        val stroke = InkStrokeBuilder(brush, IntSize(240, 48), 1f)
        for (i in 0..60) {
            val t = i / 60f
            // 固定加入一小段手抖，拖动「笔画稳定」时可以直接比较同一轨迹。
            val tremor = 1.35f * sin(18 * PI * t).toFloat()
            val y = 24f - 9f * sin(4 * PI * t).toFloat() + tremor
            val pressure = 0.18f + 0.68f * sin(PI * t).toFloat()
            stroke.add(Offset(12f + 216f * t, y), i * 9L, pressure, end = i == 60)
        }
        stroke.points.toList()
    }
    Canvas(Modifier.fillMaxWidth().height(48.dp)) {
        val widthDp = brush.width * (if (brush.nib == Nib.HIGHLIGHTER) 0.02f else 0.08f)
        drawStroke(brush.strokeColor, widthDp.dp.toPx() / size.width, points)
    }
    val hint = when {
        brush.sensitivity == 0 -> "等宽书写 · 调高灵敏度可启用压感"
        brush.nib == Nib.PEN -> "轻按细，重按粗 · 无压感时慢写粗、快写细"
        brush.nib == Nib.PENCIL -> "铅笔粗细随力度轻微变化"
        else -> "荧光笔随笔压轻微变化，出墨控制浓淡"
    }
    Text(hint, Modifier.padding(bottom = 10.dp), color = InkMuted, fontSize = 12.sp)
}

@Composable
private fun OutlineAction(label: String, click: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(44.dp).clip(CircleShape).border(1.dp, InkBlue, CircleShape)
        .clickable(onClick = click), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = InkBlue)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InkSlider(
    label: String, value: Int, min: Int = 0, max: Int = 100,
    display: String = "$value%", onChange: (Int) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = InkText)
        Text(display, fontSize = 14.sp, color = InkMuted)
    }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Slider(value.toFloat(), { onChange(it.roundToInt()) },
            Modifier.fillMaxWidth().height(40.dp).semantics {
                contentDescription = label
                stateDescription = display
            },
            valueRange = min.toFloat()..max.toFloat(),
            thumb = {
                Box(Modifier.size(20.dp).shadow(3.dp, CircleShape).background(Color.White, CircleShape)
                    .padding(2.dp).background(InkBlue, CircleShape))
            },
            track = {
                Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                    val end = size.width * (value - min) / (max - min)
                    val y = center.y
                    drawLine(Color(0xffe4eaf2), Offset(0f, y), Offset(size.width, y), 4.dp.toPx(), StrokeCap.Round)
                    if (end > 0f) drawLine(InkBlue, Offset(0f, y), Offset(end, y), 4.dp.toPx(), StrokeCap.Round)
                    for (tick in 0..10) {
                        val x = size.width * tick / 10
                        drawCircle(if (x <= end) Color(0xffafd2ff) else Color(0xffacbacd),
                            1.35.dp.toPx(), Offset(x, y))
                    }
                }
            })
    }
    Spacer(Modifier.height(7.dp))
}

@Composable
internal fun BrushCase(ink: ReaderInk) {
    val tools = ink.tools
    if (tools.presets.isEmpty()) {
        Text("调整笔尖参数后，点「添加到笔盒」即可在这里复用。", color = InkMuted, fontSize = 14.sp)
    }
    for (brush in tools.presets) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable {
                ink.clearTemporary()
                tools.brush = brush
                tools.panel = null
            }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                IconPreview(brush)
                Column(Modifier.padding(start = 10.dp)) {
                    Text("${brush.nib.label} · ${brush.widthLabel}", color = InkText, fontSize = 14.sp)
                    Text("压感 ${brush.sensitivity} · 稳定 ${brush.stability} · 出墨 ${brush.flow}", fontSize = 11.sp, color = InkMuted)
                }
            }
            InkIcon(RetainIcons.Trash, "移出笔盒", tint = InkMuted, iconSize = 18.dp) {
                tools.updatePresets(tools.presets - brush)
            }
        }
    }
}

@Composable
private fun IconPreview(brush: InkBrush) {
    androidx.compose.material3.Icon(InkIcons.nib(brush.nib), null, Modifier.size(22.dp), tint = Color(brush.color))
}

private fun hex(color: Int) = String.format(Locale.ROOT, "#%06X", color and 0xffffff)

@Composable
internal fun CustomColor(ink: ReaderInk) {
    val tools = ink.tools
    var color by remember { mutableStateOf(Color(tools.brush.color)) }
    Row(Modifier.padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(color, CircleShape))
        Text(hex(color.toArgb()), Modifier.padding(start = 10.dp), color = InkMuted, fontSize = 14.sp)
    }
    fun channel(value: Float) = (value * 255).roundToInt()
    InkSlider("红", channel(color.red), max = 255, display = channel(color.red).toString()) { color = color.copy(red = it / 255f) }
    InkSlider("绿", channel(color.green), max = 255, display = channel(color.green).toString()) { color = color.copy(green = it / 255f) }
    InkSlider("蓝", channel(color.blue), max = 255, display = channel(color.blue).toString()) { color = color.copy(blue = it / 255f) }
    OutlineAction("使用此颜色") {
        ink.clearTemporary()
        tools.brush = tools.brush.copy(color = color.toArgb())
        tools.panel = InkPanel.BRUSH
    }
}
