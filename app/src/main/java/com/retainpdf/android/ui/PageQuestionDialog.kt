package com.retainpdf.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.BookRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PageQuestionDialog(
    vm: AppViewModel, documentId: String, book: BookRow?, source: PdfDocumentHolder?, translated: PdfDocumentHolder?,
    initialPane: BookPane, initialPage: Int, onDismiss: () -> Unit, onSent: (String) -> Unit,
) {
    val settings by vm.aiSettings.collectAsState()
    val reply by vm.reply.collectAsState()
    val skin = LocalRetainColors.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val dialog = rememberRetainDialogState()
    var pane by remember { mutableStateOf(initialPane) }
    var start by remember { mutableStateOf((initialPage + 1).toString()) }
    var end by remember { mutableStateOf(start) }
    var prompt by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val pdf = checkNotNull(if (pane == BookPane.SOURCE) source else translated)
    val range = QuestionPages.parse(pane, start, end, pdf.pageCount)
    // 换栏或改页码时立即废弃旧预览，避免在提取新范围前误发上一份摘录。
    var excerpt by remember(pdf, range) { mutableStateOf<PageExcerpt?>(null) }
    var error by remember(pdf, range) { mutableStateOf<String?>(null) }
    LaunchedEffect(pdf, range) {
        if (range == null) return@LaunchedEffect
        delay(300)
        try {
            excerpt = range.extract(pdf)
        } catch (e: CancellationException) {
            throw e
        } catch (e: PageTextException) {
            error = e.message
        } catch (_: Exception) {
            error = "提取失败，请调整页码或重新打开文档。"
        }
    }
    val preview = excerpt
    val ready = prompt.isNotBlank() && settings.ready && reply == null && !sending
    RetainDialog(
        onDismiss = onDismiss, dismissEnabled = !sending, state = dialog, closeOnConfirm = false,
        title = "指定页提问",
        confirmLabel = if (sending) "准备中…" else "确认发送", confirmEnabled = ready && preview != null,
        onConfirm = {
            if (ready && preview != null) {
                sending = true
                keyboard?.hide()
                val question = preview.question(prompt)
                scope.launch {
                    try {
                        if (!withContext(Dispatchers.IO) { pdf.matchesDiskFile() }) {
                            excerpt = null
                            error = "文件已变化，请重新打开文档。"
                            return@launch
                        }
                        val id = vm.mainConversation(documentId, book?.title ?: "论文问答")
                        if (vm.askAi(id, documentId, question)) dialog.dismiss { onSent(id) }
                        else error = "另一条回答正在生成，请稍后再试。"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "无法准备提问，请重试。"
                    } finally {
                        sending = false
                    }
                }
            }
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in BookPane.entries) {
                val available = if (option == BookPane.SOURCE) source != null else translated != null
                if (available) RetainChip("使用${option.label}", selected = option == pane, enabled = !sending, onClick = { pane = option })
            }
        }
        Text("PDF 共 ${pdf.pageCount} 页，每次最多 $MAX_QUESTION_PAGES 页、$MAX_EXCERPT_CHARS 字符。", color = skin.muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable
            fun pageField(value: String, label: String, change: (String) -> Unit) {
                RetainField(
                    value = value, onValueChange = { change(it.filter(Char::isDigit).take(9)) }, label = label,
                    modifier = Modifier.weight(1f), enabled = !sending, keyboardType = KeyboardType.Number,
                )
            }
            pageField(start, "起始页") {
                if (end == start) end = it
                start = it
            }
            pageField(end, "结束页") { end = it }
        }
        when {
            range == null -> Text("请填写有效的连续页码，结束页不能早于起始页。", color = skin.danger)
            preview != null -> RetainField(
                value = preview.preview, onValueChange = {}, label = "发送预览 · ${range.label}",
                modifier = Modifier.fillMaxWidth(), readOnly = true, minLines = 2, maxLines = 6,
            )
            error == null -> Text("正在本机提取文字…", color = skin.muted)
        }
        RetainField(
            value = prompt, onValueChange = { prompt = it }, label = "你的问题",
            modifier = Modifier.fillMaxWidth(), enabled = !sending, minLines = 2, maxLines = 4,
        )
        Text("确认后，会将上方摘录、问题、书名和本书主对话历史发给所选模型。摘录随对话保存和同步，不发送整份 PDF 或笔迹。",
            color = skin.muted, style = MaterialTheme.typography.bodySmall)
        val hint = error ?: when {
            !settings.ready -> "请先在设置中配置 AI 接口和模型。"
            reply != null -> "请等当前回答完成后再发送。"
            else -> null
        }
        if (hint != null) Text(hint, color = skin.danger)
    }
}
