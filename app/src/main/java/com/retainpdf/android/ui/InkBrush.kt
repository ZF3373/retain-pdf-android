package com.retainpdf.android.ui

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import java.util.Locale
import kotlin.math.abs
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

    // 以正常力度为中心，钢笔在常用压力区间响应更快，重压时逐渐饱和。
    fun pressure(raw: Float): Float {
        val p = raw.coerceIn(0f, 1f) * 2f - 1f
        val response = when (nib) {
            Nib.PEN -> p * (1.45f - 0.45f * abs(p)) * (if (p < 0) 0.95f else 1.2f)
            Nib.PENCIL -> p * 0.48f
            Nib.HIGHLIGHTER -> p * 0.15f
        }
        return (1f + sensitivity / 100f * response).coerceAtLeast(0.2f)
    }

    // speed 为从慢写到疾书的 0..1，vertical 为笔画方向的竖向分量平方。
    // 触摸设备的 pressure 常为固定值，改用笔速和笔尖方向模拟提按。
    fun widthFactor(raw: Float?, speed: Float, vertical: Float): Float {
        val base = raw?.let(::pressure) ?: 1f
        val motion = when (nib) {
            Nib.PEN -> if (raw == null) {
                0.4f + 0.55f * vertical - 1.05f * speed
            } else {
                // 轻压时同比减弱方向和速度的修正，给细线保留压力层次。
                minOf(base, 1f) * (0.38f * (vertical - 0.5f) + 0.26f * (0.5f - speed))
            }
            Nib.PENCIL -> if (raw == null) 0.12f - 0.24f * speed else 0f
            Nib.HIGHLIGHTER -> 0f
        }
        val wetness = when (nib) {
            Nib.PEN -> 1f + (flow - 80) * 0.004f
            Nib.PENCIL -> 1f + (flow - 55) * 0.002f
            Nib.HIGHLIGHTER -> 1f
        }
        return ((base + motion * (sensitivity / 100f)) * wetness).coerceIn(0.2f, 2.3f)
    }

    val strokeColor: Int get() {
        val opacity = when (nib) {
            Nib.PEN -> (0.55f + flow * 0.0045f).coerceIn(0.55f, 1f)
            Nib.HIGHLIGHTER -> 0.12f + flow * 0.003f
            Nib.PENCIL -> (0.35f + flow * 0.0065f).coerceAtMost(1f)
        }
        return (color and 0xffffff) or ((opacity * 255).roundToInt() shl 24)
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
