package com.retainpdf.android.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.BookRow
import com.retainpdf.android.data.AddTermResult
import com.retainpdf.android.data.GlossaryEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * 框选后的去处:摘录、提问、存笔记都在这一个弹窗里。
 * 段落菜单的「询问 AI」和 PDF 里的自由框选都走这里,[onSaveNote] 把摘录交给笔记弹窗。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelectionDialog(
    vm: AppViewModel, documentId: String, book: BookRow?, pdf: PdfDocumentHolder, selection: PdfSelection,
    onDismiss: () -> Unit, onSaveNote: (String) -> Unit, onSent: (String) -> Unit,
) {
    val skin = LocalRetainColors.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val dialog = rememberRetainDialogState()
    val settings by vm.aiSettings.collectAsState()
    val reply by vm.reply.collectAsState()
    val fromParagraph = selection.paragraphText != null
    var excerpt by remember { mutableStateOf(selection.paragraphText) }
    var original by remember { mutableStateOf<SelectionText?>(null) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var imageFailed by remember { mutableStateOf(false) }
    var imageMode by remember { mutableStateOf<Boolean?>(null) }
    var prompt by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var termDialog by remember { mutableStateOf(false) }

    LaunchedEffect(selection) {
        if (fromParagraph) return@LaunchedEffect
        excerpt = try {
            selection.extractText(pdf.file).also { original = it }.text
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
    }
    // 无文本层时默认预览截图。仍允许切回文字，手动录入或修正公式。
    val useImage = !fromParagraph && (imageMode ?: (excerpt == ""))
    LaunchedEffect(selection, useImage) {
        if (useImage && image == null) {
            imageFailed = false
            try {
                image = pdf.renderSelection(selection)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                imageFailed = true
            }
        }
    }
    if (termDialog) {
        TermGlossaryDialog(vm, excerpt.orEmpty(), onDismiss = { termDialog = false })
        return
    }
    val canSend = settings.ready && reply == null && !sending && prompt.isNotBlank() &&
        (if (useImage) image != null else !excerpt.isNullOrBlank())
    RetainDialog(
        onDismiss = onDismiss,
        dismissEnabled = !sending,
        state = dialog,
        closeOnConfirm = false,
        title = "询问 AI · ${selection.label}",
        confirmLabel = if (sending) "准备中…" else if (useImage) "发送截图" else "发送文字",
        confirmEnabled = canSend,
        onConfirm = {
            if (canSend && !sending) {
                sending = true
                error = null
                keyboard?.hide()
                val bitmap = if (useImage) image else null
                val question = selection.question(prompt, if (useImage) null else excerpt)
                scope.launch {
                    try {
                        val png = bitmap?.toPng()
                        val id = vm.mainConversation(documentId, book?.title ?: "论文问答")
                        if (vm.askAi(id, documentId, question, png)) dialog.dismiss { onSent(id) }
                        else error = "另一条回答正在生成，请稍后再试。"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "无法准备提问，请重试或重新框选。"
                    } finally {
                        sending = false
                    }
                }
            }
        },
    ) {
        if (!fromParagraph) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RetainChip("选区文字", selected = !useImage, onClick = { imageMode = false }, enabled = !sending)
            RetainChip("选区截图", selected = useImage, onClick = { imageMode = true }, enabled = !sending)
        }
        if (useImage) {
            val preview = image
            val frame = RoundedCornerShape(14.dp)
            when {
                imageFailed -> Text("截图失败，请重新框选或切换到文字。", color = skin.danger)
                preview == null -> Text("正在生成选区截图…", color = skin.muted)
                else -> Image(preview.asImageBitmap(), "选区截图预览",
                    Modifier.fillMaxWidth().heightIn(min = 64.dp, max = 168.dp).clip(frame)
                        .background(Color.White).border(1.dp, skin.line, frame))
            }
            Text(
                (if (excerpt == "") "未提取到文字。" else "") +
                    "仅发送框内 PDF 截图，不含手写批注。需支持图片的模型，截图不存入对话。",
                style = MaterialTheme.typography.bodySmall, color = skin.muted,
            )
        } else if (excerpt == null) {
            Text("正在提取选区文字…", color = skin.muted)
        } else {
            RetainField(
                value = excerpt.orEmpty(),
                onValueChange = { imageMode = false; excerpt = it },
                label = "论文摘录（可修改）",
                modifier = Modifier.fillMaxWidth(),
                enabled = !sending,
                minLines = 2,
                maxLines = 5,
            )
            Text(if (fromParagraph) "仅发送上面的段落文字，摘录将随对话保存。" else "摘录将随对话保存。公式或图表可切换到截图。",
                style = MaterialTheme.typography.bodySmall, color = skin.muted)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            RetainChip(
                label = "存为笔记", selected = false, icon = RetainIcons.BookmarkPlus,
                enabled = !sending && !excerpt.isNullOrBlank(),
                onClick = { dialog.dismiss { onSaveNote(excerpt.orEmpty()) } },
            )
            RetainChip(
                label = "存为术语", selected = false, icon = RetainIcons.Glossary,
                enabled = !sending && !useImage && !excerpt.isNullOrBlank(),
                onClick = { keyboard?.hide(); termDialog = true },
            )
            original?.takeIf { !useImage && it.lines.isNotEmpty() }?.let { selected ->
                RetainChip(
                    label = "高亮原文", selected = false, enabled = !sending && excerpt == selected.text,
                    onClick = {
                        vm.addSourceHighlight(documentId, selection.page, selected.text, selected.lines)
                        dialog.dismiss { onDismiss() }
                    },
                )
            }
            RetainChip("解释选段", selected = false, enabled = !sending, onClick = { prompt = "请用通俗的语言解释选中内容，并说明关键概念。" })
            if (!fromParagraph) RetainChip("推导公式", selected = false, enabled = !sending, onClick = {
                imageMode = true
                prompt = "请逐一说明公式中的符号和前提，再分步推导这个公式。"
            })
            RetainChip("翻译", selected = false, enabled = !sending, onClick = { prompt = "请将选中内容翻译成中文，保留专业术语和公式。" })
        }
        RetainField(
            value = prompt, onValueChange = { prompt = it }, label = "你的问题",
            modifier = Modifier.fillMaxWidth(), enabled = !sending, minLines = 2, maxLines = 4,
        )
        val hint = when {
            !settings.ready -> "请先在设置 → AI 接口中配置模型和 API Key。"
            reply != null -> "AI 正在生成回答，完成后可发送。"
            else -> error
        }
        if (hint != null) Text(hint, color = skin.danger)
    }
}

@Composable
private fun TermGlossaryDialog(vm: AppViewModel, sentence: String, onDismiss: () -> Unit) {
    val glossaries by vm.glossaries.collectAsState()
    val settings by vm.aiSettings.collectAsState()
    val editable = glossaries.filter { it.editable }
    val skin = LocalRetainColors.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val dialog = rememberRetainDialogState()
    var source by remember { mutableStateOf(sentence.trim().takeIf { '\n' !in it && it.length <= 80 }.orEmpty()) }
    var original by remember { mutableStateOf(sentence.trim()) }
    var definition by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(editable.singleOrNull()?.glossaryId) }
    var explaining by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val target = editable.firstOrNull { it.glossaryId == selected }
    val busy = saving || explaining || dialog.closing
    val ready = !busy && source.isNotBlank() && original.isNotBlank()
    RetainDialog(onDismiss = onDismiss, state = dialog, title = "加入术语表",
        dismissEnabled = !saving, confirmLabel = "保存", closeOnConfirm = false,
        confirmEnabled = ready && target != null && definition.isNotBlank(), onConfirm = {
            if (ready && !saving && target != null && definition.isNotBlank()) {
                saving = true
                error = null
                keyboard?.hide()
                scope.launch {
                    try {
                        val entry = GlossaryEntry(source.trim(), definition.trim(), original.trim())
                        when (vm.addGlossaryEntry(target.glossaryId, entry)) {
                            AddTermResult.ADDED -> dialog.dismiss()
                            AddTermResult.DUPLICATE -> error = "此表已有同名术语，请修改术语或另选一张表。"
                            AddTermResult.UNAVAILABLE -> error = "术语表已删除或不支持编辑，请重新选择。"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "保存失败，请检查术语表后重试。"
                    } finally {
                        saving = false
                    }
                }
            }
        }) {
        RetainField(source, { source = it; error = null }, label = "术语", placeholder = "填写原句中的术语",
            modifier = Modifier.fillMaxWidth(), enabled = !busy)
        RetainField(original, { original = it }, label = "原句", modifier = Modifier.fillMaxWidth(),
            enabled = !busy, minLines = 2, maxLines = 4)
        Text(if (settings.ready) "点「生成释义」只发送术语与原句，不写入对话。也可以手动填写。"
            else "可手动填写释义。配置 AI 接口后可生成释义。", color = skin.muted)
        RetainChip(if (explaining) "正在生成…" else "生成释义", false, {
            if (!explaining && ready) {
                explaining = true
                keyboard?.hide()
                error = null
                scope.launch {
                    try {
                        definition = withContext(Dispatchers.IO) { vm.ai.explainTerm(source, original) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "无法生成释义，请重试或手动填写。"
                    } finally {
                        explaining = false
                    }
                }
            }
        }, enabled = ready && settings.ready)
        RetainField(definition, { definition = it }, label = "上下文释义", modifier = Modifier.fillMaxWidth(),
            enabled = !busy, minLines = 2, maxLines = 5)
        error?.let { Text(it, color = skin.danger) }
        if (editable.isEmpty()) {
            Text("请先在术语表页面新建可编辑的术语表。", color = skin.danger)
        } else {
            Text("选择术语表 · 保存后释义作为译文，原句作为备注", color = skin.muted)
            editable.forEach { glossary ->
                RetainChip(glossary.name, selected = glossary.glossaryId == selected,
                    onClick = { selected = glossary.glossaryId; error = null }, enabled = !busy)
            }
        }
    }
}

private suspend fun Bitmap.toPng(): ByteArray = withContext(Dispatchers.Default) {
    val bytes = ByteArrayOutputStream()
    check(compress(Bitmap.CompressFormat.PNG, 100, bytes))
    bytes.toByteArray()
}
