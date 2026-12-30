package com.retainpdf.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.ConversationRow
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.IMAGE_QUESTION_PREFIX
import com.retainpdf.android.data.TEXT_QUESTION_PREFIX
import com.retainpdf.android.data.MessageRow

/**
 * AI 问答:与电脑版同一套对话表(ask_conversations / ask_conversation_messages),
 * 电脑上聊的同步过来接着聊;平板上用设置里填的 API Key 直连模型接口。
 */
@Composable
internal fun ConversationsScreen(vm: AppViewModel, bottomBar: @Composable BoxScope.() -> Unit = {},
    onOpen: (ReaderRequest) -> Unit,
) {
    val conversations by vm.conversations.collectAsState()
    val settings by vm.aiSettings.collectAsState()
    var openId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<ConversationRow?>(null) }
    var showNewDialog by remember { mutableStateOf(false) }
    val current = conversations.firstOrNull { it.conversationId == openId }

    if (current == null) {
        val skin = LocalRetainColors.current
        val startChat = {
            if (settings.ready) showNewDialog = true else vm.toast("先到设置 → AI 接口填好 API Key 与模型")
        }
        RetainListWithFab(bottomBar, "新对话", startChat, showFab = conversations.isNotEmpty()) { bottomInset ->
            if (conversations.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).padding(bottom = bottomInset)
                        .verticalScroll(rememberScrollState()).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        Modifier.size(64.dp),
                        shape = RoundedCornerShape(22.dp),
                        color = skin.accentWeak,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(RetainIcons.Sparkles, null, Modifier.size(30.dp), tint = skin.accent)
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Text("把问题交给你的阅读助手", style = MaterialTheme.typography.headlineSmall, color = skin.ink)
                    Spacer(Modifier.height(7.dp))
                    Text(
                        if (settings.ready) "从论文总结、概念解释或下一步阅读开始。"
                        else "先在设置 → AI 接口完成配置，再开始提问。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = skin.muted,
                    )
                    Spacer(Modifier.height(20.dp))
                    RetainButton("新建对话", icon = RetainIcons.Plus, onClick = startChat)
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 18.dp, bottom = bottomInset),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "conversation-header") {
                        ConversationListHeader(conversations.size, settings.ready)
                    }
                    items(conversations, key = { it.conversationId }) { conversation ->
                        ConversationCard(
                            conversation,
                            onClick = { openId = conversation.conversationId },
                            onDelete = { deleteTarget = conversation },
                        )
                    }
                }
            }
        }
    } else {
        var audit by remember(current.conversationId) { mutableStateOf<CitationReview?>(null) }
        ChatPane(vm, current, settings.ready, onBack = { openId = null }, onAudit = { audit = it }, onOpen = onOpen)
        audit?.let { CitationAuditDialog(vm, it, null, onOpen) { audit = null } }
    }

    deleteTarget?.let { target ->
        RetainDialog(
            onDismiss = { deleteTarget = null },
            title = "删除对话「${target.title.ifBlank { "未命名" }}」?",
            confirmLabel = "删除",
            onConfirm = {
                if (openId == target.conversationId) openId = null
                vm.deleteConversation(target.conversationId)
                deleteTarget = null
            },
        ) {
            Text("消息一起删除,并通过同步在其它设备上删除。此操作不可撤销。")
        }
    }

    if (showNewDialog) {
        NewConversationDialog(vm, onDismiss = { showNewDialog = false }) { id ->
            showNewDialog = false
            openId = id
        }
    }
}

@Composable
private fun NewConversationDialog(vm: AppViewModel, onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    val books by vm.books.collectAsState()
    var selectedBook by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val skin = LocalRetainColors.current
    val visibleBooks = books.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }.take(30)
    RetainDialog(
        onDismiss = onDismiss,
        title = "新对话",
        confirmLabel = "开始",
        onConfirm = {
            val book = books.firstOrNull { it.documentId == selectedBook }
            vm.newConversation(selectedBook, book?.title ?: "全局对话", onOpen)
        },
    ) {
        Text(
            "全局对话什么都能问;选一本书,AI 会知道你在读它。同一本书只有一个开着的对话,已有的会直接打开。",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        RetainSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = "搜索书名",
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Card(
            onClick = { selectedBook = null },
            colors = CardDefaults.cardColors(containerColor = if (selectedBook == null) skin.selection else Color.Transparent),
        ) {
            Text("全局对话", Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        }
        visibleBooks.forEach { book ->
            Card(
                onClick = { selectedBook = book.documentId },
                colors = CardDefaults.cardColors(containerColor = if (selectedBook == book.documentId) skin.selection else Color.Transparent),
            ) {
                Text(book.title, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), maxLines = 1)
            }
        }
        if (visibleBooks.isEmpty()) {
            Text("没有找到匹配的书", color = skin.muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPane(
    vm: AppViewModel, conversation: ConversationRow, ready: Boolean, onBack: () -> Unit,
    onAskPages: (() -> Unit)? = null, onJump: ((Int, BookPane) -> Unit)? = null,
    reader: ReaderPaper? = null,
    onAskFullText: (() -> Unit)? = null,
    onAudit: (CitationReview) -> Unit, onOpen: (ReaderRequest) -> Unit,
) {
    BackHandler(onBack = onBack)
    val id = conversation.conversationId
    val reply by vm.reply.collectAsState()
    val mine = reply?.takeIf { it.conversationId == id }
    val streaming = mine?.text
    // 其它对话生成时，当前对话仍可浏览，不应被全局 busy 状态锁住。
    val busy = mine != null
    var messages by remember(id) { mutableStateOf(emptyList<MessageRow>()) }
    LaunchedEffect(id, conversation.updatedAt, mine?.questionSaved) {
        messages = vm.messages(id)
    }
    val byId = remember(messages) { messages.associateBy { it.messageId } }
    val books by vm.books.collectAsState()
    val skin = LocalRetainColors.current
    var input by remember(id) { mutableStateOf("") }
    val listState = rememberLazyListState()
    val bookTitle = books.firstOrNull { it.documentId == conversation.documentId }?.title
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun send(question: String) {
        val value = question.trim()
        if (value.isEmpty() || busy) return
        // 重试选区文字仍只发用户校对过的摘录。
        if (vm.askAi(id, conversation.documentId, value,
                includePaper = !value.startsWith(TEXT_QUESTION_PREFIX), reader = reader)) {
            input = ""
            keyboard?.hide()
        } else {
            vm.toast("另一个对话正在生成回答，请稍后再试")
        }
    }

    LaunchedEffect(messages.size, streaming) {
        val count = messages.size + if (streaming != null) 1 else 0
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    // 键盘占用的空间从消息列表扣除，输入栏贴在可用区域底部。
    Column(Modifier.fillMaxSize().imePadding()) {
        ChatHeader(conversation, bookTitle, onBack, onAskPages, onAskFullText)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().background(skin.bg),
            state = listState,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (messages.isEmpty() && streaming == null) {
                item(key = "welcome") {
                    ChatWelcome(onPrompt = { input = it })
                }
            }
            itemsIndexed(messages, key = { _, message -> message.messageId }) { index, message ->
                val retryQuestion = if (message.role == "assistant" && message.status == "failed") {
                    messages.getOrNull(index - 1)?.takeIf { it.role == "user" }?.content
                } else null
                val needsImage = retryQuestion?.startsWith(IMAGE_QUESTION_PREFIX) == true
                val fullText = retryQuestion?.startsWith(FULL_TEXT_PREFIX) == true
                val needsPreview = fullText || retryQuestion?.let { QuestionPages.fromQuestion(it) } != null
                ChatBubble(
                    when {
                        needsImage -> message.copy(error = "${message.error.orEmpty()}\n截图未保存，请重新框选提问。")
                        fullText -> message.copy(error = "${message.error.orEmpty()}\n请在全文提问中重新检索并确认摘录。")
                        needsPreview -> message.copy(error = "${message.error.orEmpty()}\n请在阅读器中重新选择页码并确认摘录。")
                        else -> message
                    },
                    onCopy = if (message.role == "assistant" && message.content.isNotBlank()) {
                        {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("AI 回答", message.content))
                            vm.toast("已复制回答")
                        }
                    } else null,
                    onRetry = if (retryQuestion != null && !needsImage && !needsPreview && ready && !busy) {
                        { send(retryQuestion) }
                    } else null,
                )
                if (conversation.documentId != null && message.role == "assistant" && message.status == "complete") {
                    val preceding = messages.getOrNull(index - 1)?.takeIf { it.role == "user" }?.content
                    AnswerCitations(vm, conversation, message, byId, preceding, reader, onJump, onAudit, onOpen)
                }
            }
            streaming?.let { partial ->
                item(key = "streaming") {
                    ChatBubble(MessageRow("streaming", Int.MAX_VALUE, "assistant", partial, "", "streaming"))
                }
            }
        }
        ChatComposer(
            input = input,
            onInput = { input = it },
            ready = ready,
            busy = busy,
            paperHint = if (conversation.documentId == null) null else paperHint(reader),
            onSend = { send(input) },
            onStop = vm::stopAi,
        )
    }
}

private fun paperHint(reader: ReaderPaper?): String {
    val source = when {
        reader == null -> "原译文"
        reader.translated == null -> "原文"
        reader.source == null -> "译文"
        else -> "原译文"
    }
    val pages = if (reader == null || reader.page == 1) "首页" else "首页和第 ${reader.page} 页"
    return "随问题发送可用的${source}${pages}摘录及摘要"
}

@Composable
private fun ConversationListHeader(count: Int, ready: Boolean) {
    val skin = LocalRetainColors.current
    Row(
        Modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("最近的对话", style = MaterialTheme.typography.titleLarge, color = skin.ink)
            Text("在不同设备之间继续你的阅读思路", style = MaterialTheme.typography.bodySmall, color = skin.muted)
        }
        Surface(
            shape = CircleShape,
            color = if (ready) skin.okWeak else skin.warnWeak,
        ) {
            Text(
                if (ready) "$count 个对话 · 已就绪" else "需要配置接口",
                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium,
                color = if (ready) skin.ok else skin.warn,
            )
        }
    }
}

@Composable
internal fun ConversationCard(conversation: ConversationRow, onClick: () -> Unit, onDelete: () -> Unit) {
    val skin = LocalRetainColors.current
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = skin.paper),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(Modifier.size(42.dp), shape = RoundedCornerShape(14.dp), color = skin.accentWeak) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(RetainIcons.Message, null, Modifier.size(20.dp), tint = skin.accent)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    conversation.title.ifBlank { "未命名对话" },
                    style = MaterialTheme.typography.titleMedium,
                    color = skin.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Surface(shape = CircleShape, color = skin.selection) {
                        Text(
                            if (conversation.documentId != null) "按书" else "全局",
                            Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = skin.muted,
                        )
                    }
                    Text(formatCardDate(conversation.updatedAt), style = MaterialTheme.typography.bodySmall, color = skin.muted)
                }
            }
            RetainIconButton(RetainIcons.Trash, "删除对话", onClick = onDelete, tone = RetainTone.DANGER)
        }
    }
}

@Composable
private fun ChatHeader(
    conversation: ConversationRow, bookTitle: String?, onBack: () -> Unit,
    onAskPages: (() -> Unit)?, onAskFullText: (() -> Unit)?,
) {
    val skin = LocalRetainColors.current
    Surface(
        Modifier.fillMaxWidth(),
        color = skin.paper,
        shadowElevation = 1.dp,
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 18.dp, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            RetainIconButton(RetainIcons.Back, "返回", onClick = onBack)
            Surface(Modifier.size(38.dp), shape = RoundedCornerShape(13.dp), color = skin.accentWeak) {
                Box(contentAlignment = Alignment.Center) { Icon(RetainIcons.Sparkles, null, Modifier.size(19.dp), tint = skin.accent) }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(conversation.title.ifBlank { "对话" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, color = skin.ink)
                Text(
                    if (conversation.documentId != null) bookTitle?.ifBlank { "按书对话" } ?: "按书对话" else "全局阅读助手",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = skin.muted,
                )
            }
            if (onAskFullText != null) RetainIconButton(RetainIcons.Search, "全文提问", onAskFullText)
            if (onAskPages != null) RetainChip("指定页提问", selected = false, onClick = onAskPages)
        }
    }
}

@Composable
private fun ChatComposer(
    input: String,
    onInput: (String) -> Unit,
    ready: Boolean,
    busy: Boolean,
    paperHint: String?,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val skin = LocalRetainColors.current
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = skin.paper,
        shadowElevation = 3.dp,
        tonalElevation = 2.dp,
    ) {
        Column(Modifier.padding(start = 10.dp, top = 8.dp, end = 8.dp, bottom = 6.dp)) {
            RetainField(
                value = input,
                onValueChange = onInput,
                modifier = Modifier.fillMaxWidth(),
                placeholder = if (ready) "问点什么…" else "先在设置 → AI 接口完成配置",
                enabled = ready && !busy,
                minLines = 1,
                maxLines = 4,
                imeAction = ImeAction.Send,
                onImeAction = onSend,
            )
            Row(Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (busy) "AI 正在生成回答" else if (ready) paperHint ?: "Enter 发送" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (busy) skin.accent else skin.muted,
                    modifier = Modifier.weight(1f),
                )
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = skin.accent)
                    Spacer(Modifier.width(6.dp))
                    RetainChip("停止", selected = false, onClick = onStop)
                } else {
                    RetainIconButton(
                        RetainIcons.Send,
                        "发送",
                        onClick = onSend,
                        size = 44.dp,
                        tone = RetainTone.SOLID,
                        enabled = ready && input.isNotBlank(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatWelcome(onPrompt: (String) -> Unit) {
    val skin = LocalRetainColors.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(RetainIcons.Sparkles, null, Modifier.size(34.dp), tint = skin.accent)
        Spacer(Modifier.height(10.dp))
        Text("开始一轮有上下文的讨论", style = MaterialTheme.typography.titleMedium, color = skin.ink)
        Spacer(Modifier.height(6.dp))
        Text("可以直接提问，也可以先从下面的方向开始。", style = MaterialTheme.typography.bodySmall, color = skin.muted)
        Spacer(Modifier.height(16.dp))
        listOf("总结这篇论文的核心贡献", "解释一个关键概念", "帮我列出下一步阅读提纲").forEach { prompt ->
            Card(
                onClick = { onPrompt(prompt) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = skin.selection),
            ) {
                Text(prompt, Modifier.padding(horizontal = 14.dp, vertical = 11.dp), color = skin.ink)
            }
        }
    }
}

@Composable
private fun ChatBubble(message: MessageRow, onCopy: (() -> Unit)? = null, onRetry: (() -> Unit)? = null) {
    val skin = LocalRetainColors.current
    val isUser = message.role == "user"
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        if (!isUser) {
            Surface(Modifier.size(28.dp).padding(top = 2.dp), shape = CircleShape, color = skin.accentWeak) {
                Box(contentAlignment = Alignment.Center) { Icon(RetainIcons.Sparkles, null, Modifier.size(15.dp), tint = skin.accent) }
            }
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.widthIn(max = 680.dp), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
            Text(if (isUser) "我" else "阅读助手", style = MaterialTheme.typography.labelSmall, color = skin.muted, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
            Surface(
                shape = if (isUser) RoundedCornerShape(19.dp, 19.dp, 5.dp, 19.dp) else RoundedCornerShape(5.dp, 19.dp, 19.dp, 19.dp),
                color = if (isUser) skin.accentWeak else skin.paper,
                border = if (isUser) null else androidx.compose.foundation.BorderStroke(1.dp, skin.line),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    when {
                        message.status == "failed" -> Text("回答失败：${message.error ?: "未知原因"}", style = MaterialTheme.typography.bodyMedium, color = skin.danger)
                        message.status == "streaming" && message.content.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = skin.accent)
                            Spacer(Modifier.width(8.dp))
                            Text("思考中…", style = MaterialTheme.typography.bodyMedium, color = skin.muted)
                        }
                        else -> if (message.role == "assistant") {
                            MarkdownText(message.content, skin.ink)
                        } else {
                            Text(message.content, style = MaterialTheme.typography.bodyMedium, color = skin.ink)
                        }
                    }
                    if (message.status == "failed" && onRetry != null) {
                        RetainChip("重试", selected = false, icon = RetainIcons.Sync, onClick = onRetry)
                    } else if (message.role == "assistant" && message.content.isNotBlank() && onCopy != null) {
                        RetainChip("复制", selected = false, icon = RetainIcons.Copy, onClick = onCopy)
                    }
                }
            }
        }
    }
}
