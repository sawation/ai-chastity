package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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

internal data class OpenOwnedConversation(val info: OwnedConversationInfo, val history: EncryptedChatHistory)

@Composable
internal fun OwnedConversationsDialog(
    repository: OwnedConversations,
    onOpen: (OpenOwnedConversation) -> Unit,
    onDelete: (OwnedConversationInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var rows by remember(repository) { mutableStateOf(emptyList<OwnedConversationInfo>()) }
    var title by remember(repository) { mutableStateOf("") }
    var pendingDelete by remember(repository) { mutableStateOf<OwnedConversationInfo?>(null) }
    var busy by remember(repository) { mutableStateOf(true) }
    var error by remember(repository) { mutableStateOf<String?>(null) }

    LaunchedEffect(repository) {
        try {
            rows = withContext(Dispatchers.IO) { repository.list() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "无法读取普通会话。"
        } finally {
            busy = false
        }
    }

    fun open(info: OwnedConversationInfo?) {
        if (busy) return
        busy = true
        error = null
        val draft = title
        scope.launch {
            try {
                val selected = withContext(Dispatchers.IO) {
                    val target = info ?: repository.create(draft)
                    OpenOwnedConversation(target, repository.open(target.id))
                }
                onOpen(selected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "未能打开或新建会话。请检查名称是否重复、会话数或档案状态。"
            } finally {
                busy = false
            }
        }
    }

    val deleting = pendingDelete
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) pendingDelete = null },
            title = { Text("删除「${deleting.title}」？") },
            text = { Text("只删除该会话及其评价。角色记忆和其他会话会保留。") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            rows = withContext(Dispatchers.IO) {
                                repository.delete(deleting.id)
                                repository.list()
                            }
                            onDelete(deleting)
                            pendingDelete = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "未能删除所选会话。"
                            pendingDelete = null
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("确认删除") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { pendingDelete = null }) { Text("取消") } },
        )
        return
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("普通会话") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("以下会话属于当前解锁的角色档案。会话分开保存，可共用已授权的角色记忆。")
                LazyColumn(Modifier.heightIn(max = 240.dp)) {
                    items(rows, key = OwnedConversationInfo::id) { item ->
                        Row {
                            TextButton(modifier = Modifier.weight(1f), enabled = !busy, onClick = { open(item) }) {
                                Text(item.title)
                            }
                            TextButton(enabled = !busy, onClick = { pendingDelete = item }) { Text("删除") }
                        }
                    }
                }
                OutlinedTextField(
                    value = title, onValueChange = { title = it.take(32) }, enabled = !busy,
                    singleLine = true, label = { Text("新会话名称") },
                )
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && DialogueV2History.validName(title), onClick = { open(null) }) { Text("新建并打开") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") } },
    )
}
