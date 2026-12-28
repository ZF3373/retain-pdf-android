package com.retainpdf.android.ui

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.retainpdf.android.data.InkPoint
import org.json.JSONArray
import java.util.Locale
import kotlin.math.roundToInt

internal val inkColors = linkedMapOf(
    // Preset ink uses saturated screen colors so handwriting stays legible on
    // both the white PDF page and the light blue annotation canvas.
    "黑色" to 0xff000000.toInt(), "红色" to 0xffff0000.toInt(), "蓝色" to 0xff0000ff.toInt(),
    "绿色" to 0xff008000.toInt(), "黄色" to 0xffffd600.toInt(),
)

internal enum class Nib(val label: String, val minWidth: Int, val maxWidth: Int) {
    PEN("钢笔", 5, 205), HIGHLIGHTER("荧光笔", 100, 1200), PENCIL("铅笔", 5, 155);

    fun defaultBrush() = when (this) {
        PEN -> InkBrush()
        HIGHLIGHTER -> InkBrush(this, inkColors.getValue("黄色"), 500, 0, 65, 80)
        PENCIL -> InkBrush(this, inkColors.getValue("黑色"), 35, 90, 25, 55)
    }
}

// 用百分之一毫米存储，切换笔盒和反复拖动时不累积浮点误差。
internal data class InkBrush(
    val nib: Nib = Nib.PEN,
    val color: Int = inkColors.getValue("红色"),
    val width: Int = 55,
    val sensitivity: Int = 80,
    val stability: Int = 50,
    val flow: Int = 80,
) {
    val widthLabel get() = String.format(Locale.ROOT, "%.2f mm", width / 100.0)

    // PdfRenderer 返回的尺寸单位为 1/72 英寸。保留原笔迹按页宽归一化的格式。
    fun relativeWidth(pageWidthPt: Int) = width * 0.01f * 72f / (25.4f * pageWidthPt)

    fun pressure(raw: Float): Float =
        (1f + (raw - 0.55f) * sensitivity / 80f).coerceIn(0.2f, 1.6f)

    val strokeColor: Int get() {
        val opacity = when (nib) {
            // A pen should look like ink, rather than a pale overlay. Keep a
            // small flow range for existing brush controls and reach full
            // opacity at the default flow value.
            Nib.PEN -> (0.72f + flow * 0.0035f).coerceAtMost(1f)
            Nib.HIGHLIGHTER -> 0.12f + flow * 0.003f
            Nib.PENCIL -> (0.55f + flow * 0.0055f).coerceAtMost(1f)
        }
        return (color and 0xffffff) or ((opacity * 255).roundToInt() shl 24)
    }

    // 只过滤中间采样，起笔、收笔始终精确命中。低出墨速度增加跟随滞后。
    fun filtered(last: InkPoint?, point: InkPoint, end: Boolean): InkPoint {
        if (last == null || end) return point
        val weight = (1f - stability * 0.0075f) * (0.5f + flow * 0.005f)
        return point.copy(x = last.x + (point.x - last.x) * weight, y = last.y + (point.y - last.y) * weight)
    }
}

internal enum class InkAction { DRAW, ERASE, SELECT }
internal enum class InkPanel { BRUSH, BOX, MORE, COLOR, AUDIO }

internal class InkTools(private val preferences: SharedPreferences) {
    var enabled by mutableStateOf(false)
    var panel by mutableStateOf<InkPanel?>(null)
    var action by mutableStateOf(InkAction.DRAW)
    var stylusOnly by mutableStateOf(false)
    private var nib by mutableStateOf(Nib.PEN)
    private val brushes = mutableStateMapOf(*Nib.entries.map { it to it.defaultBrush() }.toTypedArray())
    var brush: InkBrush
        get() = brushes.getValue(nib)
        set(value) {
            nib = value.nib
            brushes[nib] = value
            action = InkAction.DRAW
        }

    fun select(next: Nib) {
        val close = action == InkAction.DRAW && next == nib && panel == InkPanel.BRUSH
        brush = brushes.getValue(next)
        panel = if (close) null else InkPanel.BRUSH
    }

    fun toggle(next: InkPanel) {
        panel = if (panel == next) null else next
    }

    var presets by mutableStateOf(decodeBrushes(preferences.getString("ink.brushes", null)))
        private set

    fun updatePresets(values: List<InkBrush>) {
        presets = values.distinct()
        preferences.edit().putString("ink.brushes", encodeBrushes(presets)).apply()
    }
}

internal fun encodeBrushes(brushes: List<InkBrush>): String = JSONArray().apply {
    for (b in brushes) put(JSONArray().put(b.nib.name).put(b.color).put(b.width)
        .put(b.sensitivity).put(b.stability).put(b.flow))
}.toString()

internal fun decodeBrushes(value: String?): List<InkBrush> {
    val array = runCatching { JSONArray(value ?: "[]") }.getOrNull() ?: return emptyList()
    return (0 until array.length()).mapNotNull { i ->
        runCatching {
            val row = array.getJSONArray(i)
            val nib = Nib.valueOf(row.getString(0))
            InkBrush(nib, row.getInt(1) or 0xff000000.toInt(),
                row.getInt(2).coerceIn(nib.minWidth, nib.maxWidth),
                row.getInt(3).coerceIn(0, 100), row.getInt(4).coerceIn(0, 100), row.getInt(5).coerceIn(0, 100))
        }.getOrNull()
    }.distinct()
}
