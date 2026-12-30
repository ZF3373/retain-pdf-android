package com.retainpdf.android.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 共享组件。简约高级的取向:
 * - 少即是多:靠留白、字重和一层极淡的描边分层,不用重阴影和粗边框;
 * - 状态有反馈:按下缩放、选中变色都走 120~180ms 的短过渡,不用弹跳;
 * - 触控舒适:可点区域不小于 44dp,底栏和主按钮 48dp,相邻热区留 8dp 间隙。
 */

data class RetainTab(val key: String, val label: String, val icon: ImageVector)

/** 顶栏 pill 分栏:选中项实底 accent,切换时颜色过渡。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RetainPillTabs(
    tabs: List<RetainTab>,
    active: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    stretch: Boolean = false,
    scrollable: Boolean = false,
) {
    val skin = LocalRetainColors.current
    val shape = RoundedCornerShape(skin.btnRadius)
    Row(
        modifier
            .then(if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
            .shadow(3.dp, CircleShape, ambientColor = skin.ink.copy(alpha = 0.06f), spotColor = skin.ink.copy(alpha = 0.06f))
            .background(skin.paper, CircleShape)
            .border(1.dp, skin.line, CircleShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val selected = tab.key == active
            // 从设置返回，或通过合集跳回书库时，让当前分栏重新进入可见区域。
            val bringIntoView = remember { BringIntoViewRequester() }
            if (scrollable && selected) {
                LaunchedEffect(tab.key) { bringIntoView.bringIntoView() }
            }
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by animateFloatAsState(if (pressed) 0.96f else 1f, tween(120), label = "tabPress")
            val background by animateColorAsState(if (selected) skin.accent else Color.Transparent, tween(180), label = "tabBg")
            val content by animateColorAsState(
                if (selected) MaterialTheme.colorScheme.onPrimary else skin.muted, tween(180), label = "tabFg",
            )
            Row(
                Modifier
                    .then(if (stretch) Modifier.weight(1f) else Modifier)
                    .bringIntoViewRequester(bringIntoView)
                    .scale(scale)
                    .clip(shape)
                    .background(background, shape)
                    .clickable(interaction, indication = null) { onChange(tab.key) }
                    .defaultMinSize(minHeight = RetainSize.control)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(tab.icon, null, Modifier.size(17.dp), tint = content)
                Spacer(Modifier.width(6.dp))
                Text(tab.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = content, maxLines = 1)
            }
        }
    }
}

/** 底栏图标钮:primary = 实底 accent(添加);busy = 运行中小圆点;badge = 待处理数量。 */
@Composable
fun RetainDockButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    badge: String? = null,
    busy: Boolean = false,
    selected: Boolean = false,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, tween(120), label = "dockPress")
    val shape = RoundedCornerShape(skin.btnRadius.coerceAtMost(24.dp))
    val background by animateColorAsState(
        when {
            primary -> skin.accent
            selected -> skin.accentWeak
            else -> skin.paper
        },
        tween(180),
        label = "dockBg",
    )
    val tint = when {
        primary -> MaterialTheme.colorScheme.onPrimary
        selected -> skin.accent
        else -> skin.ink
    }
    Box(Modifier.size(RetainSize.touch)) {
        Box(
            Modifier
                .align(Alignment.Center)
                .scale(scale)
                .size(RetainSize.touch)
                .then(
                    if (primary) Modifier.shadow(
                        4.dp, shape, ambientColor = skin.ink.copy(alpha = 0.14f), spotColor = skin.ink.copy(alpha = 0.14f),
                    ) else Modifier
                )
                .clip(shape)
                .background(background, shape)
                .border(1.dp, if (primary) skin.accent else skin.line, shape)
                .clickable(interaction, indication = null, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(21.dp), tint = tint)
        }
        if (busy) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(14.dp)
                    .background(skin.paper, CircleShape)
                    .padding(2.dp)
                    .background(skin.accent, CircleShape),
            )
        } else if (badge != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 4.dp, y = (-4).dp)
                    .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                    .background(skin.accent, CircleShape)
                    .border(2.dp, skin.paper, CircleShape)
                    .padding(horizontal = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    badge, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary, maxLines = 1,
                )
            }
        }
    }
}

/** 控件的四种语气:幽灵(无底)、浅底(selection)、实底(accent)、危险(删除这类不可撤销的操作)。 */
enum class RetainTone { GHOST, TONAL, SOLID, DANGER }

/** 通用图标钮:热区默认 44dp,图标约占 44%,按下时浅底 + 轻微缩放。 */
@Composable
fun RetainIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = RetainSize.control,
    tone: RetainTone = RetainTone.GHOST,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.9f else 1f, tween(120), label = "iconPress")
    val background by animateColorAsState(
        when {
            tone == RetainTone.SOLID -> skin.accent
            tone == RetainTone.DANGER -> if (pressed) skin.dangerWeak else Color.Transparent
            pressed || selected -> skin.selection
            tone == RetainTone.TONAL -> skin.selection.fade(0.55f)
            else -> Color.Transparent
        },
        tween(150),
        label = "iconBg",
    )
    val tint = when {
        !enabled -> skin.muted.copy(alpha = 0.45f)
        tone == RetainTone.SOLID -> MaterialTheme.colorScheme.onPrimary
        tone == RetainTone.DANGER -> skin.danger
        selected -> skin.accent
        else -> skin.ink
    }
    Box(
        modifier
            .size(size)
            .scale(scale)
            .clip(CircleShape)
            .background(background, CircleShape)
            .clickable(interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(size * 0.44f), tint = tint)
    }
}

data class RetainSegment(
    val key: String,
    val label: String? = null,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
    val description: String? = null,
)

/** 分段控件:视图切换、阅读模式、侧栏页签共用。选中项纸面底 + 一层极淡的投影。 */
@Composable
fun RetainSegmented(
    options: List<RetainSegment>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    stretch: Boolean = false,
    labelPadding: Dp = 12.dp,
) {
    val skin = LocalRetainColors.current
    val shape = RoundedCornerShape(skin.btnRadius)
    Row(
        modifier
            .background(skin.selection.fade(0.6f), shape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option ->
            val active = option.key == selected
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by animateFloatAsState(
                if (pressed && option.enabled) 0.95f else 1f, tween(120), label = "segPress",
            )
            val background by animateColorAsState(if (active) skin.paper else Color.Transparent, tween(180), label = "segBg")
            val content by animateColorAsState(
                when {
                    !option.enabled -> skin.muted.copy(alpha = 0.38f)
                    active -> skin.ink
                    else -> skin.muted
                },
                tween(180),
                label = "segFg",
            )
            Row(
                Modifier
                    .then(if (stretch) Modifier.weight(1f) else Modifier)
                    .scale(scale)
                    .then(
                        if (active) Modifier.shadow(
                            1.dp, shape, ambientColor = skin.ink.copy(alpha = 0.10f), spotColor = skin.ink.copy(alpha = 0.10f),
                        ) else Modifier
                    )
                    .clip(shape)
                    .background(background, shape)
                    .clickable(interaction, indication = null, enabled = option.enabled) { onSelect(option.key) }
                    .defaultMinSize(minWidth = RetainSize.control, minHeight = 38.dp)
                    .padding(horizontal = if (option.label != null) labelPadding else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                option.icon?.let {
                    Icon(it, if (option.label == null) option.description else null, Modifier.size(17.dp), tint = content)
                }
                if (option.icon != null && option.label != null) Spacer(Modifier.width(6.dp))
                option.label?.let {
                    Text(
                        it, fontSize = 13.sp, maxLines = 1,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, color = content,
                    )
                }
            }
        }
    }
}

/** 搜索框:48dp 高、胶囊形、浅底细边,底栏和各页搜索共用同一形态。 */
@Composable
fun RetainSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onClear: (() -> Unit)? = null,
) {
    val skin = LocalRetainColors.current
    Row(
        modifier
            .height(RetainSize.touch)
            .clip(CircleShape)
            .background(skin.selection.fade(0.55f), CircleShape)
            .border(1.dp, skin.line.copy(alpha = 0.6f), CircleShape)
            .padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (value.isEmpty()) {
            Icon(RetainIcons.Search, null, Modifier.size(17.dp), tint = skin.muted)
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, fontSize = 14.sp, color = skin.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, color = skin.ink),
                cursorBrush = SolidColor(skin.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            RetainIconButton(
                RetainIcons.Close, "清除搜索",
                onClick = { onClear?.invoke() ?: onValueChange("") },
            )
        }
    }
}

/**
 * 带标签的输入框:单行(页码、标题)或多行(摘录、笔记、问题)共用同一形态。
 * 浅底细描边,聚焦时描边过渡到 accent;单行时高度不小于 48dp。
 */
@Composable
fun RetainField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = 1,
    placeholder: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    isError: Boolean = false,
    password: Boolean = false,
    imeAction: ImeAction = ImeAction.Default,
    onImeAction: (() -> Unit)? = null,
) {
    val skin = LocalRetainColors.current
    var focused by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    val editable = enabled && !readOnly
    val shape = RoundedCornerShape(14.dp)
    val border by animateColorAsState(
        when {
            isError -> skin.danger
            focused && editable -> skin.accent.copy(alpha = 0.6f)
            else -> skin.line
        },
        tween(150),
        label = "fieldBorder",
    )
    Column(modifier) {
        if (label != null) {
            Text(
                label, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                color = if (focused && editable) skin.accent else skin.muted,
            )
            Spacer(Modifier.height(6.dp))
        }
        Box(
            Modifier
                .then(if (maxLines == 1) Modifier.defaultMinSize(minHeight = RetainSize.touch) else Modifier)
                .clip(shape)
                .background(skin.selection.fade(if (editable) 0.55f else 0.3f), shape)
                .border(1.dp, border, shape)
                .padding(start = 14.dp, end = if (password) 4.dp else 14.dp, top = 12.dp, bottom = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                readOnly = readOnly,
                singleLine = maxLines == 1,
                minLines = minLines,
                maxLines = maxLines,
                textStyle = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, color = skin.ink),
                cursorBrush = SolidColor(skin.accent),
                visualTransformation = if (password && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = KeyboardActions(onSend = { onImeAction?.invoke() }, onDone = { onImeAction?.invoke() }),
                modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
                decorationBox = { inner ->
                    Box(
                        Modifier.fillMaxWidth(),
                        contentAlignment = if (maxLines == 1) Alignment.CenterStart else Alignment.TopStart,
                    ) {
                        if (value.isEmpty() && placeholder != null) {
                            Text(placeholder, fontSize = 14.sp, lineHeight = 21.sp, color = skin.muted.copy(alpha = 0.75f))
                        }
                        inner()
                    }
                },
            )
            if (password) {
                RetainIconButton(
                    if (reveal) RetainIcons.EyeOff else RetainIcons.Eye,
                    if (reveal) "隐藏密码" else "显示密码",
                    onClick = { reveal = !reveal },
                    size = 40.dp,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }
    }
}

/** 筛选/排序胶囊，选中时浅 accent 底 + accent 字。 */
@Composable
fun RetainChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.96f else 1f, tween(120), label = "chipPress")
    val shape = RoundedCornerShape(skin.btnRadius)
    val dim = if (enabled) 1f else 0.4f
    val background by animateColorAsState(if (selected && enabled) skin.accentWeak else Color.Transparent, tween(160), label = "chipBg")
    Row(
        modifier
            .scale(scale)
            .defaultMinSize(minHeight = RetainSize.control)
            .clip(shape)
            .background(background, shape)
            .border(1.dp, (if (selected) skin.accent.copy(alpha = 0.35f) else skin.line).fade(dim), shape)
            .clickable(interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        icon?.let { Icon(it, null, Modifier.size(15.dp), tint = (if (selected) skin.accent else skin.muted).fade(dim)) }
        Text(
            label, fontSize = 13.sp, maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = (if (selected) skin.accent else skin.ink.copy(alpha = 0.85f)).fade(dim),
        )
    }
}

/** 主按钮:48dp 高、胶囊形。三种语气对应主操作、次操作和取消。 */
@Composable
fun RetainButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: RetainTone = RetainTone.SOLID,
    icon: ImageVector? = null,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.97f else 1f, tween(120), label = "btnPress")
    val shape = RoundedCornerShape(skin.btnRadius)
    val container = when (tone) {
        RetainTone.SOLID -> skin.accent
        RetainTone.TONAL -> skin.accentWeak
        RetainTone.DANGER -> skin.danger
        RetainTone.GHOST -> Color.Transparent
    }
    val content = when (tone) {
        RetainTone.SOLID -> MaterialTheme.colorScheme.onPrimary
        RetainTone.TONAL -> skin.accent
        RetainTone.DANGER -> Color.White
        RetainTone.GHOST -> skin.ink
    }
    val tint = if (enabled) content else skin.muted
    Row(
        modifier
            .scale(scale)
            .height(RetainSize.touch)
            .clip(shape)
            .background(if (enabled) container else skin.selection, shape)
            .then(if (tone == RetainTone.GHOST) Modifier.border(1.dp, skin.line, shape) else Modifier)
            .clickable(interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        icon?.let { Icon(it, null, Modifier.size(18.dp), tint = tint) }
        if (icon != null) Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 纸面卡片:paper 底 + line 细描边;elevated 时叠一层极淡的投影,用于浮在内容之上的面板。 */
fun Modifier.paperCard(skin: RetainColors, radius: Dp = 18.dp, elevated: Boolean = false, container: Color = skin.paper): Modifier = this
    .then(
        if (elevated) Modifier.shadow(
            10.dp, RoundedCornerShape(radius),
            ambientColor = skin.ink.copy(alpha = 0.08f), spotColor = skin.ink.copy(alpha = 0.08f),
        ) else Modifier
    )
    .clip(RoundedCornerShape(radius))
    .background(container, RoundedCornerShape(radius))
    .border(1.dp, skin.line, RoundedCornerShape(radius))

/** 区块标题:「全部书库」+ 数量 pill。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, count: Int? = null) {
    val skin = LocalRetainColors.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = skin.ink, letterSpacing = (-0.2).sp)
        if (count != null) {
            Box(
                Modifier
                    .background(skin.selection, CircleShape)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            ) {
                Text("$count", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = skin.muted)
            }
        }
    }
}

/** 空状态:图标收进浅底圆里,标题 17sp,说明居中;action 放一个明确的下一步。 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    hint: String? = null,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val skin = LocalRetainColors.current
    Column(modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(72.dp).background(skin.selection.fade(0.7f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(30.dp), tint = skin.muted)
        }
        Spacer(Modifier.height(18.dp))
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = skin.ink)
        if (hint != null) {
            Spacer(Modifier.height(8.dp))
            Text(hint, fontSize = 13.5.sp, color = skin.muted, lineHeight = 20.sp, textAlign = TextAlign.Center)
        }
        if (action != null) {
            Spacer(Modifier.height(22.dp))
            action()
        }
    }
}

/** 书架卡右上角徽标(仅例外状态;翻译成功不挂,与电脑版决策表一致)。 */
@Composable
fun StatusBadge(label: String, icon: ImageVector, kind: BadgeKind, modifier: Modifier = Modifier) {
    val skin = LocalRetainColors.current
    val (bg, fg, border) = when (kind) {
        BadgeKind.DANGER -> Triple(skin.dangerWeak, skin.danger, Color.Transparent)
        BadgeKind.DANGER_OUTLINE -> Triple(skin.paper.copy(alpha = 0.95f), skin.danger, skin.danger.copy(alpha = 0.25f))
        BadgeKind.MUTED -> Triple(skin.selection, skin.muted, Color.Transparent)
        BadgeKind.ARCHIVE -> Triple(skin.paper.copy(alpha = 0.95f), skin.muted, skin.line)
        BadgeKind.SECONDARY -> Triple(skin.goldWeak, skin.gold, Color.Transparent)
    }
    Row(
        modifier
            .shadow(1.dp, CircleShape)
            .background(bg, CircleShape)
            .then(if (border != Color.Transparent) Modifier.border(1.dp, border, CircleShape) else Modifier)
            .defaultMinSize(minHeight = 22.dp)
            .padding(start = 7.dp, end = 9.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, null, Modifier.size(12.dp), tint = fg)
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1)
    }
}

enum class BadgeKind { DANGER, DANGER_OUTLINE, MUTED, ARCHIVE, SECONDARY }

/**
 * 没有封面图时的排版封面:书脊色条 + 标题 + PDF 字样。
 * 底色按标题散列在五种极淡的皮肤色里取,书架既统一又不呆板。
 */
@Composable
fun BookCoverPlaceholder(title: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    val skin = LocalRetainColors.current
    val tints = listOf(skin.accentWeak, skin.goldWeak, skin.okWeak, skin.selection, skin.warnWeak)
    val tint = tints[title.hashCode().mod(tints.size)]
    Box(modifier.background(tint)) {
        Box(Modifier.width(if (compact) 3.dp else 6.dp).fillMaxHeight().background(skin.accent.copy(alpha = 0.16f)))
        if (compact) {
            Icon(
                RetainIcons.File, null, Modifier.align(Alignment.Center).size(18.dp),
                tint = skin.muted.copy(alpha = 0.7f),
            )
        } else {
            Column(
                Modifier.fillMaxSize().padding(start = 20.dp, end = 14.dp, top = 18.dp, bottom = 14.dp),
            ) {
                Text(
                    title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp,
                    color = skin.ink.copy(alpha = 0.88f), maxLines = 5, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "PDF", fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.5.sp,
                    color = skin.muted.copy(alpha = 0.85f),
                )
            }
        }
    }
}

/** 开关:48dp 热区,选中走 accent,120ms 过渡。 */
@Composable
fun RetainSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val track by animateColorAsState(
        when {
            !enabled -> skin.selection
            checked -> skin.accent
            else -> skin.selection.fade(0.7f)
        },
        tween(140),
        label = "switchTrack",
    )
    Box(
        modifier
            .size(width = 52.dp, height = RetainSize.touch)
            .clip(CircleShape)
            .clickable(interaction, indication = null, enabled = enabled) { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .align(Alignment.Center)
                .size(width = 46.dp, height = 26.dp)
                .clip(CircleShape)
                .background(track, CircleShape),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = if (checked) 26.dp else 4.dp)
                .size(22.dp)
                .shadow(2.dp, CircleShape, ambientColor = skin.ink.copy(alpha = 0.18f), spotColor = skin.ink.copy(alpha = 0.18f))
                .background(skin.paper, CircleShape),
        )
    }
}

/** 列表和浮动栏在同一层，页面弹窗可以同时遮住两者。 */
@Composable
internal fun RetainListWithFab(
    bottomBar: @Composable BoxScope.() -> Unit,
    label: String,
    onCreate: () -> Unit,
    showFab: Boolean = true,
    content: @Composable BoxScope.(bottomInset: Dp) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val lift = if (showFab && maxWidth < 600.dp) 72.dp else 0.dp
        content(96.dp + lift)
        bottomBar()
        if (showFab) {
            RetainFab(
                RetainIcons.Plus, label, onCreate,
                Modifier.align(Alignment.BottomEnd).padding(end = RetainSize.page, bottom = RetainSize.page + lift),
            )
        }
    }
}

/** 页面右下角悬浮主操作:56dp 圆钮,按下轻微缩放。 */
@Composable
fun RetainFab(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, tween(120), label = "fabPress")
    Box(
        modifier
            .size(56.dp)
            .scale(scale)
            .shadow(6.dp, CircleShape, ambientColor = skin.ink.copy(alpha = 0.18f), spotColor = skin.ink.copy(alpha = 0.18f))
            .clip(CircleShape)
            .background(skin.accent, CircleShape)
            .clickable(interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onPrimary)
    }
}
