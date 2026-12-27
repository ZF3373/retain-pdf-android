package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 共享组件,形态照搬电脑版:
 * - RetainPillTabs:顶栏白底 pill 分栏(library-top-tabs),选中实底 accent
 * - RetainDockButton:底部浮动栏图标钮(library-bottom-icon-btn)
 * - paperCard:纸面卡片(paper + line 描边)
 * - StatusBadge:书架卡右上角徽标(book-card-status-badge)
 */

data class RetainTab(val key: String, val label: String, val icon: ImageVector)

@Composable
fun RetainPillTabs(
    tabs: List<RetainTab>,
    active: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    stretch: Boolean = false,
) {
    val skin = LocalRetainColors.current
    Row(
        modifier
            .shadow(2.dp, CircleShape, ambientColor = skin.ink.copy(alpha = 0.06f), spotColor = skin.ink.copy(alpha = 0.06f))
            .background(skin.paper, CircleShape)
            .border(1.dp, skin.line, CircleShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val selected = tab.key == active
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            Row(
                Modifier
                    .then(if (stretch) Modifier.weight(1f) else Modifier)
                    .scale(if (pressed) 0.96f else 1f)
                    .clip(RoundedCornerShape(skin.btnRadius))
                    .background(if (selected) skin.accent else Color.Transparent, RoundedCornerShape(skin.btnRadius))
                    .clickable(interaction, indication = null) { onChange(tab.key) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (stretch) Arrangement.Center else Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    tab.icon, null,
                    modifier = Modifier.size(16.dp),
                    tint = if (selected) MaterialTheme.colorScheme.onPrimary else skin.muted,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    tab.label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else skin.muted,
                )
            }
        }
    }
}

/** 底部浮动栏的图标钮:primary = 实底 accent(添加),否则纸面幽灵钮。 */
@Composable
fun RetainDockButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    badge: String? = null,
) {
    val skin = LocalRetainColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box {
        Box(
            Modifier
                .scale(if (pressed) 0.94f else 1f)
                .size(42.dp)
                .clip(RoundedCornerShape(skin.btnRadius.coerceAtMost(21.dp)))
                .background(if (primary) skin.accent else skin.paper, RoundedCornerShape(skin.btnRadius.coerceAtMost(21.dp)))
                .border(1.dp, if (primary) skin.accent else skin.line, RoundedCornerShape(skin.btnRadius.coerceAtMost(21.dp)))
                .clickable(interaction, indication = null, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon, label,
                modifier = Modifier.size(19.dp),
                tint = if (primary) MaterialTheme.colorScheme.onPrimary else skin.ink,
            )
        }
        if (badge != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .background(skin.danger, CircleShape)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            ) {
                Text(badge, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = skin.paper)
            }
        }
    }
}

/** 纸面卡片:paper 底 + line 细描边 + 16dp 圆角(panel-radius)。 */
fun Modifier.paperCard(skin: RetainColors, radius: androidx.compose.ui.unit.Dp = 16.dp): Modifier = this
    .clip(RoundedCornerShape(radius))
    .background(skin.paper, RoundedCornerShape(radius))
    .border(1.dp, skin.line, RoundedCornerShape(radius))

/** 区块标题:「全部书库」+ 数量 pill(LibraryToolbar 左侧)。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, count: Int? = null) {
    val skin = LocalRetainColors.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = skin.ink, letterSpacing = (-0.2).sp)
        if (count != null) {
            Box(
                Modifier
                    .background(skin.selection, CircleShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("$count", fontSize = 11.sp, color = skin.muted)
            }
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, hint: String? = null) {
    val skin = LocalRetainColors.current
    Column(
        Modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(40.dp), tint = skin.muted.copy(alpha = 0.5f))
        Spacer(Modifier.height(12.dp))
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = skin.ink)
        if (hint != null) {
            Spacer(Modifier.height(6.dp))
            Text(hint, fontSize = 12.sp, color = skin.muted, lineHeight = 18.sp)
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
            .padding(start = 6.dp, end = 8.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, null, Modifier.size(11.dp), tint = fg)
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1)
    }
}

enum class BadgeKind { DANGER, DANGER_OUTLINE, MUTED, ARCHIVE, SECONDARY }
