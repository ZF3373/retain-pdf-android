package com.retainpdf.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.ConversationRow
import com.retainpdf.android.data.MessageRow

/**
 * AI 问答:与电脑版同一套对话表(ask_conversations / ask_conversation_messages),
 * 电脑上聊的同步过来接着聊;平板上用设置里填的 API Key 直连模型接口。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationsScreen(vm: AppViewModel) {
    val conversations by vm.conversations.collectAsState()
    val settings by vm.aiSettings.collectAsState()
    var openId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<ConversationRow?>(null) }
    var showNewDialog by remember { mutableStateOf(false) }
    val current = conversations.firstOrNull { it.conversationId == openId }

    if (current == null) {
        Box(Modifier.fillMaxSize()) {
            if (conversations.isEmpty()) {
                EmptyState(
                    RetainIcons.Sparkles, "还没有 AI 对话",
                    if (settings.ready) "点右下角「新对话」开始提问;电脑版的对话也会同步到这里"
                    else "先在设置 → AI 接口里填好 API Key 与模型;电脑版的对话记录会同步到这里",
                )
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)) {
                    items(conversations, key = { it.conversationId }) { conversation ->
                        Card(
                            onClick = { openId = conversation.conversationId },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            colors = CardDefaults.cardColors(containerColor = LocalRetainColors.current.paper),
                        ) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(conversation.title.ifBlank { "未命名对话" }, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        (if (conversation.documentId != null) "按书 · " else "全局 · ") + formatCardDate(conversation.updatedAt),
                                        style = MaterialTheme.typography.bodySmall, color = LocalRetainColors.current.muted,
                                    )
                                }
                                IconButton(onClick = { deleteTarget = conversation }) {
                                    Icon(RetainIcons.Trash, "删除对话", tint = LocalRetainColors.current.muted)
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(88.dp)) }
                }
            }
            Button(
                onClick = {
                    if (settings.ready) showNewDialog = true else vm.toast("先到设置 → AI 接口填好 API Key 与模型")
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp),
            ) {
                Icon(RetainIcons.Plus, null)
                Spacer(Modifier.width(6.dp))
                Text("新对话")
            }
        }
    } else {
        ChatPane(vm, current, settings.ready, onBack = { openId = null })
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
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("搜索书名") },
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
internal fun ChatPane(vm: AppViewModel, conversation: ConversationRow, ready: Boolean, onBack: () -> Unit) {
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
        if (vm.askAi(id, bookTitle, value)) {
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

    Column(Modifier.fillMaxSize().imePadding()) {
        TopAppBar(
            title = { Text(conversation.title.ifBlank { "对话" }, maxLines = 1) },
            colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = skin.paper, titleContentColor = skin.ink),
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(RetainIcons.Back, "返回", tint = skin.ink) }
            },
        )
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(16.dp),
        ) {
            if (messages.isEmpty() && streaming == null) {
                item(key = "welcome") {
                    ChatWelcome(onPrompt = { input = it })
                }
            }
            itemsIndexed(messages, key = { _, message -> message.messageId }) { index, message ->
                val retryQuestion = if (message.status == "failed") {
                    messages.take(index).lastOrNull { it.role == "user" }?.content
                } else null
                ChatBubble(
                    message,
                    onCopy = if (message.role == "assistant" && message.content.isNotBlank()) {
                        {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("AI 回答", message.content))
                            vm.toast("已复制回答")
                        }
                    } else null,
                    onRetry = if (retryQuestion != null && ready && !busy) { { send(retryQuestion) } } else null,
                )
            }
            streaming?.let { partial ->
                item(key = "streaming") {
                    ChatBubble(MessageRow("streaming", Int.MAX_VALUE, "assistant", partial, "", "streaming"))
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (ready) "问点什么…" else "先到设置 → AI 接口填好 API Key 与模型") },
                enabled = ready && !busy,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(input) }),
            )
            Spacer(Modifier.width(8.dp))
            if (busy) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    TextButton(onClick = { vm.stopAi() }) { Text("停止") }
                }
            } else {
                Button(
                    onClick = { send(input) },
                    enabled = ready && input.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    Icon(RetainIcons.Send, "发送", Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("发送")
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
        Card(
            Modifier.widthIn(max = 640.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (isUser) skin.accentWeak else skin.paper,
                contentColor = skin.ink,
            ),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    if (isUser) "我" else "AI",
                    style = MaterialTheme.typography.labelSmall,
                    color = skin.muted,
                )
                when {
                    message.status == "failed" -> Text(
                        "回答失败：${message.error ?: "未知原因"}",
                        style = MaterialTheme.typography.bodyMedium, color = skin.danger,
                    )
                    message.status == "streaming" && message.content.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("思考中…", style = MaterialTheme.typography.bodyMedium, color = skin.muted)
                    }
                    else -> Text(message.content, style = MaterialTheme.typography.bodyMedium)
                }
                if (message.status == "failed" && onRetry != null) {
                    TextButton(onClick = onRetry) { Text("重试") }
                } else if (message.role == "assistant" && message.content.isNotBlank() && onCopy != null) {
                    TextButton(onClick = onCopy) {
                        Icon(RetainIcons.Copy, "复制", Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("复制")
                    }
                }
            }
        }
    }
}
