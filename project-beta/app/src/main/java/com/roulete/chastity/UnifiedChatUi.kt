package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ArchiveMaintenance { ClearTurns, DeleteArchive }

@Composable
internal fun UnifiedChatScreen(
    provider: String,
    linked: Boolean,
    model: String,
    effort: String,
    confirmed: Boolean,
    onSaveOrdinary: (List<ChatLine>) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val conversations = remember(context) { ConversationRepository(context.noBackupFilesDir) }
    val send = remember(context) { UnifiedChat { text -> ExpressionFeedbackStore(context).dialogueReference(text) } }
    val saveOrdinary by rememberUpdatedState(onSaveOrdinary)
    val availability = dialogueV2Unavailable(provider, linked, model, confirmed)
    var mode by remember { mutableStateOf(UnifiedConversationMode.Ordinary) }
    var archive by remember { mutableStateOf<OpenDialogueArchive?>(null) }
    var memory by remember { mutableStateOf<MemoryRepository?>(null) }
    val openedMemory = memory
    val openedArchive = archive
    DisposableEffect(openedMemory) { onDispose { openedMemory?.close() } }
    DisposableEffect(openedArchive) { onDispose { openedArchive?.history?.close() } }

    var roomHistory by remember { mutableStateOf<ConversationSnapshot?>(null) }
    var archiveView by remember(openedArchive) { mutableStateOf<ConversationSnapshot?>(null) }
    var pageRows by remember(mode) { mutableStateOf(emptyList<ChatLine>()) }
    var useMemory by remember(mode, openedMemory) { mutableStateOf(false) }
    var useExpressions by remember(mode) { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var showArchives by remember { mutableStateOf(false) }
    var importArchive by remember { mutableStateOf(false) }
    var viewVersions by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var showInspector by remember { mutableStateOf(false) }
    var confirmRoomHistory by remember { mutableStateOf(false) }
    var archiveMaintenance by remember(mode) { mutableStateOf<ArchiveMaintenance?>(null) }
    var diagnostics by remember(mode) { mutableStateOf<DialoguePromptDiagnostics?>(null) }
    var latestSpokenReplyId by remember(mode) { mutableStateOf<String?>(null) }
    var status by remember(mode) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var visibilityVersion by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    fun switchMode(next: UnifiedConversationMode) {
        memory?.close()
        memory = null
        archive?.history?.close()
        archive = null
        roomHistory = null
        showOptions = false
        mode = next
    }
    val onStop by rememberUpdatedState {
        visibilityVersion++
        showArchives = false
        showMemory = false
        showInspector = false
        confirmRoomHistory = false
        importArchive = false
        viewVersions = false
        archiveMaintenance = null
        when (mode) {
            UnifiedConversationMode.Archive -> switchMode(UnifiedConversationMode.Ordinary)
            UnifiedConversationMode.Temporary -> pageRows = emptyList()
            UnifiedConversationMode.Ordinary -> {
                memory?.close()
                memory = null
                roomHistory = null
                useExpressions = false
            }
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) onStop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(openedArchive) {
        val selected = openedArchive ?: return@LaunchedEffect
        try {
            archiveView = withContext(Dispatchers.IO) {
                conversations.loadHistory(ConversationHistorySource.UnlockedArchive(selected.history))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = "无法读取这个档案。请关闭后重新解锁。"
        }
    }

    if (showArchives) {
        DialogueArchiveDialog(conversations, onDismiss = { showArchives = false }) { opened ->
            showArchives = false
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                switchMode(UnifiedConversationMode.Archive)
                archive = opened
            } else opened.history.close()
        }
    }
    if (showMemory && mode != UnifiedConversationMode.Temporary) {
        RoleMemoryDialog(
            openedMemory,
            onOpen = { opened ->
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) memory = opened
                else opened.close()
            },
            onLock = { memory?.close(); memory = null },
            onDismiss = { showMemory = false },
        )
    }
    if (importArchive && openedArchive != null) {
        ConversationImportDialog(conversations, openedArchive.name, openedArchive.history) { importArchive = false }
    }
    if (viewVersions) archiveView?.let { ImportedConversationDialog(it, { viewVersions = false }, "档案中的回复版本") }
    if (showInspector) diagnostics?.let { UnifiedPromptInspector(it) { showInspector = false } }
    if (confirmRoomHistory && mode == UnifiedConversationMode.Ordinary) {
        AlertDialog(
            onDismissRequest = { confirmRoomHistory = false },
            title = { Text("显示这台设备的旧聊天？") },
            text = { Text("旧记录无法按模型账号区分。请只在你有权查看时打开。记录仅在本机显示。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRoomHistory = false
                    val requestedVersion = visibilityVersion
                    busy = true
                    scope.launch {
                        try {
                            val loaded = withContext(Dispatchers.IO) {
                                val source = MessageRepository(BetalockerDatabase.get(context).dao())
                                conversations.loadHistory(ConversationHistorySource.Ordinary(source, ChatHistoryWindow))
                            }
                            if (visibilityVersion == requestedVersion) roomHistory = loaded
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = "无法读取本机历史。"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("确认显示") }
            },
            dismissButton = { TextButton(onClick = { confirmRoomHistory = false }) { Text("取消") } },
        )
    }
    val maintenance = archiveMaintenance
    if (maintenance != null && openedArchive != null) {
        val deleting = maintenance == ArchiveMaintenance.DeleteArchive
        AlertDialog(
            onDismissRequest = { archiveMaintenance = null },
            title = { Text(if (deleting) "删除当前档案？" else "清空当前档案？") },
            text = { Text("此操作只处理当前打开的档案。已导入的副本和备份会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    archiveMaintenance = null
                    busy = true
                    scope.launch {
                        try {
                            val updated = withContext(Dispatchers.IO) {
                                if (deleting) {
                                    openedArchive.history.delete()
                                    null
                                } else {
                                    openedArchive.history.clear()
                                    conversations.loadHistory(ConversationHistorySource.UnlockedArchive(openedArchive.history))
                                }
                            }
                            if (archive == openedArchive) {
                                if (deleting) switchMode(UnifiedConversationMode.Ordinary)
                                else archiveView = updated
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = "未能完成档案操作。"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(if (deleting) "删除" else "清空") }
            },
            dismissButton = { TextButton(onClick = { archiveMaintenance = null }) { Text("取消") } },
        )
    }

    val lines = visibleUnifiedChatLines(mode, pageRows, roomHistory, archiveView)
    key(mode) {
        CompanionChatScreen(
            messages = lines,
            busy = busy,
            status = status ?: availability,
            sendAvailable = availability == null && (mode != UnifiedConversationMode.Archive || archiveView != null),
            attachmentsAllowed = availability == null && mode != UnifiedConversationMode.Archive,
            feedbackEnabled = mode == UnifiedConversationMode.Ordinary,
            latestSpokenReplyId = latestSpokenReplyId,
            toolbar = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        when (mode) {
                            UnifiedConversationMode.Ordinary -> "普通聊天"
                            UnifiedConversationMode.Temporary -> "临时聊天"
                            UnifiedConversationMode.Archive -> "档案 · ${openedArchive?.name.orEmpty()}"
                        },
                        Modifier.weight(1f),
                    )
                    TextButton(enabled = !busy, onClick = { showOptions = !showOptions }) { Text("对话选项") }
                }
                if (showOptions) Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        TextButton(enabled = !busy, onClick = {
                            if (mode == UnifiedConversationMode.Ordinary) switchMode(UnifiedConversationMode.Temporary)
                            else switchMode(UnifiedConversationMode.Ordinary)
                        }) { Text(if (mode == UnifiedConversationMode.Ordinary) "临时聊天" else "返回普通聊天") }
                        if (mode != UnifiedConversationMode.Archive) {
                            TextButton(enabled = !busy, onClick = { showArchives = true }) { Text("本地档案") }
                        }
                        if (mode != UnifiedConversationMode.Temporary) {
                            TextButton(enabled = !busy, onClick = { showMemory = true }) { Text("角色记忆") }
                        }
                    }
                    if (mode == UnifiedConversationMode.Ordinary) {
                        TextButton(enabled = !busy && roomHistory == null, onClick = { confirmRoomHistory = true }) {
                            Text("显示设备上的普通聊天记录")
                        }
                    }
                    if (mode == UnifiedConversationMode.Archive) {
                        Row {
                            TextButton(enabled = !busy && archiveView != null, onClick = { viewVersions = true }) { Text("查看回复版本") }
                            TextButton(enabled = !busy && archiveView != null, onClick = { importArchive = true }) { Text("导入为独立历史") }
                        }
                        Row {
                            TextButton(enabled = !busy && archiveView != null, onClick = { archiveMaintenance = ArchiveMaintenance.ClearTurns }) { Text("清空对话") }
                            TextButton(enabled = !busy && archiveView != null, onClick = { archiveMaintenance = ArchiveMaintenance.DeleteArchive }) { Text("删除档案") }
                        }
                    }
                    if (mode != UnifiedConversationMode.Temporary) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (openedMemory != null) FilterChip(useMemory, { useMemory = !useMemory }, enabled = !busy, label = { Text("引用已确认记忆") })
                        if (mode == UnifiedConversationMode.Ordinary) {
                            FilterChip(useExpressions, { useExpressions = !useExpressions }, enabled = !busy, label = { Text("参考表达库") })
                        }
                    }
                    if (diagnostics != null) TextButton(onClick = { showInspector = true }) { Text("最近请求检查") }
                }
            },
            onSend = { input, photos ->
                if (availability == null && !busy) {
                    val selectedMode = mode
                    val selectedArchive = openedArchive
                    val selectedMemory = openedMemory.takeIf { useMemory }
                    val allowExpressions = useExpressions
                    val requestedVersion = visibilityVersion
                    busy = true
                    status = null
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                val answer = send.send(
                                    selectedMode, input, photos.size, photos.isNotEmpty(), allowExpressions,
                                    selectedMemory, DialogueTextEndpoint { prompt ->
                                        check(withContext(Dispatchers.Main.immediate) { visibilityVersion == requestedVersion })
                                        if (photos.isEmpty()) ChatGptSubscription.completeText(context, prompt, model, effort)
                                        else ChatGptSubscription.completeImages(context, prompt, photos, model, effort)
                                    },
                                    archive = selectedArchive?.history,
                                )
                                val updated = if (answer is UnifiedChatResult.Sent && selectedArchive != null) {
                                    conversations.loadHistory(ConversationHistorySource.UnlockedArchive(selectedArchive.history))
                                } else null
                                answer to updated
                            }
                            if (mode == selectedMode && visibilityVersion == requestedVersion) when (val answer = result.first) {
                                is UnifiedChatResult.Rejected -> status = answer.message
                                is UnifiedChatResult.Sent -> {
                                    val reply = answer.reply
                                    diagnostics = reply.diagnostics
                                    if (selectedMode == UnifiedConversationMode.Archive) {
                                        archiveView = result.second
                                        latestSpokenReplyId = visibleUnifiedChatLines(selectedMode, emptyList(), null, result.second)
                                            .lastOrNull()?.id
                                    } else {
                                        val additions = listOf(
                                            ChatLine("user", reply.userText, at = reply.at),
                                            ChatLine("assistant", reply.text, at = reply.at, expressionProvider = provider, expressionModel = model),
                                        )
                                        pageRows = (pageRows + additions).takeLast(ChatHistoryWindow)
                                        latestSpokenReplyId = additions.last().id
                                        if (selectedMode == UnifiedConversationMode.Ordinary) saveOrdinary(additions)
                                    }
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = "本次对话未能完成，请稍后重试。"
                        } finally {
                            busy = false
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun UnifiedPromptInspector(diagnostics: DialoguePromptDiagnostics, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("最近请求检查") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("自然对话策略 · ${diagnostics.scene.label}")
                diagnostics.curatedModules.forEach { Text(it.label) }
                Text("已确认记忆 ${diagnostics.approvedMemoryCount} 条 · 表达提示 ${diagnostics.hints.size} 条")
                Text("历史摘录 ${diagnostics.recentTurns} 轮 · 照片 ${diagnostics.attachmentCount} 张")
                Text("无工具调用 · ${diagnostics.characters} 字符")
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
