package com.retainpdf.android.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CitationReview(
    val message: MessageRow, val snapshot: CitationSnapshot, val title: String, val current: Boolean,
) {
    val references = snapshot.audit(message.content)
}

private const val UNVERIFIED = "本机没有与此回答匹配的摘录，无法核对或跳转。"
private const val STALE = "文件已变化或不可用，仅可核对已发送摘录。"

/** 同步可能改变对话绑定、问题、回答或当前译文任务。实际跳转前重新读取，不复用旧的校验结果。 */
private suspend fun AppViewModel.review(
    snapshot: CitationSnapshot, answer: MessageRow, reader: ReaderPaper?,
    chat: ConversationRow? = null, question: MessageRow? = null,
): CitationReview? = withContext(Dispatchers.IO) {
    val id = snapshot.documentId
    if (chat != null) {
        if (!snapshot.matches(chat, question, answer)) return@withContext null
    } else {
        if (db.citations.read(answer.messageId) != snapshot) return@withContext null
        val matches = db.use {
            val current = library.conversations().firstOrNull { it.conversationId == snapshot.conversationId }
                ?: return@use false
            val messages = library.messages(current.conversationId)
            val user = messages.firstOrNull { it.messageId == snapshot.questionMessageId }
            messages.any { it == answer } && snapshot.matches(current, user, answer)
        }
        if (!matches) return@withContext null
    }
    val book = library.book(id) ?: return@withContext null
    val title = book.title.ifBlank { book.sourceFilename }
    val current = try {
        val source = snapshot.pane == BookPane.SOURCE
        val holder = if (source) reader?.source else reader?.translated
        val file = if (source) library.sourcePdf(book) else translatedPdf(id)?.file
        file != null && (reader == null || (reader.documentId == id && holder != null &&
            holder.file == file && holder.matchesDiskFile())) &&
            snapshot.canLocate(snapshot.pane, snapshot.passages.maxOf { it.page },
                file.pdfVersion(), holder?.pageCount ?: Int.MAX_VALUE)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
    CitationReview(answer, snapshot, title, current)
}

private fun CitationReview.open(reference: CitationReference, onOpen: (ReaderRequest) -> Unit) {
    if (current && reference.evidence.isNotEmpty() && reference in references) {
        onOpen(ReaderRequest(snapshot.documentId, reference.page - 1, reference.pane, snapshot.version))
    }
}

@Composable
internal fun AnswerCitations(
    vm: AppViewModel, chat: ConversationRow, answer: MessageRow, messages: Map<String, MessageRow>,
    preceding: String?, reader: ReaderPaper?, onJump: ((Int, BookPane) -> Unit)?,
    onAudit: (CitationReview) -> Unit, onOpen: (ReaderRequest) -> Unit,
) {
    val skin = LocalRetainColors.current
    val scope = rememberCoroutineScope()
    var loaded by remember(chat, answer, messages) { mutableStateOf(false) }
    var found by remember(chat, answer, messages) { mutableStateOf(false) }
    var review by remember(chat, answer, messages) { mutableStateOf<CitationReview?>(null) }
    // 仅加载当前可见的回答。翻页和切换阅读模式不需要重读整段对话。
    LaunchedEffect(chat, answer, messages, reader?.source, reader?.translated) {
        val snapshot = withContext(Dispatchers.IO) { vm.db.citations.read(answer.messageId) }
        found = snapshot != null
        review = snapshot?.let { vm.review(it, answer, reader, chat, messages[it.questionMessageId]) }
        loaded = true
    }
    if (!loaded) return
    val item = review
    if (item == null) {
        // 上一问只用于显示缺失提示，或沿用原有指定页协议，不从页码猜测全文证据。
        if (found || preceding?.startsWith(FULL_TEXT_PREFIX) == true) {
            Text(UNVERIFIED, Modifier.padding(start = 36.dp), color = skin.muted)
        } else if (onJump != null) {
            val range = preceding?.let(QuestionPages::fromQuestion) ?: return
            val cited = range.citedIn(answer.content)
            if (cited.isNotEmpty()) Row(Modifier.padding(start = 36.dp).horizontalScroll(rememberScrollState())) {
                for (page in cited) RetainChip("查看${range.pageLabel(page)}", false, { onJump(page - 1, range.pane) })
            }
        }
        return
    }
    fun checkAgain(reference: CitationReference?) {
        scope.launch {
            val fresh = vm.review(item.snapshot, answer, reader)
            review = fresh
            if (fresh == null) return@launch
            if (reference == null) onAudit(fresh) else fresh.open(reference, onOpen)
        }
    }
    Column(Modifier.padding(start = 36.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("《${item.title}》", color = skin.ink, fontWeight = FontWeight.Medium)
        if (!item.current) Text(STALE, color = skin.danger)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RetainChip("核对引用", false, { checkAgain(null) })
            for (ref in item.references.filter { it.evidence.isNotEmpty() }) {
                RetainChip("查看${ref.label}", false, { checkAgain(ref) }, enabled = item.current)
            }
        }
        for (ref in item.references.filter { it.evidence.isEmpty() }) {
            Text("${ref.label} · 本轮未发送，无法核对", color = skin.danger)
        }
    }
}

@Composable
internal fun CitationAuditDialog(
    vm: AppViewModel, initial: CitationReview, reader: ReaderPaper?,
    onOpen: (ReaderRequest) -> Unit, onDismiss: () -> Unit,
) {
    val skin = LocalRetainColors.current
    val scope = rememberCoroutineScope()
    var review by remember(initial) { mutableStateOf<CitationReview?>(initial) }
    RetainDialog(onDismiss = onDismiss, title = "回答与引用核对", confirmLabel = null, onConfirm = {},
        dismissLabel = "关闭", maxWidth = 920.dp, scrollContent = false) {
        val item = review
        if (item == null) {
            Text(UNVERIFIED, color = skin.danger)
            return@RetainDialog
        }
        Text("《${item.title}》 · ${item.snapshot.pane.label}", maxLines = 2, color = skin.accent)
        if (!item.current) Text(STALE, color = skin.danger)
        val answer: @Composable () -> Unit = {
            Text("回答", fontWeight = FontWeight.SemiBold, color = skin.accent)
            Text(item.message.content)
        }
        val evidence: @Composable () -> Unit = {
            Text("已发送摘录", fontWeight = FontWeight.SemiBold, color = skin.accent)
            if (item.references.isEmpty()) Text("回答没有可识别的页码引用。", color = skin.muted)
            item.references.filter { it.evidence.isEmpty() }.forEach {
                Text("${it.label} · 本轮未发送，无法核对", color = skin.danger)
            }
            for ((page, passages) in item.snapshot.passages.groupBy { it.page }) {
                val ref = item.references.firstOrNull { it.page == page && it.evidence.isNotEmpty() }
                val label = "${item.snapshot.pane.label}第 $page 页"
                if (ref == null || !item.current) {
                    Text(if (ref == null) "$label · 未引用" else "$label · 文件不可用", color = skin.muted)
                } else {
                    RetainChip("跳至$label", false, {
                        scope.launch {
                            val fresh = vm.review(item.snapshot, item.message, reader)
                            review = fresh
                            fresh?.open(ref) { request -> onDismiss(); onOpen(request) }
                        }
                    })
                }
                for (passage in passages) Text(passage.text)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            val gap = Arrangement.spacedBy(10.dp)
            if (maxWidth >= 420.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = gap) { answer() }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = gap) { evidence() }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = gap) { answer(); evidence() }
            }
        }
    }
}
