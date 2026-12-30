package com.retainpdf.android.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.retainpdf.android.core.sync.GITHUB_SYNC_FOLDER
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.core.sync.PaperSyncException
import com.retainpdf.android.core.sync.syncTarget
import com.retainpdf.android.sync.SyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun SyncScreen(sync: SyncManager, toast: (String) -> Unit, syncNow: () -> Unit) {
    val status by sync.status.collectAsState()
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

    var saved by remember { mutableStateOf(sync.githubSource()) }
    val emptySource = PaperSource("", "", GITHUB_SYNC_FOLDER)
    var github by remember { mutableStateOf(saved ?: emptySource) }
    var token by remember { mutableStateOf("") }
    var confirm by remember(transport, github, token) { mutableStateOf(false) }
    val usingGitHub = transport == "github"
    val active = when (status.settings.transport) {
        "github" -> "GitHub 网盘 · ${saved?.repository.orEmpty()} / ${saved?.folder.orEmpty()}"
        "webdav" -> "WebDAV"
        else -> "网盘文件夹"
    }

    fun configureGitHub(enable: Boolean) {
        if (testing) return
        val target = try {
            github.syncTarget()
        } catch (e: PaperSyncException) {
            testResult = e.message
            toast(e.message.orEmpty())
            return
        }
        if (enable && !confirm) {
            confirm = true
            testResult = null
            toast("请在 GitHub 网盘设置中确认同步范围")
            return
        }
        confirm = false
        testing = true
        testResult = null
        scope.launch {
            try {
                val (ok, message) = sync.configureGitHub(target, token, deviceName, enable)
                if (ok && enable) {
                    saved = target
                    github = target
                    token = ""
                }
                testResult = message
            } finally {
                testing = false
            }
        }
    }

    fun clearGitHub() {
        testing = true
        confirm = false
        scope.launch {
            try {
                sync.clearGitHub()
                saved = null
                github = emptySource
                token = ""
                testResult = "网盘配置已清除，本机和仓库中的书库均已保留"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                testResult = "清除网盘配置失败，请重试"
            } finally {
                testing = false
            }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val persisted = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, flags)
            }.isSuccess
            if (!persisted) {
                toast("系统没有授予这个文件夹的长期访问权限，请换一个本地同步文件夹")
                return@rememberLauncherForActivityResult
            }
            folderUri = uri.toString()
            if (status.settings.transport == "folder") sync.updateSettings(folderUri = uri.toString())
        }
    }

    val skin = LocalRetainColors.current
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.fillMaxWidth().paperCard(skin).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(RetainIcons.CloudSync, null, tint = skin.accent)
                    Spacer(Modifier.width(8.dp))
                    Text(if (status.settings.enabled) "正在使用 $active" else "开启书库同步", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    RetainSwitch(
                        checked = status.settings.enabled,
                        enabled = !testing,
                        onCheckedChange = { checked ->
                            if (!checked) {
                                sync.updateSettings(enabled = false)
                                testResult = null
                                return@RetainSwitch
                            }
                            if (usingGitHub) {
                                if (confirm) return@RetainSwitch
                                configureGitHub(true)
                                return@RetainSwitch
                            }
                            val error = sync.updateSettings(
                                enabled = checked,
                                transport = transport,
                                folderUri = folderUri.ifBlank { null },
                                webdavUrl = webdavUrl.ifBlank { null },
                                webdavUsername = webdavUsername.ifBlank { null },
                                webdavPassword = webdavPassword.ifBlank { null },
                                deviceName = deviceName.ifBlank { null },
                            )
                            if (error != null) toast(error)
                        },
                    )
                }
                Text(
                    "设备使用同一同步位置，即可双向同步原文、译文、书架、阅读状态、笔记、文字高亮和 AI 对话。手写、插图与录音请另做批注备份。",
                    style = MaterialTheme.typography.bodySmall,
                    color = skin.muted,
                )
        }

        Column(Modifier.fillMaxWidth().paperCard(skin).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("同步位置", style = MaterialTheme.typography.titleSmall)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val scrollable = maxWidth < 408.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                    RetainPillTabs(
                        tabs = listOf(
                            RetainTab("folder", "网盘文件夹", RetainIcons.Folder),
                            RetainTab("webdav", "WebDAV", RetainIcons.CloudSync),
                            RetainTab("github", "GitHub 网盘", RetainIcons.CloudSync),
                        ),
                        active = transport,
                        onChange = { if (!testing) { transport = it; testResult = null; token = "" } },
                        modifier = Modifier.fillMaxWidth(),
                        stretch = !scrollable,
                        scrollable = scrollable,
                    )
                }
                if (usingGitHub) {
                    Text(
                        "请使用已创建 README 的私有仓库。细粒度令牌只授权该仓库的 Contents 读写权限，验证后加密保存在本机。测试连接不提交文件。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                    )
                    GitHubFields(
                        github, { github = it; testResult = null }, token, { token = it; testResult = null },
                        saved != null, !testing, "专用目录（留空用 $GITHUB_SYNC_FOLDER）",
                    )
                } else if (transport == "folder") {
                    Text(
                        "选择网盘客户端同步到本机的文件夹(坚果云「文件同步」、FolderSync 的本地目录等),或网盘 App 通过系统文件选择器暴露的目录。电脑版选的是同一个网盘目录。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    RetainButton(
                        if (folderUri.isBlank()) "选择同步文件夹" else "重新选择文件夹",
                        onClick = { folderPicker.launch(null) },
                        icon = RetainIcons.Folder,
                        tone = RetainTone.TONAL,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (folderUri.isNotBlank()) {
                        Text(folderUri, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                } else {
                    Text(
                        "坚果云:https://dav.jianguoyun.com/dav/<你的同步目录>(密码用「应用密码」);群晖/Nextcloud 填 WebDAV 目录地址。与电脑版设置里的 WebDAV 地址一致。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    RetainField(
                        value = webdavUrl, onValueChange = { webdavUrl = it },
                        label = "WebDAV 地址", modifier = Modifier.fillMaxWidth(),
                    )
                    RetainField(
                        value = webdavUsername, onValueChange = { webdavUsername = it },
                        label = "账号", modifier = Modifier.fillMaxWidth(),
                    )
                    RetainField(
                        value = webdavPassword, onValueChange = { webdavPassword = it },
                        label = if (status.settings.webdavHasPassword) "密码(已保存,留空不改)" else "密码",
                        modifier = Modifier.fillMaxWidth(),
                        password = true,
                    )
                }
                RetainField(
                    value = deviceName, onValueChange = { deviceName = it }, enabled = !testing,
                    label = "设备名(其它设备上显示)", modifier = Modifier.fillMaxWidth(),
                )
                if (usingGitHub && confirm) {
                    val target = github.syncTarget()
                    Text(
                        "将整个书库同步到 ${target.repository}（${target.branch.ifEmpty { "默认分支" }}）的 ${target.folder}。删除也会同步，历史提交可保留原文件。仓库内的书库数据未加密。",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RetainButton("确认开启同步", onClick = { configureGitHub(true) })
                        RetainButton("取消", onClick = { confirm = false }, tone = RetainTone.GHOST)
                    }
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (usingGitHub) {
                        RetainButton("保存并开启", onClick = { configureGitHub(true) }, enabled = !testing)
                    } else RetainButton("保存设置", enabled = !testing, onClick = {
                        val error = sync.updateSettings(
                            transport = transport,
                            folderUri = folderUri.ifBlank { null },
                            webdavUrl = webdavUrl.ifBlank { null },
                            webdavUsername = webdavUsername.ifBlank { null },
                            webdavPassword = webdavPassword.ifBlank { null },
                            deviceName = deviceName.ifBlank { null },
                        )
                        toast(error ?: "设置已保存")
                    })
                    RetainButton(
                        "测试连接",
                        enabled = !testing,
                        onClick = {
                            if (usingGitHub) {
                                configureGitHub(false)
                            } else {
                                testing = true
                                testResult = null
                                scope.launch {
                                    val (ok, message) = sync.testConnection(
                                        transport, folderUri.ifBlank { null }, webdavUrl.ifBlank { null },
                                        webdavUsername.ifBlank { null }, webdavPassword.ifBlank { null },
                                    )
                                    testResult = (if (ok) "✅ " else "❌ ") + message
                                    testing = false
                                }
                            }
                        },
                        tone = RetainTone.TONAL,
                    )
                }
                testResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (usingGitHub && saved != null && !confirm) {
                    RetainChip("清除网盘配置", selected = false, enabled = !testing && !status.running, onClick = { clearGitHub() })
                }
        }

        Column(Modifier.fillMaxWidth().paperCard(skin).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("同步状态", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    RetainButton(
                        "立即同步",
                        onClick = { syncNow() },
                        enabled = !testing && !status.running && status.settings.enabled &&
                            transport == status.settings.transport && (!usingGitHub || (github == saved && token.isEmpty())),
                    )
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
                    "应用运行时每 60 秒自动同步一轮。立即同步使用已保存的设置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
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
