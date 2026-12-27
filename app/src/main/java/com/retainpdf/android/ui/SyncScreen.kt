package com.retainpdf.android.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(vm: AppViewModel) {
    val status by vm.sync.status.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var transport by remember(status.settings.transport) { mutableStateOf(status.settings.transport) }
    var folderUri by remember(status.settings.folderUri) { mutableStateOf(status.settings.folderUri ?: "") }
    var webdavUrl by remember(status.settings.webdavUrl) { mutableStateOf(status.settings.webdavUrl ?: "") }
    var webdavUsername by remember(status.settings.webdavUsername) { mutableStateOf(status.settings.webdavUsername ?: "") }
    var webdavPassword by remember { mutableStateOf("") }
    var deviceName by remember(status.settings.deviceName) { mutableStateOf(status.settings.deviceName) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val persisted = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, flags)
            }.isSuccess
            if (!persisted) {
                vm.toast("系统没有授予这个文件夹的长期访问权限，请换一个本地同步文件夹")
                return@rememberLauncherForActivityResult
            }
            folderUri = uri.toString()
            vm.sync.updateSettings(folderUri = uri.toString())
        }
    }

    val skin = LocalRetainColors.current
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Card(Modifier.fillMaxWidth(), colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = skin.paper)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(RetainIcons.CloudSync, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("与电脑版同步", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Switch(
                        checked = status.settings.enabled,
                        onCheckedChange = { checked ->
                            val error = vm.sync.updateSettings(
                                enabled = checked,
                                transport = transport,
                                folderUri = folderUri.ifBlank { null },
                                webdavUrl = webdavUrl.ifBlank { null },
                                webdavUsername = webdavUsername.ifBlank { null },
                                webdavPassword = webdavPassword.ifBlank { null },
                                deviceName = deviceName.ifBlank { null },
                            )
                            if (error != null) vm.toast(error)
                        },
                    )
                }
                Text(
                    "和电脑版 RetainPDF 用同一个同步文件夹:电脑版翻译好的论文、书架、收藏、术语表自动到平板;平板上的阅读状态、收藏、改名也会同步回电脑。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }

        Card(Modifier.fillMaxWidth(), colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = skin.paper)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("同步位置", style = MaterialTheme.typography.titleSmall)
                RetainPillTabs(
                    tabs = listOf(
                        RetainTab("folder", "网盘文件夹", RetainIcons.Folder),
                        RetainTab("webdav", "WebDAV", RetainIcons.CloudSync),
                    ),
                    active = transport,
                    onChange = { transport = it },
                    modifier = Modifier.fillMaxWidth(),
                    stretch = true,
                )
                if (transport == "folder") {
                    Text(
                        "选择网盘客户端同步到本机的文件夹(坚果云「文件同步」、FolderSync 的本地目录等),或网盘 App 通过系统文件选择器暴露的目录。电脑版选的是同一个网盘目录。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    OutlinedButton(onClick = { folderPicker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(RetainIcons.Folder, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (folderUri.isBlank()) "选择同步文件夹" else "重新选择文件夹")
                    }
                    if (folderUri.isNotBlank()) {
                        Text(folderUri, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                } else {
                    Text(
                        "坚果云:https://dav.jianguoyun.com/dav/<你的同步目录>(密码用「应用密码」);群晖/Nextcloud 填 WebDAV 目录地址。与电脑版设置里的 WebDAV 地址一致。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    OutlinedTextField(
                        value = webdavUrl, onValueChange = { webdavUrl = it },
                        label = { Text("WebDAV 地址") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = webdavUsername, onValueChange = { webdavUsername = it },
                        label = { Text("账号") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = webdavPassword, onValueChange = { webdavPassword = it },
                        label = { Text(if (status.settings.webdavHasPassword) "密码(已保存,留空不改)" else "密码") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    )
                }
                OutlinedTextField(
                    value = deviceName, onValueChange = { deviceName = it },
                    label = { Text("设备名(其它设备上显示)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val error = vm.sync.updateSettings(
                            transport = transport,
                            folderUri = folderUri.ifBlank { null },
                            webdavUrl = webdavUrl.ifBlank { null },
                            webdavUsername = webdavUsername.ifBlank { null },
                            webdavPassword = webdavPassword.ifBlank { null },
                            deviceName = deviceName.ifBlank { null },
                        )
                        vm.toast(error ?: "设置已保存")
                    }) { Text("保存设置") }
                    OutlinedButton(
                        enabled = !testing,
                        onClick = {
                            testing = true
                            testResult = null
                            scope.launch {
                                val (ok, message) = vm.sync.testConnection(
                                    transport, folderUri.ifBlank { null }, webdavUrl.ifBlank { null },
                                    webdavUsername.ifBlank { null }, webdavPassword.ifBlank { null },
                                )
                                testResult = (if (ok) "✅ " else "❌ ") + message
                                testing = false
                            }
                        },
                    ) {
                        if (testing) CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                        else Text("测试连接")
                    }
                }
                testResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }

        Card(Modifier.fillMaxWidth(), colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = skin.paper)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("同步状态", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Button(onClick = { vm.syncNow() }, enabled = !status.running && status.settings.enabled) {
                        if (status.running) CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                        else Text("立即同步")
                    }
                }
                if (status.deviceId.isNotBlank()) {
                    Text("本机设备号: ${status.deviceId}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
                status.lastRun?.let { run ->
                    LastRunSummary(run)
                }
                status.lastError?.let {
                    Text("出错: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                if (status.pendingTotal > 0) {
                    Text("等待区 ${status.pendingTotal} 条(依赖的文件或条目还没到):", style = MaterialTheme.typography.bodyMedium)
                    status.pendingReasons.take(5).forEach {
                        Text("· $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
                if (status.peers.isNotEmpty()) {
                    HorizontalDivider()
                    Text("其它设备", style = MaterialTheme.typography.titleSmall)
                    status.peers.forEach { peer ->
                        Text(
                            "${peer.name.ifBlank { peer.deviceId }} · 已读 ${peer.segmentsRead} 段",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Text(
                    "开启后每 60 秒自动同步一轮。翻译请在电脑版进行(需要 OCR 与排版引擎),平板负责阅读与整理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

@Composable
private fun LastRunSummary(run: JSONObject) {
    val ok = run.optBoolean("ok", false)
    val finished = run.optString("finished_at", "").take(19).replace('T', ' ')
    if (ok) {
        Text(
            "上次同步 $finished:发出 ${run.optInt("exported")} 条,收到 ${run.optInt("applied")} 条," +
                "上传文件 ${run.optInt("blobs_uploaded")},写入文件 ${run.optInt("files_written")}" +
                if (run.optInt("rejected") > 0) ",拒收 ${run.optInt("rejected")}" else "",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (run.optBoolean("folder_changed")) {
            Text("换了同步文件夹,本机书库已全部重新登记", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
    } else {
        Text("上次同步失败($finished)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}
