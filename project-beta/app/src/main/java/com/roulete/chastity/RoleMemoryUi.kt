package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RoleMemoryDialog(
    repository: MemoryRepository?,
    onOpen: (MemoryRepository) -> Unit,
    onLock: () -> Unit,
    onDismiss: () -> Unit,
    unlockForConversations: Boolean = false,
) {
    if (repository == null) RoleMemoryUnlock(onOpen, onDismiss, unlockForConversations)
    else RoleMemoryReview(repository, onLock, onDismiss)
}

@Composable
private fun RoleMemoryUnlock(
    onOpen: (MemoryRepository) -> Unit,
    onDismiss: () -> Unit,
    unlockForConversations: Boolean,
) {
    val root = LocalContext.current.noBackupFilesDir
    val scope = rememberCoroutineScope()
    var create by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var repeatPassword by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val passwordOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (create) "建立角色记忆档案" else "解锁角色记忆") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (unlockForConversations) "先解锁本机角色档案，再新建或查看属于该档案的普通会话。"
                    else "角色记忆在本机独立保存。更换模型后，仍可用同一名称和口令重新解锁。",
                )
                OutlinedTextField(profile, { profile = it.take(32) }, enabled = !busy, singleLine = true, label = { Text("记忆档案名称") })
                OutlinedTextField(
                    password, { password = it.take(128) }, enabled = !busy, singleLine = true,
                    label = { Text("独立口令") }, keyboardOptions = passwordOptions,
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = { Text("12–128 个英文字母、数字、空格或半角符号。") },
                )
                if (create) OutlinedTextField(
                    repeatPassword, { repeatPassword = it.take(128) }, enabled = !busy, singleLine = true,
                    label = { Text("重复口令") }, keyboardOptions = passwordOptions,
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (error) Text("未能打开档案。请核对名称、口令或名称是否已被使用。", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && DialogueV2History.validName(profile) &&
                password.length in 12..128 && password.all { it in ' '..'~' } && (!create || password == repeatPassword),
                onClick = {
                    val secret = password.toCharArray()
                    val name = profile
                    val initializing = create
                    password = ""
                    repeatPassword = ""
                    busy = true
                    error = false
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        var opened: MemoryRepository? = null
                        try {
                            withContext(Dispatchers.IO) {
                                opened = MemoryRepository.open(root, RurikoMemoryRole, name, secret, initializing)
                            }
                            onOpen(checkNotNull(opened))
                            opened = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = true
                        } finally {
                            secret.fill('\u0000')
                            opened?.close()
                            busy = false
                        }
                    }
                },
            ) { Text(if (busy) "处理中…" else if (create) "建立档案" else "解锁") }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = {
                    create = !create
                    error = false
                    password = ""
                    repeatPassword = ""
                }) { Text(if (create) "打开已有" else "建立新档案") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

@Composable
private fun RoleMemoryReview(repository: MemoryRepository, onLock: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember(repository) { mutableStateOf(emptyList<RoleMemoryEntry>()) }
    var selected by remember(repository) { mutableStateOf<RoleMemoryFact?>(null) }
    var note by remember(repository) { mutableStateOf("") }
    var linkLegacy by remember(repository) { mutableStateOf(false) }
    var status by remember(repository) { mutableStateOf<String?>(null) }
    var busy by remember(repository) { mutableStateOf(false) }
    LaunchedEffect(repository) {
        try {
            entries = withContext(Dispatchers.IO) { repository.entries() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = "无法读取本机记忆。"
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("确认或撤销角色记忆") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("可供模型参考的只有你选定的固定资料。备注和旧审核来源留在本机。")
                    status?.let { Text(it) }
                }
                items(entries, key = RoleMemoryEntry::id) { entry ->
                    Text(entry.fact.wording, style = MaterialTheme.typography.labelMedium)
                    if (entry.note.isNotEmpty()) Text(entry.note)
                    if (entry.revokedAt != null) Text("已撤销")
                    else TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                entries = withContext(Dispatchers.IO) {
                                    repository.revoke(entry.id)
                                    repository.entries()
                                }
                                status = "已撤销，后续请求不会使用这条记忆。"
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                status = "未能撤销，请重试。"
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text("撤销") }
                }
                item { Text("可确认的固定资料", style = MaterialTheme.typography.titleSmall) }
                items(RoleMemoryFact.entries, key = RoleMemoryFact::name) { fact ->
                    FilterChip(selected = selected == fact, enabled = !busy, onClick = { selected = fact }, label = { Text(fact.label) })
                }
                item {
                    selected?.let { Text(it.wording) }
                    OutlinedTextField(note, { note = it.take(MemorySuggestionLimit) }, enabled = !busy, label = { Text("本机备注（可选）") }, maxLines = 3)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = linkLegacy, enabled = !busy, onCheckedChange = { linkLegacy = it })
                        Text("核对与备注完全一致的旧版收录条目")
                    }
                }
            }
        },
        confirmButton = {
            val fact = selected
            TextButton(enabled = fact != null && !busy && (!linkLegacy || note.isNotBlank()), onClick = {
                if (fact != null) {
                    busy = true
                    val wording = note.trim()
                    val shouldLink = linkLegacy
                    scope.launch {
                        try {
                            val updated = withContext(Dispatchers.IO) {
                                val origin = if (shouldLink) ChatMemoryStore.findReviewedOrigin(context, wording) else null
                                if (shouldLink && origin == null) null else {
                                    repository.approve(wording, fact, origin)
                                    repository.entries()
                                }
                            }
                            if (updated == null) status = "没有找到字面一致且仍收录的旧条目。"
                            else {
                                entries = updated
                                note = ""
                                selected = null
                                linkLegacy = false
                                status = "已确认。是否用于当前对话可在上下文选项中开启。"
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = "未能保存，请检查备注或档案容量。"
                        } finally {
                            busy = false
                        }
                    }
                }
            }) { Text("确认这条资料") }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = onLock) { Text("锁定档案") }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("完成") }
            }
        },
    )
}
