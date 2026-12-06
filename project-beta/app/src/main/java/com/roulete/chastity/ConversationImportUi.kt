package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ConversationImportDialog(
    repository: ConversationRepository,
    sourceName: String,
    source: DialogueV2History,
    onDismiss: () -> Unit,
) {
    var name by remember(source) { mutableStateOf(sourceName) }
    var busy by remember(source) { mutableStateOf(false) }
    var result by remember(source) { mutableStateOf<ArchiveImportResult?>(null) }
    var failed by remember(source) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val done = result == ArchiveImportResult.Imported || result == ArchiveImportResult.AlreadyImported
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("导入为独立本地历史？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("先保存所选档案的密文备份，再建立独立的只读副本。副本用原口令解锁。源档案、备份和副本各自保留。")
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(32); failed = false; result = null },
                    label = { Text("导入会话名称") },
                    singleLine = true,
                    enabled = !done && !busy,
                )
                when {
                    result == ArchiveImportResult.Imported -> Text("导入完成。可在「本地档案 → 已导入」查看。")
                    result == ArchiveImportResult.AlreadyImported -> Text("该快照已导入。")
                    result == ArchiveImportResult.NameTaken -> Text("名称已用于其他快照，请另选名称。", color = MaterialTheme.colorScheme.error)
                    failed -> Text("本次未能导入。请重试。", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (done || DialogueV2History.validName(name)), onClick = {
                if (done) {
                    onDismiss()
                } else {
                    val destination = name.trim()
                    failed = false
                    busy = true
                    scope.launch {
                        try {
                            result = withContext(Dispatchers.IO) { repository.importArchive(source, destination) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                }
            }) { Text(if (done) "完成" else if (busy) "正在导入…" else "确认导入") }
        },
        dismissButton = {
            if (!done) TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
internal fun ImportedConversationDialog(
    snapshot: ConversationSnapshot,
    onDismiss: () -> Unit,
    title: String = "已导入的对话",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (snapshot.messages.isEmpty()) {
                Text("这个档案没有对话。")
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(snapshot.messages, key = ConversationMessage::id) { message ->
                        Column {
                            val title = when {
                                message.role == ConversationRole.User -> "我"
                                message.kind == ConversationMessageKind.Revision -> "候选回复"
                                else -> "琉璃子"
                            }
                            Text(if (message.selected) "$title · 已选" else title, style = MaterialTheme.typography.labelMedium)
                            Text(message.text.orEmpty())
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
