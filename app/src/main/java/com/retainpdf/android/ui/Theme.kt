package com.retainpdf.android.ui

import android.content.Context
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.AppDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 主题系统照搬电脑版 frontend/web/src/styles/themes 目录:
 * 语义色板(bg/paper/ink/muted/line/accent/danger/ok/warn/gold)与五套皮肤
 * classic / jiangnan / mojia / seacliff / night,数值与电脑版 CSS 一致。
 * Material colorScheme 由皮肤映射;皮肤专有语义色走 LocalRetainColors。
 */
data class RetainColors(
    val id: String,
    val label: String,
    val dark: Boolean,
    val bg: Color,
    val paper: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val accent: Color,
    val accentWeak: Color,
    val selection: Color,
    val danger: Color,
    val dangerWeak: Color,
    val ok: Color,
    val okWeak: Color,
    val warn: Color,
    val warnWeak: Color,
    val gold: Color,
    val goldWeak: Color,
    val readerPage: Color,
    val btnRadius: Dp,
)

val Classic = RetainColors(
    id = "classic", label = "经典", dark = false,
    bg = Color(0xFFF5F5F7), paper = Color(0xFFFFFFFF), ink = Color(0xFF1D1D1F),
    muted = Color(0xFF6E6E73), line = Color(0xFFE5E5EA),
    accent = Color(0xFF1D1D1F), accentWeak = Color(0x1F1D1D1F), selection = Color(0x141D1D1F),
    danger = Color(0xFFFF3B30), dangerWeak = Color(0x1FFF3B30),
    ok = Color(0xFF34C759), okWeak = Color(0x1F34C759),
    warn = Color(0xFFFF9F0A), warnWeak = Color(0x24FF9F0A),
    gold = Color(0xFFB08D3A), goldWeak = Color(0x24B08D3A),
    readerPage = Color(0xFFFFFFFF), btnRadius = 999.dp,
)

val Jiangnan = RetainColors(
    id = "jiangnan", label = "江南", dark = false,
    bg = Color(0xFFF1F0ED), paper = Color(0xFFFBFAF8), ink = Color(0xFF1B1B1D),
    muted = Color(0xFF6E6E72), line = Color(0xFFE5E4E1),
    accent = Color(0xFF2A5F57), accentWeak = Color(0x1C2A5F57), selection = Color(0xFFE8EFED),
    danger = Color(0xFFC23B32), dangerWeak = Color(0x1CC23B32),
    ok = Color(0xFF2D7A4F), okWeak = Color(0x1C2D7A4F),
    warn = Color(0xFFA67C2D), warnWeak = Color(0x1FA67C2D),
    gold = Color(0xFF8A7A5C), goldWeak = Color(0x1F8A7A5C),
    readerPage = Color(0xFFFBFAF8), btnRadius = 12.dp,
)

val Mojia = RetainColors(
    id = "mojia", label = "墨家", dark = false,
    bg = Color(0xFFF2EFE8), paper = Color(0xFFFAF8F1), ink = Color(0xFF26221B),
    muted = Color(0xFF6F6A5E), line = Color(0xFFE4DED2),
    accent = Color(0xFF4C6658), accentWeak = Color(0x1C4C6658), selection = Color(0xFFECE8DA),
    danger = Color(0xFFB23B32), dangerWeak = Color(0x1CB23B32),
    ok = Color(0xFF3D7A52), okWeak = Color(0x1C3D7A52),
    warn = Color(0xFFA67C2D), warnWeak = Color(0x1FA67C2D),
    gold = Color(0xFF8F7442), goldWeak = Color(0x1F8F7442),
    readerPage = Color(0xFFFAF8F1), btnRadius = 8.dp,
)

val Seacliff = RetainColors(
    id = "seacliff", label = "海崖", dark = false,
    bg = Color(0xFFEEF1F4), paper = Color(0xFFF8F9FB), ink = Color(0xFF1A1D21),
    muted = Color(0xFF636B73), line = Color(0xFFE0E4E8),
    accent = Color(0xFF2D5F6E), accentWeak = Color(0x1C2D5F6E), selection = Color(0xFFE6EEF1),
    danger = Color(0xFFC23B32), dangerWeak = Color(0x1CC23B32),
    ok = Color(0xFF2D7A4F), okWeak = Color(0x1C2D7A4F),
    warn = Color(0xFFA67C2D), warnWeak = Color(0x1FA67C2D),
    gold = Color(0xFF7A7F86), goldWeak = Color(0x1F7A7F86),
    readerPage = Color(0xFFF8F9FB), btnRadius = 999.dp,
)

val Night = RetainColors(
    id = "night", label = "夜色", dark = true,
    bg = Color(0xFF141618), paper = Color(0xFF1E2226), ink = Color(0xFFE8E6E3),
    muted = Color(0xFF9A9590), line = Color(0xFF2C3238),
    accent = Color(0xFF5AA88E), accentWeak = Color(0x2E5AA88E), selection = Color(0xFF24352F),
    danger = Color(0xFFE07068), dangerWeak = Color(0x29E07068),
    ok = Color(0xFF6BC48A), okWeak = Color(0x246BC48A),
    warn = Color(0xFFD4A24A), warnWeak = Color(0x24D4A24A),
    gold = Color(0xFFC9A227), goldWeak = Color(0x29C9A227),
    readerPage = Color(0xFF1A1D21), btnRadius = 999.dp,
)

val RetainSkins = listOf(Classic, Jiangnan, Mojia, Seacliff, Night)

fun skinById(id: String?): RetainColors = RetainSkins.firstOrNull { it.id == id } ?: Classic

val LocalRetainColors = staticCompositionLocalOf { Classic }

private fun RetainColors.toScheme() = if (dark) {
    darkColorScheme(
        primary = accent, onPrimary = bg,
        primaryContainer = accentWeak, onPrimaryContainer = ink,
        secondary = gold, onSecondary = bg,
        secondaryContainer = goldWeak, onSecondaryContainer = ink,
        tertiary = ok, tertiaryContainer = okWeak, onTertiaryContainer = ink,
        background = bg, onBackground = ink,
        surface = paper, onSurface = ink,
        surfaceVariant = selection, onSurfaceVariant = muted,
        surfaceContainer = paper, surfaceContainerHigh = selection, surfaceContainerHighest = selection,
        surfaceContainerLow = bg, surfaceContainerLowest = bg,
        outline = line, outlineVariant = line,
        error = danger, onError = paper, errorContainer = dangerWeak, onErrorContainer = danger,
        inverseSurface = ink, inverseOnSurface = bg, inversePrimary = accent,
        scrim = Color(0xFF000000),
    )
} else {
    lightColorScheme(
        primary = accent, onPrimary = paper,
        primaryContainer = accentWeak, onPrimaryContainer = accent,
        secondary = gold, onSecondary = paper,
        secondaryContainer = goldWeak, onSecondaryContainer = ink,
        tertiary = ok, tertiaryContainer = okWeak, onTertiaryContainer = ink,
        background = bg, onBackground = ink,
        surface = paper, onSurface = ink,
        surfaceVariant = selection, onSurfaceVariant = muted,
        surfaceContainer = paper, surfaceContainerHigh = selection, surfaceContainerHighest = selection,
        surfaceContainerLow = bg, surfaceContainerLowest = paper,
        outline = muted, outlineVariant = line,
        error = danger, onError = paper, errorContainer = dangerWeak, onErrorContainer = danger,
        inverseSurface = ink, inverseOnSurface = paper, inversePrimary = accent,
        scrim = Color(0xFF000000),
    )
}

private val RetainShapes = Shapes(
    // 文本框、菜单等小控件统一 14dp 圆角,不再出现直角矩形。
    extraSmall = RoundedCornerShape(14.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val BaseTypography = Typography()
private val RetainTypography = BaseTypography.copy(
    // 平板上最小的辅助文字不低于 11sp,正文 14sp,行高按 1.5 倍留足呼吸感。
    headlineSmall = BaseTypography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.3).sp),
    titleLarge = BaseTypography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp),
    titleMedium = BaseTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = BaseTypography.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = BaseTypography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = BaseTypography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = BaseTypography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
    labelLarge = BaseTypography.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = BaseTypography.labelMedium.copy(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = BaseTypography.labelSmall.copy(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

/**
 * 尺寸令牌(人体舒适操作):
 * - touch:可点区域不小于 48dp,手指落点四周至少留 8dp 间隙;
 * - control:图标钮、分段控件的标准高度;
 * - page:页面左右留白,窄屏时由调用方收窄。
 */
object RetainSize {
    val touch = 48.dp
    val control = 44.dp
    val icon = 20.dp
    val iconSmall = 16.dp
    val page = 24.dp
}

/**
 * 在原有透明度上再乘一个比例。
 * 皮肤的 selection / *Weak 颜色自带透明度,直接 copy(alpha) 会把它覆盖成实色(例如浅灰变成深灰)。
 */
fun Color.fade(fraction: Float): Color = copy(alpha = alpha * fraction)

/** 当前皮肤 id 的响应式持有(设置页改,全 App 即时换肤;存 sync_state 跟数据目录走)。 */
object SkinState {
    private val flow = MutableStateFlow(Classic.id)
    val current: StateFlow<String> = flow

    fun load(context: Context) {
        val saved = runCatching { AppDatabase.get(context).syncDb.stateGet("skin") }.getOrNull()
        flow.value = skinById(saved).id
    }

    fun set(context: Context, id: String) {
        val skin = skinById(id)
        runCatching { AppDatabase.get(context).syncDb.stateSet("skin", skin.id) }
        flow.value = skin.id
    }
}

@Composable
fun RetainTheme(content: @Composable () -> Unit) {
    val skinId by SkinState.current.collectAsState()
    val skin = skinById(skinId)
    CompositionLocalProvider(LocalRetainColors provides skin) {
        MaterialTheme(
            colorScheme = skin.toScheme(),
            shapes = RetainShapes,
            typography = RetainTypography,
            content = content,
        )
    }
}
