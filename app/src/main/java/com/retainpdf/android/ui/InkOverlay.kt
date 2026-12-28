package com.retainpdf.android.ui

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.motionEventSpy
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

internal fun DrawScope.selectionBox(rect: Rect, scale: Float) {
    val top = Offset(rect.left * size.width, rect.top * size.height)
    val extent = androidx.compose.ui.geometry.Size(rect.width * size.width, rect.height * size.height)
    val unit = 1.dp.toPx() / scale
    drawRect(InkBlue.copy(alpha = 0.08f), top, extent)
    drawRect(InkBlue, top, extent, style = Stroke(1.5f * unit,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5 * unit, 4 * unit))))
}

internal fun DrawScope.drawStroke(color: Int, width: Float, points: List<InkPoint>) {
    if (points.isEmpty()) return
    val page = IntSize(size.width.toInt(), size.height.toInt())
    val pen = Color(color)
    val radius = width * size.width / 2f
    val first = points.first()
    var a = first.offset(page)
    var ra = radius * first.pressure
    if (points.size == 1) return drawCircle(pen, ra, a)
    val path = Path()
    if (points.all { it.pressure == first.pressure }) {
        path.moveTo(a.x, a.y)
        for (i in 1 until points.size) {
            val b = points[i].offset(page)
            path.lineTo(b.x, b.y)
        }
        return drawPath(path, pen, style = Stroke(2f * ra, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    // 同向的梯形和圆形用非零环绕规则一次填色。半透明笔迹在接缝和自交处不会叠深。
    path.addOval(Rect(a, ra), Path.Direction.Clockwise)
    for (i in 1 until points.size) {
        val point = points[i]
        val b = point.offset(page)
        val rb = radius * point.pressure
        if (a != b) {
            val delta = b - a
            val normal = Offset(-delta.y, delta.x) / delta.getDistance()
            val u = normal * ra
            val v = normal * rb
            path.moveTo(a.x - u.x, a.y - u.y)
            path.lineTo(b.x - v.x, b.y - v.y)
            path.lineTo(b.x + v.x, b.y + v.y)
            path.lineTo(a.x + u.x, a.y + u.y)
            path.close()
        }
        path.addOval(Rect(b, rb), Path.Direction.Clockwise)
        a = b
        ra = rb
    }
    drawPath(path, pen)
}

// Compose 的 HistoricalChange 只带位置和时间。批量派发时从同一帧补回每个点的笔压，
// 只复制数值，不持有系统回收的 MotionEvent，也不接管手势。
private class PenHistory {
    private var samples = FloatArray(0)
    private var count = 0
    private var time = 0L

    fun capture(event: MotionEvent) {
        count = 0
        if (event.historySize == 0) return
        val pen = (0 until event.pointerCount).firstOrNull {
            event.getToolType(it) == MotionEvent.TOOL_TYPE_STYLUS
        } ?: return
        count = event.historySize
        time = event.eventTime
        if (samples.size < count) samples = FloatArray(count)
        for (i in 0 until count) samples[i] = event.getHistoricalPressure(pen, i)
    }

    fun pressure(eventTime: Long, index: Int): Float? =
        if (eventTime == time && index < count) samples[index] else null
}

private class InkDraft {
    var stroke by mutableStateOf<InkStrokeBuilder?>(null)
    private var anchor: InkPoint? = null
    var erased by mutableStateOf(emptySet<Int>())
    var cursor by mutableStateOf<Offset?>(null)
    var rect by mutableStateOf<Rect?>(null)

    fun clear() {
        stroke = null
        anchor = null
        erased = emptySet()
        cursor = null
        rect = null
    }

    fun sample(position: Offset, size: IntSize, time: Long, pressure: Float?, action: InkAction, radius: Float,
               strokes: List<InkStroke>, brush: InkBrush, pxPerDp: Float, end: Boolean) {
        if (action == InkAction.ERASE) {
            val from = cursor ?: position
            cursor = position
            val hits = strokes.filter { it.seq !in erased && it.hit(from, position, size, radius) }
            if (hits.isNotEmpty()) erased = erased + hits.map { it.seq }
        } else if (action == InkAction.SELECT) {
            val point = position.inkPoint(size, 1f)
            val start = anchor ?: point.also { anchor = it }
            rect = Rect(minOf(start.x, point.x), minOf(start.y, point.y), maxOf(start.x, point.x), maxOf(start.y, point.y))
        } else {
            val builder = stroke ?: InkStrokeBuilder(brush, size, pxPerDp).also { stroke = it }
            builder.add(position, time, pressure, end)
        }
    }
}

internal val PointerType.pen get() = this == PointerType.Stylus || this == PointerType.Eraser

// 普通电容笔通常和手指一样上报为 Touch，部分驱动会使用 Unknown。鼠标仍然
// 保持独立，不进入批注输入路径。
internal val PointerType.touchLike get() = this == PointerType.Touch || this == PointerType.Unknown

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun InkOverlay(
    ink: ReaderInk,
    sheet: ReaderInk.InkSheet,
    widthPt: Int,
    scale: Float,
    transformPage: (Float, Offset) -> Float,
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
    val penHistory = remember { PenHistory() }
    Canvas(Modifier.fillMaxSize().motionEventSpy(penHistory::capture).pointerInput(history, draft) {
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
                        // 列表在 Initial 阶段接管双指操作。两指可能在不同页，本页只收到一个触点。
                        if (event.changes.any { it.isConsumed }) {
                            active = null
                            draft.clear()
                            continue
                        }
                        if (active == null) {
                            active = event.changes.singleOrNull {
                                it.type.touchLike && it.pressed && !it.previousPressed
                            }?.id
                            if (active != null) {
                                sheet.activate()
                                ink.touchTransform = transformPage
                            }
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
                    val pressure = change.pressure.takeIf { change.type == PointerType.Stylus }

                    fun sample(position: Offset, time: Long, raw: Float?, end: Boolean = false) {
                        if (leftPage) return
                        leftPage = position.x !in 0f..size.width.toFloat() || position.y !in 0f..size.height.toFloat()
                        draft.sample(position, size, time, raw, gesture, eraserRadius, history.strokes,
                            brush, density / zoom, end || leftPage)
                    }
                    change.historical.forEachIndexed { i, past ->
                        val raw = if (pressure != null) penHistory.pressure(change.uptimeMillis, i) else null
                        sample(past.position, past.uptimeMillis, raw)
                    }
                    sample(change.position, change.uptimeMillis, pressure, !change.pressed)
                    if (!change.pressed) {
                        if (gesture == InkAction.SELECT) {
                            draft.rect?.let { rect ->
                                ink.selection = InkSelection(sheet, rect, history.strokes.filter { it.inside(rect) })
                            }
                        } else if (gesture == InkAction.ERASE && draft.erased.isNotEmpty()) {
                            sheet.commit(InkEdit(history.strokes.filter { it.seq in draft.erased }, erase = true))
                        } else if (gesture == InkAction.DRAW) {
                            draft.stroke?.let {
                                val stroke = InkStroke(history.nextSeq, brush.strokeColor, width, it.points.toList())
                                sheet.commit(InkEdit(listOf(stroke), erase = false))
                            }
                        }
                        // 手掌可能一直贴着屏幕。继续接收下一次笔尖按下，不能等所有触点离开。
                        active = null
                        draft.clear()
                    }
                } while (event.changes.any { it.pressed })
            } finally {
                if (ink.touchTransform === transformPage) ink.touchTransform = null
                draft.clear()
            }
        }
    }) {
        draft.stroke?.let { drawStroke(brush.strokeColor, width, it.points.toList()) }
        (draft.rect ?: ink.selection?.takeIf { it.page == sheet }?.rect)?.let { selectionBox(it, scale) }
        draft.cursor?.let { drawCircle(Color(0x556080A0), 12.dp.toPx() / scale, it) }
    }
}
