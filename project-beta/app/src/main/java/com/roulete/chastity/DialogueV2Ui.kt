package com.roulete.chastity

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DialogueV2Screen(
    provider: String,
    chatGptLinked: Boolean,
    chatGptModel: String,
    chatGptEffort: String,
    chatGptConfirmed: Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val unavailable = dialogueV2Unavailable(provider, chatGptLinked, chatGptModel, chatGptConfirmed)
    val endpoint = remember(context, unavailable, chatGptModel, chatGptEffort) {
        if (unavailable != null) null else DialogueTextEndpoint { prompt ->
            withContext(Dispatchers.IO) {
                ChatGptSubscription.completeText(context, prompt, chatGptModel, chatGptEffort)
            }
        }
    }
    val localRole = remember(context) {
        DialogueRoleSession(DialogueRoleRepository(File(context.noBackupFilesDir, "dialogue-v2-role.json")))
    }
    val conversations = remember(context) { ConversationRepository(context.noBackupFilesDir) }
    var archive by remember(provider, chatGptLinked, chatGptModel, chatGptConfirmed) {
        mutableStateOf<OpenDialogueArchive?>(null)
    }
    var pageReset by remember { mutableStateOf(0) }
    val session = remember(context, localRole, provider, chatGptLinked, chatGptModel, chatGptConfirmed, archive, pageReset) {
        val store = archive?.history
        if (store == null) DialogueV2Session()
        else DialogueV2Session(localRole, store, ExpressionFeedbackStore(context)::dialogueReference)
    }
    val state by session.state.collectAsState()
    val roleState by localRole.state.collectAsState()
    val scope = key(session) { rememberCoroutineScope() }
    val scrolling = key(session) { rememberLazyListState() }
    var draft by remember(session) { mutableStateOf("") }
    var useRecentContext by remember(session, endpoint) { mutableStateOf(false) }
    var useExpressionReference by remember(session, endpoint) { mutableStateOf(false) }
    var contextOptionsOpen by remember(session) { mutableStateOf(false) }
    var diagnosticsOpen by remember(session) { mutableStateOf(false) }
    var confirmClear by remember(session) { mutableStateOf(false) }
    var confirmDelete by remember(session) { mutableStateOf(false) }
    var archiveDialog by remember(session) { mutableStateOf(false) }
    var importDialog by remember(session) { mutableStateOf(false) }
    var memoryDialog by remember(session) { mutableStateOf(false) }
    var openedMemory by remember(session) { mutableStateOf<MemoryRepository?>(null) }
    var useRoleMemory by remember(session, endpoint, openedMemory) { mutableStateOf(false) }
    var roleSettingsOpen by remember(session) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reminderEnabled = roleState.local?.reminder?.enabled == true
    val conversationIdle by rememberUpdatedState(
        !state.busy && !confirmClear && !confirmDelete && !archiveDialog && !importDialog && !memoryDialog && draft.isBlank(),
    )
    val memoryHandle = openedMemory
    DisposableEffect(memoryHandle) { onDispose { memoryHandle?.close() } }

    DisposableEffect(session, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                archive?.history?.close()
                openedMemory?.close()
                openedMemory = null
                session.close()
                archive = null
                pageReset++
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            session.close()
        }
    }
    LaunchedEffect(session) { session.loadHistory() }
    LaunchedEffect(localRole, roleSettingsOpen, archive != null) {
        if (archive != null) localRole.load()
    }
    LaunchedEffect(localRole, lifecycle, reminderEnabled, roleSettingsOpen, archive != null) {
        if (archive != null && reminderEnabled && !roleSettingsOpen) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                localRole.noteActivity()
                while (isActive) {
                    localRole.tick(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), conversationIdle)
                    delay(15_000L)
                }
            }
        }
    }

    if (roleSettingsOpen) {
        DialogueRoleScreen(localRole, onBack = { roleSettingsOpen = false })
        return
    }

    fun leavePage() {
        session.close()
        openedMemory?.close()
        openedMemory = null
        archive?.history?.close()
        archive = null
        onBack()
    }
    BackHandler { leavePage() }
    val latest = state.turns.lastOrNull()
    LaunchedEffect(session, state.turns.size, latest?.user, latest?.versions?.size) {
        if (state.turns.isNotEmpty()) scrolling.scrollToItem(state.turns.lastIndex)
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(if (archive == null) "清理本页对话？" else "清空所选档案？") },
            text = { Text("将清空当前的 V2 回复、候选和所选版本。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        if (session.clearHistory()) {
                            useRecentContext = false
                            diagnosticsOpen = false
                        }
                    }
                }) { Text("清理对话") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除所选本地档案？") },
            text = { Text("将删除「${archive?.name.orEmpty()}」及其中的全部对话。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch { if (session.deleteArchive()) archive = null }
                }) { Text("删除档案") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
    if (archiveDialog) {
        DialogueArchiveDialog(
            conversations = conversations,
            onDismiss = { archiveDialog = false },
            onOpened = { opened ->
                archiveDialog = false
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) archive = opened
                else opened.history.close()
            },
        )
    }
    if (importDialog) {
        val selectedArchive = archive
        if (selectedArchive != null) {
            ConversationImportDialog(conversations, selectedArchive.name, selectedArchive.history) {
                importDialog = false
            }
        }
    }
    if (memoryDialog && archive != null) {
        RoleMemoryDialog(
            repository = openedMemory,
            onOpen = { opened ->
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) openedMemory = opened
                else opened.close()
            },
            onLock = {
                openedMemory?.close()
                openedMemory = null
            },
            onDismiss = { memoryDialog = false },
        )
    }
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("纯文字对话 V2", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (archive != null) {
                TextButton(enabled = !state.busy, onClick = {
                    localRole.noteActivity()
                    roleSettingsOpen = true
                }) { Text("角色设置") }
            }
            TextButton(onClick = { leavePage() }) { Text("返回 V1") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            val opened = archive
            Text(
                if (opened == null) "临时对话" else "本地档案 · ${opened.name}",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
            )
            if (opened == null) {
                TextButton(enabled = !state.busy, onClick = { archiveDialog = true }) { Text("本地档案") }
            } else {
                TextButton(onClick = {
                    session.close()
                    archive = null
                }) { Text("关闭档案") }
            }
        }
        unavailable?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        roleState.notice?.takeIf { archive != null }?.let { notice ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(notice.wording, modifier = Modifier.weight(1f))
                    TextButton(onClick = localRole::dismissReminder) { Text("关闭提醒") }
                }
            }
        }
        LazyColumn(
            state = scrolling,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(state.turns) { index, turn ->
                val isLatest = index == state.turns.lastIndex
                var showVersions by remember(session, turn.user, isLatest, turn.versions.size) { mutableStateOf(isLatest) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("我：${turn.user}")
                        if (showVersions && turn.versions.size > 1) {
                            turn.versions.forEachIndexed { version, reply ->
                                val title = if (version == 0) "原回复" else "候选 $version"
                                Text(title, style = MaterialTheme.typography.titleSmall)
                                Text(reply)
                                if (version == turn.selectedVersion) {
                                    Text("当前采用", style = MaterialTheme.typography.bodySmall)
                                } else {
                                    TextButton(enabled = !state.busy, onClick = {
                                        scope.launch { session.chooseVersion(index, version) }
                                    }) {
                                        Text("采用$title")
                                    }
                                }
                            }
                        } else {
                            Text("琉璃子：${turn.reply}")
                        }
                        if (turn.versions.size > 1 && !isLatest) {
                            TextButton(onClick = { showVersions = !showVersions }) {
                                Text(if (showVersions) "收起版本" else "查看并选择版本")
                            }
                        }
                        if (isLatest && turn.versions.size < DialogueV2VersionLimit) {
                            TextButton(enabled = !state.busy && endpoint != null, onClick = {
                                val options = DialogueV2Options(
                                    useRecentContext, useExpressionReference, openedMemory.takeIf { useRoleMemory },
                                )
                                scope.launch { session.regenerateLatest(options, endpoint) }
                            }) { Text(if (archive == null) "生成另一版" else "重发本轮文字生成另一版") }
                        }
                    }
                }
            }
        }
        TextButton(onClick = { contextOptionsOpen = !contextOptionsOpen }) {
            Text(if (contextOptionsOpen) "收起上下文选项" else "上下文选项")
        }
        if (contextOptionsOpen) {
            if (archive == null) {
                DialogueV2Option(
                    label = "随请求附上本页最近两轮摘录",
                    checked = useRecentContext,
                    enabled = !state.busy,
                    onChange = { useRecentContext = it },
                )
            } else {
                Text("档案前文留在本机。", style = MaterialTheme.typography.bodySmall)
            }
            if (archive != null) {
                DialogueV2Option(
                    label = "参考本地归纳的表达风格",
                    checked = useExpressionReference,
                    enabled = !state.busy,
                    onChange = { useExpressionReference = it },
                )
                TextButton(enabled = !state.busy, onClick = { memoryDialog = true }) { Text("角色记忆") }
                if (openedMemory != null) {
                    DialogueV2Option(
                        label = "本页发送时可引用相关的已确认摘要",
                        checked = useRoleMemory,
                        enabled = !state.busy,
                        onChange = { useRoleMemory = it },
                    )
                }
            }
            if (state.turns.isNotEmpty()) {
                TextButton(enabled = !state.busy, onClick = { confirmClear = true }) {
                    Text(if (archive == null) "清理本页对话" else "清空档案对话")
                }
            }
            if (archive != null) {
                TextButton(enabled = !state.busy, onClick = { importDialog = true }) { Text("导入为独立历史") }
                TextButton(enabled = !state.busy, onClick = { confirmDelete = true }) { Text("删除档案") }
            }
        }
        state.diagnostics?.let { diagnostics ->
            TextButton(onClick = { diagnosticsOpen = !diagnosticsOpen }) {
                Text(if (diagnosticsOpen) "收起本地诊断" else "查看最近请求诊断")
            }
            if (diagnosticsOpen) {
                Text(
                    (if (diagnostics.candidate) "候选 · " else "") +
                        "${diagnostics.scene.label} · ${diagnostics.characters}/${diagnostics.characterLimit} 字符" +
                        " · 约 ${diagnostics.estimatedTokens} tokens · 前文 ${diagnostics.recentTurns} 轮",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (diagnostics.hints.isNotEmpty()) {
                    Text("风格参考：${diagnostics.hints.joinToString("、") { it.label }}", style = MaterialTheme.typography.bodySmall)
                }
                diagnostics.roleTone?.let {
                    Text("模拟语气：${it.label}", style = MaterialTheme.typography.bodySmall)
                }
                if (diagnostics.growthHints.isNotEmpty()) {
                    Text("成长风格：${diagnostics.growthHints.joinToString("、") { it.label }}", style = MaterialTheme.typography.bodySmall)
                }
                roleState.error?.takeIf { archive != null }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                diagnostics.reference?.let { reference ->
                    Text(
                        "本地评价 ${reference.relatedRecords}/${reference.eligibleRecords} 条相关 · " +
                            "候选正面 ${reference.positiveMatches}、负面 ${reference.negativeMatches}、改写 ${reference.correctionMatches}" +
                            " · 有效偏好 ${reference.approvedRules} 条",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                diagnostics.referenceUses.forEach { use ->
                    val from = when (val source = use.source) {
                        is DialogueReferenceSource.Rule -> "审批规则 ${source.rule.key} · 第 ${source.revision} 版"
                        is DialogueReferenceSource.Sample -> "${source.kind.label}样本 ${source.localCode}"
                    }
                    Text("实际采用「${use.hint.label}」· $from", style = MaterialTheme.typography.bodySmall)
                }
                if (state.referenceUnavailable) {
                    Text("本次跳过了无法读取的本地表达参考。", style = MaterialTheme.typography.bodySmall)
                }
                if (state.styleFlags.isNotEmpty()) {
                    Text("当前版本检查：${state.styleFlags.joinToString("、") { it.label }}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        state.status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.historyError?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            if (!state.historyReady) {
                TextButton(onClick = { scope.launch { session.loadHistory() } }) { Text("重试读取") }
            }
        }
        OutlinedTextField(
            value = draft,
            onValueChange = {
                if (it.length <= DialogueV2InputLimit) {
                    draft = it
                    if (archive != null) localRole.noteActivity()
                }
            },
            label = { Text("文字消息") },
            supportingText = { Text("${draft.length}/$DialogueV2InputLimit") },
            maxLines = 3,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            enabled = !state.busy && state.historyReady && endpoint != null && draft.isNotBlank(),
            onClick = {
                val submitted = draft
                val options = DialogueV2Options(
                    useRecentContext, useExpressionReference, openedMemory.takeIf { useRoleMemory },
                )
                scope.launch {
                    if (session.submit(submitted, options, endpoint) && draft == submitted) draft = ""
                }
            },
        ) { Text(if (state.busy) "正在回复…" else "发送文字") }
    }
}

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

@Composable
private fun DialogueV2Option(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}
