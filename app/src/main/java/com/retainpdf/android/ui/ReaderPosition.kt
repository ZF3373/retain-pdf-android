package com.retainpdf.android.ui

import com.retainpdf.android.data.BookPane
import kotlin.math.roundToInt

internal enum class ReaderMode(val label: String) {
    TRANSLATED("译文"), SIDE_BY_SIDE("对照"), SOURCE("原文");

    companion object {
        fun single(pane: BookPane) = if (pane == BookPane.SOURCE) SOURCE else TRANSLATED
    }
}

// 跟桌面端一样用「页 + 页内比例」定位，不把与屏幕宽度相关的像素偏移带到另一种布局。
internal data class ReaderPosition(val page: Int = 0, val fraction: Float = 0f) {
    fun bounded(count: Int): ReaderPosition = when {
        count <= 0 || page < 0 -> ReaderPosition()
        page >= count -> ReaderPosition(count - 1)
        else -> copy(fraction = if (fraction.isFinite()) fraction.coerceIn(0f, 0.9999f) else 0f)
    }

    fun offset(height: Int): Int = (fraction * height).roundToInt().coerceIn(0, (height - 1).coerceAtLeast(0))
}

internal data class ReaderPages(val source: Int, val translated: Int) {
    fun count(mode: ReaderMode): Int = when (mode) {
        ReaderMode.SOURCE -> source
        ReaderMode.TRANSLATED -> translated
        ReaderMode.SIDE_BY_SIDE -> if (source > 0 && translated > 0) maxOf(source, translated) else 0
    }

    fun available(preferred: ReaderMode?): ReaderMode = when {
        preferred != null && count(preferred) > 0 -> preferred
        translated > 0 -> ReaderMode.TRANSLATED
        else -> ReaderMode.SOURCE
    }

    fun panes(mode: ReaderMode, page: Int): List<BookPane> = buildList {
        if (mode != ReaderMode.SOURCE && page in 0 until translated) add(BookPane.TRANSLATED)
        if (mode != ReaderMode.TRANSLATED && page in 0 until source) add(BookPane.SOURCE)
    }
}
