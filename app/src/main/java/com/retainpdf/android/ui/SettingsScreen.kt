package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 设置页:外观(五套皮肤,与电脑版 themes 目录同名同色)+ 同步(原 SyncScreen)。
 * 电脑版设置是弹窗多 tab;平板收成单页两节,顶部返回。
 */
@Composable
internal fun SettingsScreen(
    vm: AppViewModel, onBack: () -> Unit, onBackup: () -> Unit, onGitHub: () -> Unit,
    syncOnly: Boolean, onShowModels: (ModelPickerRequest) -> Unit,
) {
    val skin = LocalRetainColors.current
    val context = LocalContext.current
    val skinId by SkinState.current.collectAsState()

    // 在滚动视口外给底部浮动栏留位，滚动途中也不会压住同步说明。
    Column(
        Modifier.fillMaxSize().padding(bottom = 84.dp)
            .verticalScroll(key(syncOnly) { rememberScrollState() }).padding(horizontal = 24.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(RetainSize.control).clip(CircleShape)
                    .border(1.dp, skin.line, CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(RetainIcons.Back, "返回", Modifier.size(16.dp), tint = skin.ink)
            }
            Spacer(Modifier.width(12.dp))
            SectionTitle(if (syncOnly) "书库同步" else "设置")
        }
        HorizontalDivider(color = skin.line.copy(alpha = 0.5f))
        Spacer(Modifier.height(16.dp))
        if (syncOnly) {
            SyncScreen(vm.sync, vm::toast, vm::syncNow)
            return@Column
        }

        // ---- 外观:皮肤选择 ----
        Column(Modifier.fillMaxWidth().paperCard(skin).padding(16.dp)) {
            Text("外观", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = skin.ink)
            Spacer(Modifier.height(4.dp))
            Text("与电脑版相同的五套皮肤,切换立即生效。", fontSize = 11.5.sp, color = skin.muted)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RetainSkins.forEach { candidate ->
                    val selected = candidate.id == skinId
                    Column(
                        Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) skin.accent else skin.line,
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable { SkinState.set(context, candidate.id) }
                            .padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // 皮肤预览:底/纸/强调三色条
                        Row(
                            Modifier.width(72.dp).height(44.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(candidate.bg)
                                .border(1.dp, candidate.line, RoundedCornerShape(8.dp))
                                .padding(6.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.weight(1f).height(32.dp).background(candidate.paper, RoundedCornerShape(4.dp)))
                            Column(Modifier.width(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.fillMaxWidth().height(14.dp).background(candidate.accent, RoundedCornerShape(3.dp)))
                                Box(Modifier.fillMaxWidth().height(14.dp).background(candidate.gold, RoundedCornerShape(3.dp)))
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            candidate.label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) skin.accent else skin.muted,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        Column(Modifier.fillMaxWidth().paperCard(skin).clickable(onClick = onBackup).padding(16.dp)) {
            Text("全书库批注备份", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = skin.accent)
            Spacer(Modifier.height(4.dp))
            Text("导出或恢复本机的手写笔迹、插图和录音。换设备时请先导入或同步对应的书籍。", fontSize = 12.sp, color = skin.muted)
        }
        Spacer(Modifier.height(16.dp))

        Column(Modifier.fillMaxWidth().paperCard(skin).clickable(onClick = onGitHub).padding(16.dp)) {
            Text("从 GitHub 导入 PDF（只读）", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = skin.accent)
            Spacer(Modifier.height(4.dp))
            Text("从指定目录导入论文。要双向同步整个书库，请点底部「同步」并选择 GitHub 网盘。", fontSize = 12.sp, color = skin.muted)
        }
        Spacer(Modifier.height(16.dp))

        // ---- AI 接口 ----
        AiSettingsSection(vm, onShowModels)
        Spacer(Modifier.height(16.dp))

        // ---- 同步 ----
        SyncScreen(vm.sync, vm::toast, vm::syncNow)
        Spacer(Modifier.height(12.dp))
    }
}
