package com.retainpdf.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.BookRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FullTextQuestionDialog(
    vm: AppViewModel, documentId: String, book: BookRow?, browser: PageBrowser, mode: ReaderMode,
    onDismiss: () -> Unit, onSent: (String) -> Unit,
) {
    val settings by vm.aiSettings.collectAsState()
    val reply by vm.reply.collectAsState()
    val skin = LocalRetainColors.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val dialog = rememberRetainDialogState()
    var pane by remember {
        mutableStateOf(if (mode == ReaderMode.TRANSLATED) BookPane.TRANSLATED else browser.documents.keys.first())
    }
    val doc = browser.documents.getValue(pane)
    val pdf = doc.holder
    var chapter by remember(doc) { mutableStateOf<Int?>(null) }
    var picking by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf("") }
    var preview by remember(doc, chapter, prompt) { mutableStateOf<FullTextPreview?>(null) }
    var error by remember(doc, chapter, prompt) { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    val busy = progress != null || sending
    LaunchedEffect(doc) {
        if (doc.outline == null) try {
            doc.outline = pdf.readOutline()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "目录读取失败，仍可检索全篇。"
        }
    }
    val outline = doc.outline
    val pages = chapter?.let { outline?.chapterPages(it, pdf.pageCount) } ?: (1..pdf.pageCount)
    if (picking && outline != null) {
        RetainDialog(title = "选择章节", onDismiss = { picking = false }, confirmLabel = null,
            onConfirm = {}, scrollContent = false) {
            LazyColumn(Modifier.fillMaxWidth()) {
                item { RetainChip("全篇", chapter == null, { chapter = null; picking = false }) }
                itemsIndexed(outline.chapters) { index, item ->
                    val range = outline.chapterPages(index, pdf.pageCount)
                    if (range != null) {
                        Column(Modifier.fillMaxWidth().clickable { chapter = index; picking = false }
                            .padding(start = (item.depth.coerceAtMost(4) * 10).dp, top = 10.dp, bottom = 10.dp)) {
                            Text(item.title, color = if (chapter == index) skin.accent else skin.ink)
                            Text("第 ${range.first}–${range.last} 页", color = skin.muted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        return
    }

    fun retrieve() {
        val query = prompt.trim()
        if (questionTerms(query).isEmpty()) {
            error = "请在问题中写出论文里的关键词，例如方法名或数据集名。"
            return
        }
        progress = "正在检索…"
        error = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    check(pdf.matchesDiskFile())
                    vm.db.fullText.indexed(documentId, pane, pdf.file, { page, total ->
                        progress = "正在建立索引 · $page / $total 页"
                    }) { index, version, job ->
                        FullTextPreview(documentId, pane, pages, version, query,
                            index.retrieve(query, pages, job), index.coverage())
                    }.also { check(it.isCurrent(vm, pdf)) }
                }
                if (result.passages.isEmpty()) {
                    error = "未找到相关段落，请换用正文里的关键词。\n${result.coverage.notice()}"
                } else preview = result
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "无法检索当前文件，请检查存储空间或重新打开文档。"
            } finally {
                progress = null
            }
        }
    }

    fun send(reviewed: FullTextPreview, saveNote: Boolean = false) {
        if (sending || dialog.closing || reviewed.passages.isEmpty()) return
        sending = true
        error = null
        scope.launch {
            try {
                if (!withContext(Dispatchers.IO) { reviewed.isCurrent(vm, pdf) }) {
                    preview = null
                    error = "文件已变化，请重新打开文档。"
                    return@launch
                }
                val id = vm.mainConversation(documentId, book?.title ?: "论文问答")
                val request = if (saveNote) reviewed.copy(prompt = READING_NOTE_PROMPT) else reviewed
                val started = vm.askAi(id, documentId, request.question(),
                    reviewed = ReviewedQuestion(request, pdf, saveNote))
                if (started) dialog.dismiss { onSent(id) }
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

    val reviewed = preview
    val ready = !busy && !dialog.closing && prompt.isNotBlank() &&
        (reviewed == null || (reviewed.passages.isNotEmpty() && settings.ready && reply == null))
    RetainDialog(title = "全文提问", state = dialog, onDismiss = onDismiss, dismissEnabled = !sending,
        confirmLabel = if (reviewed == null) "查找摘录" else "确认发送", closeOnConfirm = false,
        confirmEnabled = ready, onConfirm = {
            if (ready && !sending && progress == null) {
                keyboard?.hide()
                if (reviewed != null) send(reviewed) else retrieve()
            }
        }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in browser.documents.keys) {
                RetainChip("使用${option.label}", option == pane, { pane = option }, enabled = !busy)
            }
        }
        val title = chapter?.let { outline?.chapters?.getOrNull(it)?.title } ?: "全篇"
        val available = outline?.chapters?.any { it.page != null } == true
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("$title · 第 ${pages.first}–${pages.last} 页", Modifier.weight(1f), color = skin.muted)
            if (available) RetainChip("选择章节", chapter != null, { picking = true }, enabled = !busy)
        }
        if (outline != null && !available) Text("这份 PDF 没有可定位的章节目录。", color = skin.muted)
        RetainField(prompt, { prompt = it }, label = "你的问题", placeholder = "输入问题，尽量使用正文中的关键词",
            modifier = Modifier.fillMaxWidth(), enabled = !busy, minLines = 2, maxLines = 4)
        progress?.let { Text(it, color = skin.accent) }
        if (reviewed == null) {
            Text("先在本机查找相关段落，可逐条移除。检索和取消都不会发送请求。", color = skin.muted)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("发送预览 · ${reviewed.passages.size} 段", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                RetainChip("重新检索", false, { preview = null; retrieve() }, enabled = !busy)
            }
            RetainChip("生成精读笔记", selected = false, enabled = ready,
                onClick = { keyboard?.hide(); send(reviewed, saveNote = true) })
            Text("仅发送保留的摘录和问题或笔记指令。五部分笔记自动保存。对话和笔记可同步，摘录只缓存在本机，可在全文搜索中清除。", color = skin.muted)
            if (reviewed.passages.isEmpty()) Text("已移除全部摘录。请重新检索或修改问题。", color = skin.muted)
            if (!settings.ready) Text("请先在设置中配置 AI 接口和模型。", color = skin.danger)
            if (reply != null) Text("请等当前回答结束后再发送。", color = skin.muted)
            if (reviewed.coverage.missing.isNotEmpty()) Text(reviewed.coverage.notice(), color = skin.muted)
        }
        error?.let { Text(it, color = skin.danger) }
        reviewed?.passages?.forEachIndexed { i, passage ->
            Column(Modifier.fillMaxWidth().background(skin.bg).padding(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${pane.label}第 ${passage.page} 页", Modifier.weight(1f), color = skin.accent)
                    RetainChip("移除", false, {
                        preview = reviewed.copy(passages = reviewed.passages.filterIndexed { j, _ -> j != i })
                    }, enabled = !busy)
                }
                Text(passage.text, color = skin.ink)
            }
        }
    }
}
