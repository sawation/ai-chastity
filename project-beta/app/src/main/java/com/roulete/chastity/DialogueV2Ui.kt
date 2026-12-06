package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class OpenDialogueArchive(val name: String, val history: DialogueV2History)

private enum class DialogueArchiveAction { Open, Create, Imported }

@Composable
internal fun DialogueArchiveDialog(
    conversations: ConversationRepository,
    onDismiss: () -> Unit,
    onOpened: (OpenDialogueArchive) -> Unit,
) {
    var action by remember { mutableStateOf(DialogueArchiveAction.Open) }
    var imported by remember { mutableStateOf<ConversationSnapshot?>(null) }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val passwordEntry = KeyboardOptions(keyboardType = KeyboardType.Password)
    val validPassword = password.length in 12..128 && password.all { it in ' '..'~' }
    val creating = action == DialogueArchiveAction.Create
    imported?.let { snapshot ->
        ImportedConversationDialog(snapshot, onDismiss)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(when (action) {
                DialogueArchiveAction.Open -> "选择并解锁本地档案"
                DialogueArchiveAction.Create -> "新建本地档案"
                DialogueArchiveAction.Imported -> "查看已导入的本地历史"
            })
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (action == DialogueArchiveAction.Imported) "输入导入时填写的名称与原档案口令。"
                    else "使用自选名称和独立口令。进入档案会结束当前临时对话。",
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(32) },
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("本地档案名称") },
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it.take(128) },
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("档案口令") },
                    keyboardOptions = passwordEntry,
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = { Text("12–128 个英文字母、数字、空格或半角符号。") },
                )
                if (creating) {
                    OutlinedTextField(
                        value = confirmation,
                        onValueChange = { confirmation = it.take(128) },
                        enabled = !busy,
                        singleLine = true,
                        label = { Text("再次输入口令") },
                        keyboardOptions = passwordEntry,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    Text("请记住名称和口令，以便下次解锁。")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && DialogueV2History.validName(name) && validPassword && (!creating || password == confirmation),
                onClick = {
                    val processName = name.trim()
                    val processPassword = password.toCharArray()
                    val operation = action
                    password = ""
                    confirmation = ""
                    error = null
                    busy = true
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        var handle: DialogueV2History? = null
                        try {
                            if (operation == DialogueArchiveAction.Imported) {
                                imported = withContext(Dispatchers.IO) {
                                    conversations.openImportedArchive(processName, processPassword)
                                }
                            } else {
                                val directory = conversations.legacyArchives
                                withContext(Dispatchers.IO) {
                                    handle = if (operation == DialogueArchiveAction.Create) {
                                        DialogueV2History.create(directory, processName, processPassword)
                                    } else DialogueV2History.unlock(directory, processName, processPassword)
                                }
                                onOpened(OpenDialogueArchive(processName, checkNotNull(handle)))
                                handle = null
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = if (operation == DialogueArchiveAction.Create) "档案未创建。请检查名称是否已被使用。"
                            else "档案未打开。请核对名称和口令。"
                        } finally {
                            processPassword.fill('\u0000')
                            handle?.close()
                            busy = false
                        }
                    }
                },
            ) { Text(if (busy) "处理中…" else if (creating) "建立并打开" else "解锁档案") }
        },
        dismissButton = {
            Column {
                Row {
                    val options = listOf(
                        DialogueArchiveAction.Open to "打开已有",
                        DialogueArchiveAction.Create to "新建档案",
                        DialogueArchiveAction.Imported to "已导入",
                    )
                    for ((choice, label) in options) {
                        if (choice == action) continue
                        TextButton(enabled = !busy, onClick = {
                            action = choice
                            password = ""
                            confirmation = ""
                            error = null
                        }) { Text(label) }
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}
