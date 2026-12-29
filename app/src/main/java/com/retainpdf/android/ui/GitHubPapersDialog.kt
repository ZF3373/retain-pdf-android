package com.retainpdf.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.retainpdf.android.core.sync.GitHubPapers
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.core.sync.PaperSyncException
import com.retainpdf.android.data.GitHubAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun GitHubPapersDialog(
    vm: AppViewModel,
    onClose: () -> Unit,
    createClient: (File) -> GitHubPapers = { GitHubPapers(it) },
) {
    val context = LocalContext.current.applicationContext
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val account = remember { GitHubAccount(context) }
    var saved by remember { mutableStateOf(account.source()) }
    var source by remember { mutableStateOf(saved ?: PaperSource("", "", "")) }
    var token by remember { mutableStateOf("") }
    var client by remember { mutableStateOf<GitHubPapers?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val idle = client == null && !clearing
    DisposableEffect(Unit) { onDispose { client?.cancel() } }

    fun sync() {
        if (!idle) return
        focus.clearFocus()
        val target = try {
            source.normalized()
        } catch (e: PaperSyncException) {
            message = e.message.orEmpty()
            return
        }
        val entered = token.trim()
        val run = createClient(context.cacheDir)
        client = run
        message = "正在读取文件列表…"
        scope.launch {
            try {
                val report = withContext(Dispatchers.IO) {
                    val credential = entered.ifEmpty { account.tokenFor(target) }
                    run.sync(target, credential, vm.library.paperLibrary { pdf ->
                        PdfDocumentHolder(pdf).use { it.pageCount }
                    }, onListed = {
                        // 仓库、权限和目录均验证通过后才替换旧配置。
                        if (entered.isNotEmpty() || target != saved) account.save(it, credential)
                        saved = it
                        source = it
                        token = ""
                    }, progress = { index, total -> message = "正在处理第 $index / $total 篇" })
                }
                message = when {
                    report.failed > 0 -> report.summary + "。请检查网络、文件大小和 PDF 是否可读。"
                    report.imported + report.existing == 0 -> "指定目录中没有 PDF 文件"
                    else -> report.summary
                }
            } catch (_: CancellationException) {
                message = "已停止，保留已导入的论文"
            } catch (e: PaperSyncException) {
                message = e.message.orEmpty()
            } catch (_: Exception) {
                message = "同步中断，请检查网络和存储空间后重试"
            } finally {
                client = null
                vm.reload()
            }
        }
    }

    fun clear() {
        if (!idle) return
        clearing = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { account.clear() }
                saved = null
                source = PaperSource("", "", "")
                token = ""
                message = "本机配置已清除，书架中的论文已保留"
            } catch (_: Exception) {
                message = "清除配置失败，请重试"
            } finally {
                clearing = false
            }
        }
    }

    RetainDialog(
        title = "同步 GitHub 论文",
        onDismiss = { if (idle) onClose() else client?.cancel() },
        dismissLabel = if (client != null) "停止同步" else "关闭",
        confirmLabel = if (idle) "保存并同步" else null,
        onConfirm = { sync() },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (client != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Text(message)
            Text("只读取 GitHub 上的 PDF，包含子目录。开启电脑版同步后，导入的论文也会同步到已配置的网盘。")
            OutlinedTextField(source.repository, { source = source.copy(repository = it) },
                label = { Text("仓库（owner/repo）") }, singleLine = true, enabled = idle, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(source.branch, { source = source.copy(branch = it) },
                label = { Text("分支（留空用默认分支）") }, singleLine = true, enabled = idle, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(source.folder, { source = source.copy(folder = it) },
                label = { Text("目录（留空用仓库根目录）") }, singleLine = true, enabled = idle, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(token, { token = it },
                label = { Text(if (saved != null) "访问令牌（同一仓库留空复用）" else "GitHub 访问令牌") },
                singleLine = true, enabled = idle, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation())
            Text("请使用仅授权该仓库、Contents 只读的细粒度令牌。验证后加密保存在本机。")
            if (saved != null && idle) TextButton(onClick = { clear() }) { Text("清除本机配置") }
        }
    }
}
