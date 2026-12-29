package com.retainpdf.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.AnnotationBackup
import com.retainpdf.android.data.translationPdf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.coroutineContext

internal data class BackupScope(val documentId: String?, val title: String)

private suspend fun copyBackup(input: InputStream, output: OutputStream) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        coroutineContext.ensureActive()
        val size = input.read(buffer)
        if (size < 0) return
        output.write(buffer, 0, size)
    }
}

/** 只在书架或设置页进入，阅读器的画布和撤销栈不会跨越一次恢复。 */
@Composable
internal fun AnnotationBackupDialog(vm: AppViewModel, book: BackupScope, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val skin = LocalRetainColors.current
    var busy by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<AnnotationBackup.Preview?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var staged by remember { mutableStateOf<File?>(null) }
    DisposableEffect(Unit) { onDispose { staged?.delete() } }

    fun discard() {
        staged?.delete()
        staged = null
        preview = null
    }

    // 文件选择器可能由云盘提供。先在私有缓存中准备文件，避免等待外部存储时占用数据库。
    fun run(label: String, action: suspend () -> Unit) {
        if (busy != null) return
        busy = label
        notice = null
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                discard()
                error = (e as? AnnotationBackup.BackupException)?.message ?: "操作失败，请检查文件、读写权限和剩余空间。"
            } finally {
                busy = null
            }
        }
    }

    suspend fun readBackup(file: File, expected: AnnotationBackup.Preview?) = withContext(inkIo) {
        val job = coroutineContext
        file.inputStream().use { input ->
            vm.db.use { sql ->
                val target = AnnotationBackup.Target(book.documentId, translatedPages = { id ->
                    try {
                        sql.translationPdf(vm.db.dataRoot, id)?.file?.let { pdf -> PdfDocumentHolder(pdf).use { it.pageCount } }
                    } catch (_: Exception) {
                        null
                    }
                }, checkActive = { job.ensureActive() })
                if (expected == null) AnnotationBackup.preview(sql, input, target)
                else {
                    AnnotationBackup.import(sql, input, target, expected)
                    expected
                }
            }
        }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = staged
        if (uri == null || file == null) discard() else run("正在保存备份…") {
            withContext(Dispatchers.IO) {
                file.inputStream().use { input ->
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { copyBackup(input, it) }
                }
            }
            discard()
            notice = "批注备份已保存"
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) run("正在检查备份…") {
            val file = File.createTempFile("ink-restore-", ".tmp", context.cacheDir)
            staged = file
            withContext(Dispatchers.IO) {
                checkNotNull(context.contentResolver.openInputStream(uri)).buffered().use { input ->
                    input.mark(128)
                    AnnotationBackup.checkHeader(DataInputStream(input))
                    input.reset()
                    file.outputStream().use { copyBackup(input, it) }
                }
            }
            preview = readBackup(file, null)
        }
    }

    val plan = preview
    RetainDialog(
        title = if (plan == null) "本地批注备份" else "恢复预览",
        onDismiss = { if (busy == null) onClose() },
        dismissLabel = when {
            busy != null -> "请稍候"
            plan == null -> "关闭"
            else -> "取消"
        },
        confirmLabel = if (plan != null && plan.additions > 0) "确认恢复" else null,
        confirmEnabled = busy == null,
        onConfirm = {
            if (plan != null) run("正在恢复批注…") {
                readBackup(checkNotNull(staged), plan)
                discard()
                notice = "已恢复 ${plan.additions} 项批注"
            }
        },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (book.documentId == null) "全书库 · 不受搜索或筛选影响" else "《${book.title}》")
            if (plan != null) {
                Text("${plan.books} 本书 · 笔迹 ${plan.strokes} · 插图 ${plan.photos} · 录音 ${plan.recordings}")
                Text("将新增 ${plan.additions} 项，跳过重复 ${plan.duplicates} 项、冲突 ${plan.conflicts} 项。")
                if (plan.unavailable > 0) {
                    Text("冲突中有 ${plan.unavailable} 项找不到对应书籍、译文任务或页码。请先同步或导入相应文件。", color = skin.danger)
                }
                Text("同页同序号的笔迹或插图、同一时刻的录音若内容不同，保留本机版本。", color = skin.muted)
            } else {
                Text("备份含手写笔迹、插图和录音，不含 PDF、收藏笔记、对话或账号设置。文件未加密，请妥善保存。")
                Text("换设备时请先同步或导入相同的书籍。选择备份后可先核对数量和冲突。", color = skin.muted)
                Button(modifier = Modifier.fillMaxWidth(), enabled = busy == null, onClick = {
                    run("正在整理批注…") {
                        val file = File.createTempFile("ink-export-", ".tmp", context.cacheDir)
                        staged = file
                        withContext(inkIo) {
                            val job = coroutineContext
                            file.outputStream().use { output ->
                                vm.db.use { sql -> AnnotationBackup.write(sql, book.documentId, output) { job.ensureActive() } }
                            }
                        }
                        create.launch("RetainPDF-${if (book.documentId == null) "library" else "book"}-${System.currentTimeMillis()}.rpdfink")
                    }
                }) { Text("导出批注备份") }
                OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = busy == null, onClick = {
                    run("打开文件…") { open.launch(arrayOf("*/*")) }
                }) { Text("从备份恢复") }
            }
            busy?.let { Text(it, color = skin.muted) }
            error?.let { Text(it, color = skin.danger) }
            notice?.let { Text(it, color = skin.ok) }
        }
    }
}
