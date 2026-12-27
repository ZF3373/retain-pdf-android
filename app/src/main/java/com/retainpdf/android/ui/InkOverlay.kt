package com.retainpdf.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.retainpdf.android.data.InkEdit
import com.retainpdf.android.data.InkPoint
import com.retainpdf.android.data.InkStroke

internal data class InkSelection(val page: ReaderInk.InkSheet, val rect: Rect, val strokes: List<InkStroke>)

internal fun InkStroke.inside(rect: Rect): Boolean = points.all {
    it.x in rect.left..rect.right && it.y in rect.top..rect.bottom
}

private fun DrawScope.selectionBox(rect: Rect, scale: Float) {
    val top = Offset(rect.left * size.width, rect.top * size.height)
    val extent = androidx.compose.ui.geometry.Size(rect.width * size.width, rect.height * size.height)
    val unit = 1.dp.toPx() / scale
    drawRect(InkBlue.copy(alpha = 0.08f), top, extent)
    drawRect(InkBlue, top, extent, style = Stroke(1.5f * unit,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5 * unit, 4 * unit))))
}

private fun DrawScope.drawStroke(color: Int, width: Float, points: List<InkPoint>) {
    if (points.isEmpty()) return
    val page = IntSize(size.width.toInt(), size.height.toInt())
    val pen = Color(color)
    val pixels = width * size.width
    fun segments(opaque: Color) {
        var previous = points.first()
        if (points.size == 1) drawCircle(opaque, pixels * previous.pressure / 2f, previous.offset(page))
        for (index in 1 until points.size) {
            val point = points[index]
            drawLine(opaque, previous.offset(page), point.offset(page),
                pixels * (previous.pressure + point.pressure) / 2f, StrokeCap.Round)
            previous = point
        }
    }
    if (pen.alpha == 1f) return segments(pen)
    // 一整笔只混色一次，防止半透明笔画的采样点叠出一串深色圆点。
    val bounds = Rect(points.minOf { it.x } * size.width, points.minOf { it.y } * size.height,
        points.maxOf { it.x } * size.width, points.maxOf { it.y } * size.height).inflate(pixels + 1f)
    drawContext.canvas.withSaveLayer(bounds, Paint().apply { alpha = pen.alpha }) {
        segments(pen.copy(alpha = 1f))
    }
}

private class InkDraft {
    val points = mutableStateListOf<InkPoint>()
    var erased by mutableStateOf(emptySet<Int>())
    var cursor by mutableStateOf<Offset?>(null)
    var rect by mutableStateOf<Rect?>(null)

    fun clear() {
        points.clear()
        erased = emptySet()
        cursor = null
        rect = null
    }

    fun sample(position: Offset, size: IntSize, pressure: Float, action: InkAction, radius: Float,
               strokes: List<InkStroke>, brush: InkBrush, end: Boolean) {
        if (action == InkAction.ERASE) {
            val from = cursor ?: position
            cursor = position
            val hits = strokes.filter { it.seq !in erased && it.hit(from, position, size, radius) }
            if (hits.isNotEmpty()) erased = erased + hits.map { it.seq }
        } else if (action == InkAction.SELECT) {
            val point = position.inkPoint(size, pressure)
            if (points.isEmpty()) points.add(point)
            val start = points.first()
            rect = Rect(minOf(start.x, point.x), minOf(start.y, point.y), maxOf(start.x, point.x), maxOf(start.y, point.y))
        } else {
            val last = points.lastOrNull()
            val point = brush.filtered(last, position.inkPoint(size, pressure), end)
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
    widthPt: Int,
    scale: Float,
    transformPage: (Float, Offset) -> Unit,
) {
    LaunchedEffect(sheet) { sheet.load() }
    DisposableEffect(sheet) {
        sheet.attach()
        onDispose {
            sheet.attached = false
            if (ink.selection?.page == sheet) ink.selection = null
        }
    }
    val history = sheet.history ?: return
    val tools = ink.tools
    val brush = tools.brush
    val action = tools.action
    val stylusOnly = tools.stylusOnly
    val width = brush.relativeWidth(widthPt)
    val draft = remember(history, brush, action, stylusOnly) { InkDraft() }
    for (stroke in history.strokes) {
        val image = stroke.photo ?: continue
        val (a, b) = stroke.points
        BoxWithConstraints(Modifier.fillMaxSize()) {
            AsyncImage(image, "批注插图", Modifier.offset(maxWidth * a.x, maxHeight * a.y)
                .size(maxWidth * (b.x - a.x), maxHeight * (b.y - a.y)), contentScale = ContentScale.Fit)
        }
    }
    // 已完成的笔画单独缓存，移动笔尖只重绘当前这一笔。
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        for (stroke in history.strokes) {
            if (stroke.photo == null && stroke.seq !in draft.erased) drawStroke(stroke.color, stroke.width, stroke.points)
        }
    }
    if (!ink.enabled) return
    val pending = ink.photo
    if (pending != null) {
        Canvas(Modifier.fillMaxSize().pointerInput(pending, history) {
            detectTapGestures { at ->
                sheet.commit(InkEdit(listOf(pending.place(history.nextSeq, at, size)), erase = false))
                ink.photo = null
            }
        }) {}
        return
    }
    val zoom by rememberUpdatedState(scale)
    Canvas(Modifier.fillMaxSize().pointerInput(history, draft) {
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
                        sheet.activate()
                        active = pen.id
                        penInGesture = true
                        leftPage = false
                    } else if (!penInGesture && !stylusOnly) {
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
                            if (active != null) sheet.activate()
                        }
                    }
                    val change = event.changes.firstOrNull { it.id == active }
                    if (change == null) {
                        if (penInGesture) event.changes.forEach { it.consume() }
                        continue
                    }
                    if (change.isConsumed) break
                    event.changes.forEach { it.consume() }
                    if (!change.previousPressed) {
                        tools.panel = null
                        ink.selection = null
                    }
                    val gesture = if (change.type == PointerType.Eraser) InkAction.ERASE else action
                    val pressure = if (change.type == PointerType.Stylus && change.pressure > 0f) {
                        brush.pressure(change.pressure)
                    } else draft.points.lastOrNull()?.pressure ?: 1f

                    fun sample(position: Offset, end: Boolean = false) {
                        if (leftPage) return
                        leftPage = position.x !in 0f..size.width.toFloat() || position.y !in 0f..size.height.toFloat()
                        draft.sample(position, size, pressure, gesture, eraserRadius, history.strokes, brush, end || leftPage)
                    }
                    for (past in change.historical) sample(past.position)
                    sample(change.position, !change.pressed)
                    if (!change.pressed) {
                        if (gesture == InkAction.SELECT) {
                            draft.rect?.let { rect ->
                                ink.selection = InkSelection(sheet, rect, history.strokes.filter { it.inside(rect) })
                            }
                        } else if (gesture == InkAction.ERASE && draft.erased.isNotEmpty()) {
                            sheet.commit(InkEdit(history.strokes.filter { it.seq in draft.erased }, erase = true))
                        } else if (gesture == InkAction.DRAW && draft.points.isNotEmpty()) {
                            val stroke = InkStroke(history.nextSeq, brush.strokeColor, width, draft.points.toList())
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
        if (action == InkAction.DRAW) drawStroke(brush.strokeColor, width, draft.points)
        (draft.rect ?: ink.selection?.takeIf { it.page == sheet }?.rect)?.let { selectionBox(it, scale) }
        draft.cursor?.let { drawCircle(Color(0x556080A0), 12.dp.toPx() / scale, it) }
    }
}
