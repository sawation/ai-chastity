package com.roulete.chastity

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class ArchiveMaintenance { ClearTurns, DeleteArchive }
private data class ReplyUpdate(
    val variants: ChatReplyVersions? = null,
    val archived: ConversationSnapshot? = null,
    val error: String? = null,
    val diagnostics: DialoguePromptDiagnostics? = null,
)

@Composable
internal fun UnifiedChatScreen(
    provider: String,
    linked: Boolean,
    model: String,
    effort: String,
    confirmed: Boolean,
    configuredModel: String,
    onSaveOrdinary: (List<ChatLine>) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val conversations = remember(context) { ConversationRepository(context.noBackupFilesDir) }
    val send = remember(context) { UnifiedChat { text -> ExpressionFeedbackStore(context).dialogueReference(text) } }
    val localRole = remember(context) {
        DialogueRoleSession(DialogueRoleRepository(File(context.noBackupFilesDir, "dialogue-v2-role.json")))
    }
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
    var showRole by remember { mutableStateOf(false) }
    var showExpressions by remember { mutableStateOf(false) }
    var replySheet by remember(mode) { mutableStateOf<ChatReplySheet?>(null) }
    var archiveFeedback by remember(mode) { mutableStateOf<ArchiveFeedbackTarget?>(null) }
    var replyError by remember(mode) { mutableStateOf<String?>(null) }
    var confirmRoomHistory by remember { mutableStateOf(false) }
    var archiveMaintenance by remember(mode) { mutableStateOf<ArchiveMaintenance?>(null) }
    var diagnostics by remember(mode) { mutableStateOf<DialoguePromptDiagnostics?>(null) }
    var latestSpokenReplyId by remember(mode) { mutableStateOf<String?>(null) }
    var status by remember(mode) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var visibilityVersion by remember { mutableStateOf(0) }
    val tools = remember(mode, openedArchive, visibilityVersion) { ChatLocalTools(mode, SystemClock::elapsedRealtime) }
    var showTools by remember(tools) { mutableStateOf(false) }
    var studyPractice by remember(tools) { mutableStateOf<StudyPractice?>(null) }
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
        diagnostics = null
        showTools = false
        showArchives = false
        showMemory = false
        showInspector = false
        showRole = false
        showExpressions = false
        replySheet = null
        archiveFeedback = null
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
    LaunchedEffect(showRole) { if (showRole) localRole.load() }
    if (showTools && tools.available(openedMemory != null).isNotEmpty()) {
        ChatLocalToolsDialog(
            tools, openedMemory, studyPractice,
            onPractice = { studyPractice = tools.allowedPractice(it) },
            onDismiss = { showTools = false },
        )
    }

    if (showRole && mode != UnifiedConversationMode.Temporary) {
        ChatPanel(onDismiss = { showRole = false }) {
            DialogueRoleScreen(localRole, onBack = { showRole = false }, showReminders = false)
        }
    }
    if (showExpressions && mode == UnifiedConversationMode.Ordinary) {
        val library = remember(context) { ExpressionFeedbackStore(context) }
        ChatPanel(onDismiss = { showExpressions = false }) {
            ExpressionLibraryScreen(library) { showExpressions = false }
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
    val feedbackTarget = archiveFeedback
    if (feedbackTarget != null && openedArchive != null) {
        ExpressionFeedbackDialog(feedbackTarget.turn, null, feedbackTarget.editor, onClose = {
            archiveFeedback = null
            scope.launch {
                try {
                    val snapshot = withContext(Dispatchers.IO) {
                        conversations.loadHistory(ConversationHistorySource.UnlockedArchive(openedArchive.history))
                    }
                    if (archive == openedArchive) archiveView = snapshot
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (archive == openedArchive) status = "无法刷新档案。"
                }
            }
        })
    }
    val sheet = replySheet
    if (sheet != null) {
        fun changeVersion(index: Int?, publicPrompt: String = "") {
            if (busy || (index == null && availability != null)) return
            val selectedMode = mode
            val epoch = visibilityVersion
            busy = true
            replyError = null
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val endpoint = DialogueTextEndpoint { prompt ->
                            check(withContext(Dispatchers.Main.immediate) { visibilityVersion == epoch && mode == selectedMode })
                            ChatGptSubscription.completeText(context, prompt, model, effort)
                        }
                        val target = sheet.archiveTarget
                        if (openedArchive != null && target != null) {
                            var capture: DialoguePromptDiagnostics? = null
                            if (index == null) {
                                val generated = send.generateArchiveCandidate(openedArchive.history, target, publicPrompt, endpoint)
                                when (generated) {
                                    is UnifiedChatResult.Rejected -> return@withContext ReplyUpdate(error = generated.message, diagnostics = generated.diagnostics)
                                    is UnifiedChatResult.Sent -> capture = generated.reply.diagnostics
                                }
                            } else if (!send.chooseArchiveVersion(openedArchive.history, target, index)) {
                                return@withContext ReplyUpdate(error = "档案已有更新，请重新打开版本。")
                            }
                            return@withContext ReplyUpdate(
                                archived = conversations.loadHistory(ConversationHistorySource.UnlockedArchive(openedArchive.history)),
                                diagnostics = capture,
                            )
                        }
                        val repository = if (selectedMode == UnifiedConversationMode.Ordinary) {
                            MessageRepository(BetalockerDatabase.get(context).dao())
                        } else null
                        if (repository != null && !repository.hasReply(sheet.row.id, sheet.row.replyVersions)) {
                            return@withContext ReplyUpdate(error = "本机记录已有更新，请重新打开版本。")
                        }
                        val candidate = if (index == null) send.generateCandidate(sheet.question, endpoint) else null
                        if (candidate is UnifiedChatResult.Rejected) {
                            return@withContext ReplyUpdate(error = candidate.message, diagnostics = candidate.diagnostics)
                        }
                        val generated = (candidate as? UnifiedChatResult.Sent)?.reply
                        val variants = if (index != null) sheet.versions.choosing(index) else {
                            sheet.versions.added(sheet.original.text, ChatReplyVersion(checkNotNull(generated).text, provider, model))
                        } ?: return@withContext ReplyUpdate(error = "没有新的可用版本。", diagnostics = generated?.diagnostics)
                        if (repository != null && !repository.updateReplyVersions(sheet.row.id, sheet.row.replyVersions, variants)) {
                            return@withContext ReplyUpdate(error = "保存时记录已有更新，请重试。", diagnostics = generated?.diagnostics)
                        }
                        ReplyUpdate(variants = variants, diagnostics = generated?.diagnostics)
                    }
                    if (epoch == visibilityVersion && selectedMode == mode) {
                        replyError = result.error
                        result.diagnostics?.let { diagnostics = it }
                        result.archived?.let { snapshot ->
                            archiveView = snapshot
                            val updatedLines = visibleUnifiedChatLines(mode, emptyList(), null, snapshot)
                            val selected = snapshot.messages.firstOrNull { it.ordinal == sheet.archiveTarget?.turnIndex?.toLong() && it.selected }
                            replySheet = updatedLines.firstOrNull { it.id == selected?.id }?.let { chatReplySheet(it, updatedLines, snapshot) }
                        }
                        result.variants?.let { updated ->
                            val value = updated.encode()
                            val row = sheet.row.copy(replyVersions = value)
                            pageRows = pageRows.map { if (it.id == row.id) row else it }
                            roomHistory = roomHistory?.let { snapshot ->
                                snapshot.copy(messages = snapshot.messages.map {
                                    if (it.legacyRowId == row.id) it.copy(replyVersions = value) else it
                                })
                            }
                            replySheet = sheet.copy(row = row, versions = updated)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    replyError = "本次版本操作未完成，请重试。"
                } finally {
                    busy = false
                }
            }
        }
        ChatReplyVersionsDialog(
            sheet, busy, availability == null, replyError,
            onDismiss = { replySheet = null }, onChoose = { changeVersion(it) }, onGenerate = { changeVersion(null, it) },
        )
    }
    key(mode) {
        CompanionChatScreen(
            messages = lines,
            busy = busy,
            status = status ?: availability,
            sendAvailable = availability == null && (mode != UnifiedConversationMode.Archive || archiveView != null),
            attachmentsAllowed = availability == null && mode != UnifiedConversationMode.Archive,
            feedbackEnabled = mode == UnifiedConversationMode.Ordinary,
            latestSpokenReplyId = latestSpokenReplyId,
            onReplyVersions = { row ->
                replyError = null
                replySheet = chatReplySheet(row, lines, archiveView)
            },
            onArchiveFeedback = openedArchive?.let { selectedArchive ->
                { row ->
                    val selected = chatReplySheet(row, lines, archiveView)
                    val target = selected?.archiveTarget
                    val turn = expressionTurnAt(lines, lines.indexOfFirst { it.id == row.id })
                    if (selected != null && target != null && turn != null) {
                        archiveFeedback = ArchiveFeedbackTarget(
                            turn, ArchiveExpressionEditor(selectedArchive.history, target, selected.versions.selected, turn.messageId),
                        )
                    }
                }
            },
            toolbar = {
                val scopeLabel = when (mode) {
                    UnifiedConversationMode.Ordinary -> "普通聊天"
                    UnifiedConversationMode.Temporary -> "临时聊天"
                    UnifiedConversationMode.Archive -> "档案 · ${openedArchive?.name.orEmpty()}"
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        modifier = Modifier.size(40.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = CircleShape,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("琉", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text("琉璃子", style = MaterialTheme.typography.titleMedium)
                        Text(
                            scopeLabel + " · " + chatHeaderModel(provider, configuredModel, availability == null),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box {
                        TextButton(enabled = !busy, onClick = { showOptions = true }) { Text("菜单") }
                        DropdownMenu(expanded = showOptions, onDismissRequest = { showOptions = false }) {
                            if (mode != UnifiedConversationMode.Temporary) {
                                DropdownMenuItem(text = { Text("本地工具") }, onClick = { showOptions = false; showTools = true })
                                DropdownMenuItem(text = { Text("角色设置") }, onClick = { showOptions = false; showRole = true })
                                DropdownMenuItem(text = { Text("角色记忆") }, onClick = { showOptions = false; showMemory = true })
                                if (openedMemory != null) DropdownMenuItem(
                                    text = { Text(if (useMemory) "停止引用记忆" else "引用已确认记忆") },
                                    onClick = { useMemory = !useMemory; showOptions = false },
                                )
                            }
                            if (mode == UnifiedConversationMode.Ordinary) {
                                DropdownMenuItem(text = { Text("表达库") }, onClick = { showOptions = false; showExpressions = true })
                                DropdownMenuItem(
                                    text = { Text(if (useExpressions) "停止参考表达库" else "参考表达库") },
                                    onClick = { useExpressions = !useExpressions; showOptions = false },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (roomHistory == null) "打开本机普通历史" else "隐藏本机普通历史") },
                                    onClick = {
                                        showOptions = false
                                        if (roomHistory == null) confirmRoomHistory = true else roomHistory = null
                                    },
                                )
                            }
                            DropdownMenuItem(text = { Text("切换本地档案") }, onClick = { showOptions = false; showArchives = true })
                            if (mode != UnifiedConversationMode.Ordinary) DropdownMenuItem(
                                text = { Text("普通聊天") }, onClick = { switchMode(UnifiedConversationMode.Ordinary) },
                            )
                            if (mode != UnifiedConversationMode.Temporary) DropdownMenuItem(
                                text = { Text("临时聊天") }, onClick = { switchMode(UnifiedConversationMode.Temporary) },
                            )
                            if (mode == UnifiedConversationMode.Archive) {
                                DropdownMenuItem(text = { Text("档案回复历史") }, enabled = archiveView != null,
                                    onClick = { showOptions = false; viewVersions = true })
                                DropdownMenuItem(text = { Text("导入为独立历史") }, enabled = archiveView != null,
                                    onClick = { showOptions = false; importArchive = true })
                                DropdownMenuItem(text = { Text("清空档案对话") }, enabled = archiveView != null,
                                    onClick = { showOptions = false; archiveMaintenance = ArchiveMaintenance.ClearTurns })
                                DropdownMenuItem(text = { Text("删除当前档案") }, enabled = archiveView != null,
                                    onClick = { showOptions = false; archiveMaintenance = ArchiveMaintenance.DeleteArchive })
                            }
                            if (diagnostics != null) DropdownMenuItem(
                                text = { Text("上下文检查") }, onClick = { showOptions = false; showInspector = true },
                            )
                        }
                    }
                }
            },
            onSend = { input, photos ->
                if (availability == null && !busy) {
                    val selectedMode = mode
                    val selectedArchive = openedArchive
                    val selectedMemory = openedMemory.takeIf { useMemory }
                    val allowExpressions = useExpressions
                    val selectedPractice = tools.allowedPractice(studyPractice)
                    studyPractice = null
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
                                    role = if (selectedMode == UnifiedConversationMode.Temporary) DialogueRoleGuidance()
                                    else localRole.guidance(DialoguePolicy.choose(input)),
                                    studyPractice = selectedPractice,
                                )
                                if (answer is UnifiedChatResult.Sent && selectedMode != UnifiedConversationMode.Temporary) {
                                    localRole.recordCompletedTurn(answer.reply.diagnostics.scene)
                                }
                                val updated = if (answer is UnifiedChatResult.Sent && selectedArchive != null) {
                                    conversations.loadHistory(ConversationHistorySource.UnlockedArchive(selectedArchive.history))
                                } else null
                                answer to updated
                            }
                            if (mode == selectedMode && visibilityVersion == requestedVersion) when (val answer = result.first) {
                                is UnifiedChatResult.Rejected -> {
                                    status = answer.message
                                    answer.diagnostics?.let { diagnostics = it }
                                }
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
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${diagnostics.characters} 字符 · 实际 Token 用量：接口未提供")
                Text("本地工具不会由模型调用。")
                diagnostics.inspectedSections.forEach { section ->
                    Column {
                        Text(
                            "${section.kind.label} · ${section.name} · ${section.characters} 字符",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(section.preview ?: "原文已隐藏")
                    }
                }
                val present = diagnostics.inspectedSections.mapTo(mutableSetOf()) { it.kind }
                val absent = listOf(PromptSectionKind.Skill, PromptSectionKind.Memory, PromptSectionKind.Expression,
                    PromptSectionKind.History, PromptSectionKind.StudyTask).filterNot { it in present }
                if (absent.isNotEmpty()) Text("本次未发送：${absent.joinToString("、") { it.label }}")
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

internal fun chatHeaderModel(provider: String, configured: String, available: Boolean): String {
    val name = when (provider) {
        "chatgpt" -> "ChatGPT"
        "grok" -> "Grok"
        "gemini" -> "Gemini"
        else -> "未配置"
    }
    return listOfNotNull(name, configured.takeIf(String::isNotBlank), if (available) null else "暂不可用")
        .distinct().joinToString(" ")
}

@Composable
private fun ChatPanel(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
        ) {
            Box(Modifier.heightIn(max = 580.dp)) { content() }
        }
    }
}
