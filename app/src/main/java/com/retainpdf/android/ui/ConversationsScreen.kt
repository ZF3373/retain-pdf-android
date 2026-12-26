package com.retainpdf.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.ConversationRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationsScreen(vm: AppViewModel) {
    val conversations by vm.conversations.collectAsState()
    var open by remember { mutableStateOf<ConversationRow?>(null) }
    val skin = LocalRetainColors.current
    val current = open
    if (current == null) {
        if (conversations.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(RetainIcons.Sparkles, "还没有 AI 对话", "电脑版的文档问答记录会同步到这里(只读)")
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)) {
                items(conversations, key = { it.conversationId }) { conversation ->
                    Card(onClick = { open = conversation }, modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp), colors = CardDefaults.cardColors(containerColor = skin.paper)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(conversation.title.ifBlank { "未命名对话" }, style = MaterialTheme.typography.titleMedium)
                            Text(formatCardDate(conversation.updatedAt), style = MaterialTheme.typography.bodySmall, color = skin.muted)
                        }
                    }
                }
            }
        }
    } else {
        val messages = remember(current.conversationId) { vm.messages(current.conversationId) }
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(current.title.ifBlank { "对话" }, maxLines = 1) },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = skin.paper, titleContentColor = skin.ink),
                navigationIcon = {
                    IconButton(onClick = { open = null }) { Icon(RetainIcons.Back, "返回", tint = skin.ink) }
                },
            )
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                items(messages, key = { it.messageId }) { message ->
                    val isUser = message.role == "user"
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
                    ) {
                        Card(
                            Modifier.widthIn(max = 640.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isUser) skin.accentWeak else skin.selection,
                                contentColor = skin.ink,
                            ),
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(
                                    if (isUser) "我" else "AI",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = skin.muted,
                                )
                                Text(message.content, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
