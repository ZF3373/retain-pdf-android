package com.retainpdf.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.InkEdit
import com.retainpdf.android.data.InkPoint
import com.retainpdf.android.data.InkStroke

private fun DrawScope.drawStroke(color: Int, width: Float, points: List<InkPoint>) {
    if (points.isEmpty()) return
    val page = IntSize(size.width.toInt(), size.height.toInt())
    val pen = Color(color)
    val pixels = width * size.width
    var previous = points.first()
    if (points.size == 1) drawCircle(pen, pixels * previous.pressure / 2f, previous.offset(page))
    for (index in 1 until points.size) {
        val point = points[index]
        drawLine(pen, previous.offset(page), point.offset(page),
            pixels * (previous.pressure + point.pressure) / 2f, StrokeCap.Round)
        previous = point
    }
}

private class InkDraft {
    val points = mutableStateListOf<InkPoint>()
    var erased by mutableStateOf(emptySet<Int>())
    var cursor by mutableStateOf<Offset?>(null)

    fun clear() {
        points.clear()
        erased = emptySet()
        cursor = null
    }

    fun sample(position: Offset, size: IntSize, pressure: Float, eraser: Boolean, radius: Float, strokes: List<InkStroke>) {
        if (eraser) {
            val from = cursor ?: position
            cursor = position
            val hits = strokes.filter { it.seq !in erased && it.hit(from, position, size, radius) }
            if (hits.isNotEmpty()) erased = erased + hits.map { it.seq }
        } else {
            val point = position.inkPoint(size, pressure)
            val last = points.lastOrNull()
            if (last == null || last.x != point.x || last.y != point.y) points.add(point)
        }
    }
}

private val PointerType.pen get() = this == PointerType.Stylus || this == PointerType.Eraser

// 普通电容笔通常和手指一样上报为 Touch，部分驱动会使用 Unknown。鼠标仍然
// 保持独立，不进入批注输入路径。
private val PointerType.touchLike get() = this == PointerType.Touch || this == PointerType.Unknown

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun InkOverlay(
    ink: ReaderInk,
    sheet: ReaderInk.InkSheet,
    scale: Float,
    transformPage: (Float, Offset) -> Unit,
) {
    LaunchedEffect(sheet) { sheet.load() }
    DisposableEffect(sheet) {
        sheet.attached = true
        onDispose { sheet.attached = false }
    }
    val history = sheet.history ?: return
    val tool = ink.tool
    val draft = remember(history, tool) { InkDraft() }
    // 已完成的笔画单独缓存，移动笔尖只重绘当前这一笔。
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        for (stroke in history.strokes) {
            if (stroke.seq !in draft.erased) drawStroke(stroke.color, stroke.width, stroke.points)
        }
    }
    if (!ink.enabled) return
    val zoom by rememberUpdatedState(scale)
    Canvas(Modifier.fillMaxSize().pointerInput(history, tool) {
        awaitEachGesture {
            val eraserRadius = 12.dp.toPx() / zoom
            var active: PointerId? = null
            var leftPage = false
            var penInGesture = false
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pen = event.changes.firstOrNull { it.type.pen && it.pressed && !it.previousPressed }
                    if (pen != null) {
                        // 掌侧先碰到屏幕时，丢弃未完成的触摸笔迹，优先跟踪笔尖。
                        draft.clear()
                        sheet.select()
                        active = pen.id
                        penInGesture = true
                        leftPage = false
                    } else if (!penInGesture && !tool.stylusOnly) {
                        // 单指书写已消费过移动事件，父层的 transformable 不会再接管这次手势。
                        if (event.changes.size > 1) {
                            active = null
                            draft.clear()
                            if (event.changes.count { it.pressed && it.previousPressed } >= 2) {
                                transformPage(event.calculateZoom(), event.calculatePan() * zoom)
                            }
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        if (active == null) {
                            active = event.changes.singleOrNull {
                                it.type.touchLike && it.pressed && !it.previousPressed
                            }?.id
                            if (active != null) sheet.select()
                        }
                    }
                    val change = event.changes.firstOrNull { it.id == active }
                    if (change == null) {
                        if (penInGesture) event.changes.forEach { it.consume() }
                        continue
                    }
                    if (change.isConsumed) break
                    event.changes.forEach { it.consume() }
                    val erase = tool.eraser || change.type == PointerType.Eraser
                    val pressure = if (change.type == PointerType.Stylus && change.pressure > 0f) {
                        (0.45f + change.pressure).coerceAtMost(1.6f)
                    } else draft.points.lastOrNull()?.pressure ?: 1f

                    fun sample(position: Offset) {
                        if (leftPage) return
                        leftPage = position.x !in 0f..size.width.toFloat() || position.y !in 0f..size.height.toFloat()
                        draft.sample(position, size, pressure, erase, eraserRadius, history.strokes)
                    }
                    for (past in change.historical) sample(past.position)
                    sample(change.position)
                    if (!change.pressed) {
                        if (erase && draft.erased.isNotEmpty()) {
                            sheet.commit(InkEdit(history.strokes.filter { it.seq in draft.erased }, erase = true))
                        } else if (!erase && draft.points.isNotEmpty()) {
                            val stroke = InkStroke(history.nextSeq, tool.color, tool.width, draft.points.toList())
                            sheet.commit(InkEdit(listOf(stroke), erase = false))
                        }
                        // 手掌可能一直贴着屏幕。继续接收下一次笔尖按下，不能等所有触点离开。
                        active = null
                        draft.clear()
                    }
                } while (event.changes.any { it.pressed })
            } finally {
                draft.clear()
            }
        }
    }) {
        drawStroke(tool.color, tool.width, draft.points)
        draft.cursor?.let { drawCircle(Color(0x556080A0), 12.dp.toPx() / scale, it) }
    }
}
