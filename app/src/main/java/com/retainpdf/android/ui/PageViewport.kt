package com.retainpdf.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.retainpdf.android.data.BookPane
import kotlin.math.abs
import kotlin.math.roundToInt

/** 同一行共享倍率和相对位移。像素仅在处理手势和实际绘制时换算。 */
internal class PageViewport {
    var scale by mutableFloatStateOf(1f)
        private set
    var shift by mutableStateOf(Offset.Zero)
        private set
    class Tap(val pane: BookPane, val point: Offset)
    var tap by mutableStateOf<Tap?>(null)
    var highlight by mutableStateOf<ParagraphPair?>(null)
        private set
    var menu by mutableStateOf<ParagraphTarget?>(null)
        private set
    private var otherShift by mutableFloatStateOf(0f)

    fun alignment(pane: BookPane) = if (pane == tap?.pane) 0f else otherShift

    fun clearFocus() {
        tap = null
        highlight = null
        menu = null
        otherShift = 0f
    }

    fun press(pane: BookPane, page: Int, point: Offset, anchor: Offset) {
        val current = highlight
        if (current != null && current[pane].contains(point)) {
            // 第二次按在任一侧的实际行框内才打开菜单。保留长页的临时位移。
            menu = ParagraphTarget(page, pane, current, anchor)
        } else {
            clearFocus()
            tap = Tap(pane, point)
        }
    }

    fun screenY(y: Float) = 0.5f + (y - 0.5f) * scale + shift.y

    fun reveal(pair: ParagraphPair, visibleFraction: Float = 1f) {
        val a = pair.source.box.center
        val b = pair.translated.box.center
        fun offset(lo: Float, hi: Float, current: Float): Float {
            val limit = (scale - 1f) / 2f
            val low = (0.5f - lo) * scale - 0.46f
            val high = (0.5f - hi) * scale + 0.46f
            return current.coerceIn(low, maxOf(low, high)).coerceIn(-limit, limit)
        }
        // 拆段后的中心可能正好落在空白处。缩放和滚动需容纳首尾两行。
        val top = minOf(pair.source.box.top, pair.translated.box.top)
        val bottom = maxOf(pair.source.box.bottom, pair.translated.box.bottom)
        val span = maxOf(abs(a.x - b.x), bottom - top)
        if (span * scale > 0.92f) scale = (0.92f / span).coerceAtLeast(1f)
        val tallest = maxOf(pair.source.box.height, pair.translated.box.height)
        if (tallest * scale > visibleFraction * 0.92f) {
            scale = (visibleFraction * 0.92f / tallest).coerceAtLeast(1f)
        }
        shift = Offset(offset(minOf(a.x, b.x), maxOf(a.x, b.x), shift.x),
            offset(top, bottom, shift.y))
        // 长页上即使整页未放大，两段也可能隔了几屏。此时只临时移动对侧页面。
        val distance = (a.y - b.y) * scale
        otherShift = when {
            tap == null || (bottom - top) * scale <= visibleFraction * 0.92f -> 0f
            tap?.pane == BookPane.SOURCE -> distance
            else -> -distance
        }
        highlight = pair
    }

    fun transform(zoom: Float, pan: Offset, size: IntSize): Float {
        if (size.width <= 0 || size.height <= 0) return pan.y
        if (tap != null && (zoom != 1f || pan != Offset.Zero)) clearFocus()
        scale = (scale * zoom).coerceIn(1f, 5f)
        val limit = (scale - 1f) / 2f
        val start = shift.y.coerceIn(-limit, limit)
        shift = Offset(
            (shift.x + pan.x / size.width).coerceIn(-limit, limit),
            (start + pan.y / size.height).coerceIn(-limit, limit),
        )
        // 缩小引起的回弹不计入交给列表的余量。
        val consumed = (shift.y - start) * size.height
        return if (shift.y > -limit && shift.y < limit) 0f else pan.y - consumed
    }

    fun toggleZoom(at: Offset) {
        clearFocus()
        scale = if (scale > 1f) 1f else 2f
        shift = if (scale == 1f) Offset.Zero else Offset(
            (0.5f - at.x).coerceIn(-0.5f, 0.5f),
            (0.5f - at.y).coerceIn(-0.5f, 0.5f),
        )
    }

    fun pagePoint(at: Offset): Offset =
        Offset(0.5f, 0.5f) + (at - Offset(0.5f, 0.5f) - shift) / scale
}

/**
 * 让短页与长页在当前可见区中心对齐。两页保持各自比例，短页也不会提前滚出屏幕。
 * 只在布局放置阶段调用，无需按滚动帧重新构建页面或重绘 PDF。
 */
internal fun pairedPageTop(
    pageHeight: Int, rowHeight: Int, visibleStart: Int, visibleEnd: Int, alignment: Float = 0f,
): Int {
    if (rowHeight <= 0 || (rowHeight <= pageHeight && alignment == 0f)) return 0
    val first = visibleStart.coerceIn(0, rowHeight)
    val last = visibleEnd.coerceIn(first, rowHeight)
    val fraction = (first.toFloat() + last) / (2f * rowHeight)
    val top = (rowHeight - pageHeight) * fraction
    if (alignment == 0f) return top.roundToInt()
    // 页比可见区短时保持整页可见，页比可见区长时不让页边移入可见区产生空白。
    val bottomAligned = last - pageHeight
    return (top + alignment * pageHeight).roundToInt()
        .coerceIn(minOf(first, bottomAligned), maxOf(first, bottomAligned))
}
