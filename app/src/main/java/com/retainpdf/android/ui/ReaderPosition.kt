package com.retainpdf.android.ui

import android.content.SharedPreferences
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.BookRow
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

internal data class ReaderLocation(val mode: ReaderMode, val position: ReaderPosition)

internal class JumpHistory {
    private val entries = androidx.compose.runtime.mutableStateListOf<ReaderLocation>()
    val canReturn get() = entries.isNotEmpty()

    fun push(location: ReaderLocation) {
        if (entries.lastOrNull() == location) return
        if (entries.size == 32) entries.removeAt(0)
        entries.add(location)
    }

    fun pop(): ReaderLocation? = entries.removeLastOrNull()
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

/** 只在本机记录页位。译文和对照的总页数可能与书架的原文页数不同。 */
internal data class ReadingProgress(val mode: ReaderMode, val position: ReaderPosition, val count: Int) {
    val pageNumber get() = position.page + 1
    val ratio get() = if (count > 0) pageNumber.toFloat() / count else null
    val label get() = if (count > 0) "${mode.label} $pageNumber / $count 页" else "${mode.label}第 $pageNumber 页"

    fun save(preferences: SharedPreferences, id: String) {
        preferences.edit()
            .putString("lastDocument", id).putString("$id.mode", mode.name)
            .putInt("$id.page", position.page).putFloat("$id.fraction", position.fraction)
            .putInt("$id.count", count).apply()
    }

    companion object {
        fun load(preferences: SharedPreferences, book: BookRow): ReadingProgress? {
            val id = book.documentId
            val page = preferences.getInt("$id.page", -1)
            if (page < 0) return null
            val saved = preferences.getString("$id.mode", null)
            val mode = ReaderMode.entries.find { it.name == saved } ?: ReaderMode.SOURCE
            // 旧版没有记录译文总页数，在再次打开前只展示页码。
            val count = if (mode == ReaderMode.SOURCE && book.pageCount > 0) book.pageCount
                else preferences.getInt("$id.count", 0)
            val position = ReaderPosition(page, preferences.getFloat("$id.fraction", 0f))
            return ReadingProgress(mode, position.bounded(if (count > 0) count else Int.MAX_VALUE), count)
        }
    }
}
