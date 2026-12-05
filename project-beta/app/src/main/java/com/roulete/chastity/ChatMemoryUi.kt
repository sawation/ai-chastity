package com.roulete.chastity

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ChatMemoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes = remember(context) { BetalockerDatabase.get(context).dao().observeChatMemory() }
    val suggestionChanges = remember(context) { BetalockerDatabase.get(context).dao().observeMemorySuggestions() }
    val saved by changes.collectAsState(initial = null)
    val suggestions by suggestionChanges.collectAsState(initial = emptyList())
    var editor by remember { mutableStateOf<ChatMemorySection?>(null) }
    var reviewing by remember { mutableStateOf<ChatMemorySuggestionEntity?>(null) }
    var draft by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onBack)

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            TextButton(onClick = onBack) { Text("返回设置") }
            Text("聊天记忆", style = MaterialTheme.typography.headlineMedium)
            Text("保存的记忆会作为对话背景发给当前 AI。")
            feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        }
        item {
            val title = if (suggestions.isEmpty()) "待核对的记忆" else "待核对的记忆（${suggestions.size}）"
            Text(title, style = MaterialTheme.typography.titleLarge)
            if (suggestions.isEmpty()) {
                Text("有新的长期目标、偏好或约定时，AI 会从聊天里整理成建议。")
            }
        }
        items(suggestions, key = { it.key }) { suggestion ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(suggestion.text)
                    Text(todayLabel(suggestion.sourceAt), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        reviewing = suggestion
                        feedback = null
                    }) { Text("核对") }
                }
            }
        }
        val memory = saved
        if (memory == null) {
            item { Text("正在读取记忆…") }
        } else {
            item {
                MemoryCard(ChatMemorySection.Important, memory.important, "由你确认和维护的长期目标、偏好和约定。") {
                    editor = ChatMemorySection.Important
                    draft = memory.important
                    feedback = null
                }
            }
            item {
                MemoryCard(ChatMemorySection.Summary, memory.summary, "除最近 $RecentChatContext 条外，旧记录每满 $ChatSummaryBatchSize 条，会在下一次聊天时整理。") {
                    editor = ChatMemorySection.Summary
                    draft = memory.summary
                    feedback = null
                }
            }
        }
    }

    reviewing?.let { suggestion ->
        MemorySuggestionReview(
            suggestion = suggestion,
            onDismiss = { reviewing = null },
            onFinish = { accepted ->
                reviewing = null
                feedback = if (accepted) "已收录到重要记忆。" else "已忽略这条建议。"
            },
        )
    }

    editor?.let { field ->
        AlertDialog(
            onDismissRequest = { if (!saving) editor = null },
            title = { Text("编辑${field.title}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(field.limit) },
                        label = { Text(field.title) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !saving,
                        minLines = 4,
                        maxLines = 8,
                        supportingText = { Text("${draft.length} / ${field.limit}") },
                    )
                    if (field == ChatMemorySection.Summary) {
                        Text("保存修改后，自动摘要会从之后的对话继续整理。已有聊天记录会留在本机。")
                    }
                    TextButton(onClick = { draft = "" }, enabled = !saving && draft.isNotEmpty()) { Text("清空文字") }
                    feedback?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        val value = draft
                        saving = true
                        scope.launch {
                            val result = runCatching {
                                withContext(Dispatchers.IO) { ChatMemoryStore.save(context, field, value) }
                            }
                            saving = false
                            result.onSuccess {
                                editor = null
                                feedback = "已保存${field.title}。"
                            }.onFailure {
                                feedback = "这次没有保存成功，请重试。"
                            }
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editor = null }, enabled = !saving) { Text("取消") } },
        )
    }
}

@Composable
private fun MemorySuggestionReview(
    suggestion: ChatMemorySuggestionEntity,
    onDismiss: () -> Unit,
    onFinish: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember(suggestion.key) { mutableStateOf(suggestion.text) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun finish(accept: Boolean) {
        val reviewed = draft
        saving = true
        error = null
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    if (accept) ChatMemoryStore.approveSuggestion(context, suggestion.key, reviewed)
                    else ChatMemoryStore.ignoreSuggestion(context, suggestion.key)
                }
            }
            saving = false
            result.onSuccess { onFinish(accept) }.onFailure {
                error = if (it is IllegalArgumentException || it is IllegalStateException) {
                    it.message ?: "这次没有保存成功，请重试。"
                } else {
                    "这次没有保存成功，请重试。"
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("核对记忆建议") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${todayLabel(suggestion.sourceAt)}的原话", style = MaterialTheme.typography.labelMedium)
                Text("「${suggestion.quote}」")
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(MemorySuggestionLimit) },
                    label = { Text("收录内容") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    minLines = 2,
                    maxLines = 5,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { finish(true) }, enabled = !saving && draft.isNotBlank()) { Text("收录") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") }
                TextButton(onClick = { finish(false) }, enabled = !saving) { Text("忽略") }
            }
        },
    )
}

@Composable
private fun MemoryCard(field: ChatMemorySection, value: String, hint: String, onEdit: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(field.title, style = MaterialTheme.typography.titleMedium)
            Text(hint, style = MaterialTheme.typography.bodySmall)
            Text(value.ifBlank { "暂无${field.title}。" })
            TextButton(onClick = onEdit) { Text("编辑${field.title}") }
        }
    }
}
