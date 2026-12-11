package com.roulete.chastity

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import java.util.UUID

private enum class ArchiveMaintenance { ClearTurns, DeleteArchive }
private data class ReplyUpdate(
    val variants: ChatReplyVersions? = null,
    val archived: ConversationSnapshot? = null,
    val error: String? = null,
    val promptMessageId: String? = null,
    val promptVersion: Int? = null,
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
    fun activeScope(): String? = if (linked && provider == "chatgpt") ChatGptSubscription.chatScope(context) else null
    var accountScope by remember(context, linked, provider) { mutableStateOf(activeScope()) }
    DisposableEffect(lifecycle, context, linked, provider) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) accountScope = activeScope()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    key(accountScope) {
        AccountScopedChatScreen(provider, linked, model, effort, confirmed, configuredModel, accountScope, onSaveOrdinary)
    }
}

@Composable
private fun AccountScopedChatScreen(
    provider: String,
    linked: Boolean,
    model: String,
    effort: String,
    confirmed: Boolean,
    configuredModel: String,
    accountScope: String?,
    onSaveOrdinary: (List<ChatLine>) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val conversations = remember(context) { ConversationRepository(context.noBackupFilesDir) }
    val safeRoles = remember(context) { SafeRoleWorkspace(File(context.noBackupFilesDir, SafeRoleWorkspaceFile)) }
    val persona = remember(context) {
        RurikoSkillRouter { path -> context.assets.open(path).bufferedReader().use { it.readText() } }
    }
    val contextPrefs = remember(context) { context.getSharedPreferences("dialogue-continuity", android.content.Context.MODE_PRIVATE) }
    val d1 = remember(context) { D1PersonaAssets { path -> context.assets.open(path).bufferedReader().use { it.readText() } } }
    val personaRepo = remember(context, accountScope) { personaLabRepository(context, accountScope) }
    var libraryBase by remember(personaRepo) { mutableStateOf<PersonaLibraryBase?>(null) }
    var official by remember(personaRepo) { mutableStateOf<PersonaSelection?>(null) }
    var libraryFailure by remember(personaRepo) { mutableStateOf<String?>(null) }
    LaunchedEffect(personaRepo) {
        try {
            val (base, selected) = withContext(Dispatchers.IO) {
                val base = personaLibraryBase(safeRoles.history(), {
                    val reviewed = !contextPrefs.getBoolean("legacyRoleProjection", false)
                    SafeRolePack(markdown = persona.withReviewedOriginal(reviewed).required().toMap())
                }, if (d1.present()) d1.versions() else emptyList(), contextPrefs.getBoolean("d1-selected", true))
                base to personaRepo.read().personaSelection(base.initial)
            }
            libraryBase = base
            official = selected
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { libraryFailure = failure.message ?: "无法读取本机角色版本库。" }
    }
    val send = remember(context, persona, official) {
        val selected = official
        UnifiedChat(persona, workingCopy = {
            selected?.role() ?: if (selected == null) throw PersonaConfigurationException("正式角色尚未加载") else null
        }) { text -> ExpressionFeedbackStore(context).dialogueReference(text) }
    }
    val localRole = remember(context) {
        DialogueRoleSession(DialogueRoleRepository(File(context.noBackupFilesDir, "dialogue-v2-role.json")))
    }
    val saveOrdinary by rememberUpdatedState(onSaveOrdinary)
    val availability = dialogueV2Unavailable(provider, linked, model, confirmed)
    var mode by remember { mutableStateOf(UnifiedConversationMode.Ordinary) }
    var archive by remember { mutableStateOf<OpenDialogueArchive?>(null) }
    var named by remember { mutableStateOf<OpenOwnedConversation?>(null) }
    var memory by remember { mutableStateOf<MemoryRepository?>(null) }
    val openedMemory = memory
    val openedArchive = archive
    val selectedNamed = named
    val encryptedHistory = openedArchive?.history ?: selectedNamed?.history
    DisposableEffect(openedMemory) { onDispose { openedMemory?.close() } }
    DisposableEffect(openedArchive) { onDispose { openedArchive?.history?.close() } }

    var roomHistory by remember { mutableStateOf<ConversationSnapshot?>(null) }
    var roomCursors by remember { mutableStateOf<List<Long?>>(listOf(null)) }
    var olderRoomCursor by remember { mutableStateOf<Long?>(null) }
    var archiveView by remember(encryptedHistory) { mutableStateOf<ConversationSnapshot?>(null) }
    var pageRows by remember(mode, accountScope) { mutableStateOf(emptyList<ChatLine>()) }
    var useMemory by remember(mode, openedMemory) { mutableStateOf(false) }
    var useExpressions by remember(mode) { mutableStateOf(false) }
    var previousContinuity by remember(contextPrefs) { mutableStateOf(ChatContinuity(
        contextPrefs.getBoolean("enabled", true), contextPrefs.getInt("rounds", 20).coerceIn(1, 60),
        contextPrefs.getInt("tokens", 6000).coerceIn(2000, 32000), contextPrefs.getBoolean("examples", true),
        contextPrefs.getBoolean("condensedRole", false),
        contextPrefs.getBoolean("earlierSummary", false),
        contextPrefs.getBoolean("legacyRoleProjection", false),
    )) }
    var d1Continuity by remember(contextPrefs) { mutableStateOf(ChatContinuity(
        enabled = contextPrefs.getBoolean("d1-context", true),
        rounds = contextPrefs.getInt("d1-rounds", 20).coerceIn(1, 60),
        inputTokens = contextPrefs.getInt("d1-tokens", D1PersonaAssets.DefaultChatBudget).coerceIn(2000, 32000),
        examples = false,
        earlierSummary = contextPrefs.getBoolean("d1-summary", false),
    )) }
    val useD1Preferences = libraryBase?.initial?.profile == PersonaProfile.D1 && mode != UnifiedConversationMode.Temporary
    fun continuityFor(selected: PersonaSelection?): ChatContinuity {
        val prefs = if (useD1Preferences) d1Continuity else previousContinuity
        return when (selected?.profile) {
            PersonaProfile.D1, PersonaProfile.Published -> prefs.copy(condensedRole = false, legacyRoleProjection = false)
            PersonaProfile.Legacy -> prefs.copy(examples = previousContinuity.examples,
                condensedRole = previousContinuity.condensedRole, legacyRoleProjection = previousContinuity.legacyRoleProjection)
            null -> previousContinuity
        }
    }
    var scopedTraceState by remember(mode, encryptedHistory, accountScope) { mutableStateOf(false) }
    val continuity = continuityFor(official.takeIf { mode != UnifiedConversationMode.Temporary }).copy(traceState = scopedTraceState)
    val roleAvailable = mode == UnifiedConversationMode.Temporary || official != null
    var showContinuity by remember { mutableStateOf(false) }
    var ownedReady by remember(mode, accountScope) { mutableStateOf(accountScope == null || mode != UnifiedConversationMode.Ordinary) }
    var showOptions by remember { mutableStateOf(false) }
    var showArchives by remember { mutableStateOf(false) }
    var showNamed by remember { mutableStateOf(false) }
    var importArchive by remember { mutableStateOf(false) }
    var viewVersions by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var showRole by remember { mutableStateOf(false) }
    var showSafeRoles by remember { mutableStateOf(false) }
    var showExpressions by remember { mutableStateOf(false) }
    var replySheet by remember(mode) { mutableStateOf<ChatReplySheet?>(null) }
    var archiveFeedback by remember(mode) { mutableStateOf<ArchiveFeedbackTarget?>(null) }
    var replyError by remember(mode) { mutableStateOf<String?>(null) }
    var confirmRoomHistory by remember { mutableStateOf(false) }
    var archiveMaintenance by remember(mode) { mutableStateOf<ArchiveMaintenance?>(null) }
    var latestSpokenReplyId by remember(mode, selectedNamed?.info?.id) { mutableStateOf<String?>(null) }
    var status by remember(mode, selectedNamed?.info?.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(mode, accountScope) {
        val owner = accountScope ?: return@LaunchedEffect
        if (mode == UnifiedConversationMode.Ordinary) {
            try {
                pageRows = withContext(Dispatchers.IO) {
                    BetalockerDatabase.get(context).dao().getOwnedChat(owner, DialogueOlderContextTurns * 2).asReversed().map { it.toChatLine() }
                }
                ownedReady = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status = "无法读取当前账号的本机对话。" }
        }
    }
    var busy by remember { mutableStateOf(false) }
    var visibilityVersion by remember { mutableStateOf(0) }
    val tools = remember(mode, encryptedHistory, visibilityVersion) { ChatLocalTools(mode, SystemClock::elapsedRealtime) }
    var showTools by remember(tools) { mutableStateOf(false) }
    var studyPractice by remember(tools) { mutableStateOf<StudyPractice?>(null) }
    val scope = rememberCoroutineScope()
    val exportPrompt = rememberReviewedDocumentExport(context) { saved ->
        status = if (saved) "已导出脱敏请求快照。" else "未能导出请求快照。"
    }
    val promptScope = remember(mode, encryptedHistory, visibilityVersion, accountScope) { UUID.randomUUID().toString() }
    val promptMemory = remember(promptScope) { PromptMemory() }
    var showPromptLab by remember(promptScope) { mutableStateOf(false) }
    // The document picker may stop the activity. Keep the lab mounted to receive its result.
    var showPersonaLab by remember(accountScope) { mutableStateOf(false) }
    var latestWire by remember(promptScope) { mutableStateOf<ReplyPromptSnapshot?>(null) }
    var openedPrompt by remember(promptScope) { mutableStateOf<OpenReplyPrompt?>(null) }
    val journal = remember(accountScope, mode, encryptedHistory, archiveView?.id) {
        val conversation = if (mode.encrypted) archiveView?.id else if (mode == UnifiedConversationMode.Ordinary) "ordinary" else null
        if (accountScope != null && conversation != null) {
            val protection = if (mode.encrypted) encryptedHistory?.promptBodyProtection() else DevicePromptBodyProtection
            PersistentPromptJournal(BetalockerDatabase.get(context).promptJournal(), accountScope, conversation, protection)
        } else null
    }
    LaunchedEffect(journal) {
        if (journal != null && latestWire == null) {
            latestWire = withContext(Dispatchers.IO) { runCatching { journal.latest() }.getOrNull() }
        }
    }
    var savePrompts by remember(promptScope, journal) {
        mutableStateOf(journal != null && contextPrefs.getBoolean("persistSnapshots:$accountScope", contextPrefs.getBoolean("persistSnapshots", true)))
    }
    var captureBody by remember(promptScope, journal) {
        mutableStateOf(journal != null && contextPrefs.getBoolean("captureSnapshotText:$accountScope", false))
    }
    var captureEphemeral by remember(promptScope) { mutableStateOf(true) }
    fun updateSnapshotPreference(enabled: Boolean) {
        savePrompts = enabled
        if (journal != null) contextPrefs.edit().putBoolean("persistSnapshots:$accountScope", enabled).apply()
    }
    var consentPromptSaving by remember(promptScope) { mutableStateOf(false) }
    var clearPrompts by remember(promptScope) { mutableStateOf(false) }
    var showPromptRetention by remember(promptScope) { mutableStateOf(false) }
    DisposableEffect(promptMemory) { onDispose { promptMemory.clear() } }

    fun switchMode(next: UnifiedConversationMode) {
        visibilityVersion++
        memory?.close()
        memory = null
        archive?.history?.close()
        archive = null
        named = null
        roomHistory = null
        showOptions = false
        mode = next
    }
    val onStop by rememberUpdatedState {
        visibilityVersion++
        showContinuity = false
        promptMemory.clear()
        showTools = false
        showArchives = false
        showNamed = false
        showMemory = false
        showRole = false
        showExpressions = false
        replySheet = null
        archiveFeedback = null
        confirmRoomHistory = false
        importArchive = false
        viewVersions = false
        archiveMaintenance = null
        when (mode) {
            UnifiedConversationMode.Archive, UnifiedConversationMode.NamedOrdinary -> switchMode(UnifiedConversationMode.Ordinary)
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
    LaunchedEffect(encryptedHistory) {
        val selected = encryptedHistory ?: return@LaunchedEffect
        try {
            archiveView = withContext(Dispatchers.IO) {
                runCatching { selected.prunePromptSnapshots() }
                conversations.loadHistory(ConversationHistorySource.UnlockedArchive(selected))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = "无法读取这个会话。请关闭后重新解锁。"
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

    val baseForVersionLibrary = libraryBase
    if (showRole && mode != UnifiedConversationMode.Temporary) {
        ChatPanel(onDismiss = { showRole = false }) {
            DialogueRoleScreen(
                localRole, onBack = { showRole = false }, showReminders = false,
                onSafeSkills = baseForVersionLibrary?.let { { showRole = false; showSafeRoles = true } },
            )
        }
    }
    val versionTemplate = { SafeRolePack(markdown = persona.withReviewedOriginal(true).required().toMap()) }
    val reviewBudget = { selection: PersonaSelection ->
        val settings = continuityFor(selection)
        DialoguePromptBuilder.build("你好。", emptyList(), useRecentContext = false, reference = null,
            persona = persona.withReviewedOriginal(!settings.legacyRoleProjection).withWorkingCopy(selection.role()),
            continuity = settings).diagnostics.estimatedInputTokens
    }
    val verifyRoleScope = { accountScope == null || ChatGptSubscription.chatScope(context) == accountScope }
    if (showSafeRoles && baseForVersionLibrary != null) {
        PersonaVersionLibraryDialog(personaRepo, baseForVersionLibrary, versionTemplate,
            persona.withReviewedOriginal(true)::resolveLegacyDraft, reviewBudget, verifyRoleScope,
            onChange = { official = it.personaSelection(baseForVersionLibrary.initial) }, onClose = { showSafeRoles = false })
    }
    if (showPersonaLab) {
        val permittedMemory = openedMemory?.takeIf { useMemory && mode != UnifiedConversationMode.Temporary && (encryptedHistory?.allowsMemory(it) != false) }
        val memorySource: (() -> List<RoleMemoryFact>)? = permittedMemory?.let { source -> { source.reviewedFactsFor(RurikoMemoryRole) } }
        val expressionSource: (suspend (String) -> List<DialogueStyleHint>)? = if (mode == UnifiedConversationMode.Ordinary && useExpressions) {
            { text -> ExpressionFeedbackStore(context).dialogueReference(text).hints }
        } else null
        PersonaLabDialog(accountScope, provider, linked, confirmed, model, effort, memorySource, expressionSource,
            libraryBase = baseForVersionLibrary, reviewBudget = reviewBudget,
            onOfficialChange = { if (baseForVersionLibrary != null) official = it.personaSelection(baseForVersionLibrary.initial) },
        ) { showPersonaLab = false }
    }
    if (showPromptLab) {
        val epoch = visibilityVersion
        val configuredForLab = provider == "chatgpt" && model.isNotBlank()
        val labModel = PromptLabModel(
            if (configuredForLab) model else "gpt-synthetic-model",
            if (configuredForLab) effort else "",
            availability == null,
        )
        val activePack = remember(promptScope, official) { runCatching {
            if (mode == UnifiedConversationMode.Temporary) null else checkNotNull(official).role()
        } }
        val lab = remember(promptScope, labModel, persona, activePack, continuity.legacyRoleProjection) {
            PromptLabSession(labModel.copy(sendAvailable = labModel.sendAvailable && activePack.isSuccess),
                persona.withReviewedOriginal(!continuity.legacyRoleProjection), activePack.getOrNull())
        }
        val current = encryptedHistory
        val localSource: (() -> PromptLabLocalContext)? = current?.let { history ->
            {
                val turns = history.load().turns.filter { accountScope != null && it.contextOwner == accountScope }
                    .takeLast(4).filter(DialogueContextBuilder::safeForContext)
                    .map { DialogueV2Turn(it.user, it.reply) }
                val reviewed = openedMemory?.takeIf {
                    history.kind == EncryptedChatKind.NamedOrdinary && history.allowsMemory(it)
                }
                PromptLabLocalContext(turns, reviewed?.reviewedFactsFor(RurikoMemoryRole).orEmpty())
            }
        }
        ChatPanel(onDismiss = { showPromptLab = false }) {
            if (activePack.isFailure) {
                Column {
                    Text("无法读取角色工作副本。")
                    TextButton(onClick = { showPromptLab = false }) { Text("关闭") }
                }
            } else PromptLabScreen(
                lab,
                labModel,
                localSource,
                endpoint = { ticket, capture ->
                    ChatGptSubscription.dialogueEndpoint(context, labModel.model, labModel.effort, capture = capture) {
                        check(withContext(Dispatchers.Main.immediate) {
                            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && visibilityVersion == epoch &&
                                showPromptLab && lab.allowsWrite(ticket)
                        })
                    }
                },
                onClose = { showPromptLab = false },
            )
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
    if (showNamed && mode != UnifiedConversationMode.Temporary) {
        if (openedMemory == null) {
            RoleMemoryDialog(
                null,
                onOpen = { unlocked ->
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) memory = unlocked
                    else unlocked.close()
                },
                onLock = {},
                onDismiss = { showNamed = false },
                unlockForConversations = true,
            )
        } else {
            OwnedConversationsDialog(
                openedMemory.conversations,
                onOpen = { next ->
                    showNamed = false
                    if (memory === openedMemory && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        visibilityVersion++
                        archive?.history?.close()
                        archive = null
                        roomHistory = null
                        replySheet = null
                        archiveFeedback = null
                        status = null
                        named = next
                        mode = UnifiedConversationMode.NamedOrdinary
                    }
                },
                onDelete = { removed ->
                    if (named?.info?.id == removed.id) {
                        visibilityVersion++
                        named = null
                        mode = UnifiedConversationMode.Ordinary
                    }
                },
                onDismiss = { showNamed = false },
            )
        }
    }
    if (showMemory && mode != UnifiedConversationMode.Temporary) {
        RoleMemoryDialog(
            openedMemory,
            onOpen = { opened ->
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) memory = opened
                else opened.close()
            },
            onLock = {
                if (mode == UnifiedConversationMode.NamedOrdinary) {
                    showMemory = false
                    switchMode(UnifiedConversationMode.Ordinary)
                } else {
                    memory?.close()
                    memory = null
                }
            },
            onDismiss = { showMemory = false },
        )
    }
    if (importArchive && openedArchive != null) {
        ConversationImportDialog(conversations, openedArchive.name, openedArchive.history) { importArchive = false }
    }
    if (viewVersions) archiveView?.let { ImportedConversationDialog(it, { viewVersions = false }, "档案中的回复版本") }
    openedPrompt?.let { opened ->
        ReplyPromptDialog(opened, exportPrompt, reveal = { record ->
            withContext(Dispatchers.IO) {
                check(accountScope == null || ChatGptSubscription.chatScope(context) == accountScope)
                journal?.reveal(record) ?: record
            }
        }) { openedPrompt = null }
    }
    if (showContinuity) ChatContinuityDialog(continuity, onClose = { showContinuity = false },
        exactSource = mode != UnifiedConversationMode.Temporary && official?.profile in setOf(PersonaProfile.D1, PersonaProfile.Published)) { edited ->
        scopedTraceState = edited.traceState
        if (useD1Preferences) {
            d1Continuity = edited.copy(traceState = false)
            contextPrefs.edit().putBoolean("d1-context", edited.enabled).putInt("d1-rounds", edited.rounds)
                .putInt("d1-tokens", edited.inputTokens).putBoolean("d1-summary", edited.earlierSummary).apply()
            if (official?.profile == PersonaProfile.Legacy) {
                previousContinuity = previousContinuity.copy(examples = edited.examples,
                    condensedRole = edited.condensedRole, legacyRoleProjection = edited.legacyRoleProjection)
                contextPrefs.edit().putBoolean("examples", edited.examples).putBoolean("condensedRole", edited.condensedRole)
                    .putBoolean("legacyRoleProjection", edited.legacyRoleProjection).apply()
            }
        } else {
            previousContinuity = edited.copy(traceState = false)
            contextPrefs.edit().putBoolean("enabled", edited.enabled).putInt("rounds", edited.rounds)
            .putInt("tokens", edited.inputTokens).putBoolean("examples", edited.examples)
            .putBoolean("condensedRole", edited.condensedRole).putBoolean("earlierSummary", edited.earlierSummary)
            .putBoolean("legacyRoleProjection", edited.legacyRoleProjection).apply()
        }
        showContinuity = false
    }
    if (showPromptRetention) {
        AlertDialog(
            onDismissRequest = { showPromptRetention = false },
            title = { Text("当前会话的提示词留存") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mode == UnifiedConversationMode.Temporary) {
                        Text("临时聊天快照只在当前页面的内存中保留，离开或切到后台清除，不写入数据库。")
                        Row { Switch(checked = captureEphemeral, onCheckedChange = { enabled ->
                            captureEphemeral = enabled
                            if (!enabled) { promptMemory.clear(); latestWire = null; openedPrompt = null }
                        }); Text("采集本页临时快照") }
                    } else {
                        Text(if (savePrompts) "本机正在保存脱敏的请求快照。" else "后续快照仅保留在本页内存。")
                        Text(if (journal != null) "此账户的快照默认留存，不自动清理。可手动删除当前会话的记录。"
                            else "旧档案内至多 12 条或 32 KiB，保留 7 天。重新打开档案后须重新选择。")
                        if (journal != null || encryptedHistory != null) TextButton(onClick = {
                            showPromptRetention = false
                            if (savePrompts) updateSnapshotPreference(false) else consentPromptSaving = true
                        }) { Text(if (savePrompts) "停止保存新记录" else "启用本机保存") }
                    }
                    if (mode == UnifiedConversationMode.Temporary || journal != null) {
                        Row { Switch(checked = captureBody, onCheckedChange = { enabled ->
                            captureBody = enabled
                            if (journal != null) contextPrefs.edit().putBoolean("captureSnapshotText:$accountScope", enabled).apply()
                        }); Text("采集新请求的脱敏正文") }
                        Text("正文默认隐藏。启用后才采集，保存时加密，复制和导出始终省略。")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showPromptRetention = false }) { Text("关闭") } },
            dismissButton = { TextButton(onClick = { showPromptRetention = false; clearPrompts = true }) { Text("清除已有记录") } },
        )
    }
    if (consentPromptSaving && (journal != null || encryptedHistory != null)) {
        AlertDialog(
            onDismissRequest = { consentPromptSaving = false },
            title = { Text("在本会话保存提示词快照？") },
            text = { Text(if (journal != null) "将保存后续脱敏请求与状态，直至手动清除。"
                else "将保存接下来成功回复的脱敏记录，最多 12 条，保留 7 天。") },
            confirmButton = { TextButton(onClick = { updateSnapshotPreference(true); consentPromptSaving = false }) { Text("确认保存") } },
            dismissButton = { TextButton(onClick = { consentPromptSaving = false }) { Text("取消") } },
        )
    }
    if (clearPrompts) {
        AlertDialog(
            onDismissRequest = { clearPrompts = false },
            title = { Text("清除本会话的提示词记录？") },
            text = { Text("回复内容和已选择的版本会保留。") },
            confirmButton = { TextButton(onClick = {
                clearPrompts = false
                promptMemory.clear()
                latestWire = null
                openedPrompt = null
                val history = encryptedHistory
                if (history != null || journal != null) {
                    val epoch = visibilityVersion
                    busy = true
                    scope.launch {
                        try {
                            val updated = withContext(Dispatchers.IO) {
                                journal?.clear()
                                history?.let {
                                    checkNotNull(it.clearPromptSnapshots())
                                    conversations.loadHistory(ConversationHistorySource.UnlockedArchive(it))
                                }
                            }
                            if (visibilityVersion == epoch) archiveView = updated
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (visibilityVersion == epoch) status = "未能清除加密记录，请重试。"
                        } finally {
                            busy = false
                        }
                    }
                }
            }) { Text("确认清除") } },
            dismissButton = { TextButton(onClick = { clearPrompts = false }) { Text("取消") } },
        )
    }
    fun openRoomPage(cursors: List<Long?>) {
        val requestedVersion = visibilityVersion
        busy = true
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    MessageRepository(BetalockerDatabase.get(context).dao()).legacyHistoryPage(cursors.last())
                }
                if (visibilityVersion == requestedVersion && mode == UnifiedConversationMode.Ordinary) {
                    roomHistory = loaded.history
                    roomCursors = cursors
                    olderRoomCursor = loaded.olderBefore
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "无法读取本机历史。"
            } finally {
                busy = false
            }
        }
    }
    if (confirmRoomHistory && mode == UnifiedConversationMode.Ordinary) {
        AlertDialog(
            onDismissRequest = { confirmRoomHistory = false },
            title = { Text("显示这台设备的旧聊天？") },
            text = { Text("旧记录无法按模型账号区分。请只在你有权查看时打开。可分页只读查看，内容留在本机。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRoomHistory = false
                    openRoomPage(listOf(null))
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
                                journal?.clear()
                                if (deleting) {
                                    openedArchive.history.delete()
                                    null
                                } else {
                                    openedArchive.history.clear()
                                    conversations.loadHistory(ConversationHistorySource.UnlockedArchive(openedArchive.history))
                                }
                            }
                            if (archive == openedArchive) {
                                promptMemory.clear()
                                latestWire = null
                                openedPrompt = null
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

    val showingOldHistory = mode == UnifiedConversationMode.Ordinary && roomHistory != null
    val lines = visibleUnifiedChatLines(mode, if (showingOldHistory) emptyList() else pageRows, roomHistory, archiveView)
    val feedbackTarget = archiveFeedback
    if (feedbackTarget != null && encryptedHistory != null) {
        ExpressionFeedbackDialog(feedbackTarget.turn, null, feedbackTarget.editor, onClose = {
            archiveFeedback = null
            scope.launch {
                try {
                    val snapshot = withContext(Dispatchers.IO) {
                        conversations.loadHistory(ConversationHistorySource.UnlockedArchive(encryptedHistory))
                    }
                    if ((archive?.history ?: named?.history) === encryptedHistory) archiveView = snapshot
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if ((archive?.history ?: named?.history) === encryptedHistory) status = "无法刷新会话。"
                }
            }
        })
    }
    fun openReplyPrompt(row: ChatLine, requested: Int? = null) {
        val archiveMessage = archiveView?.messages?.firstOrNull { it.id == row.id }
        val version = requested ?: archiveMessage?.promptVersion ?: row.versions().selected
        val title = if (version == 0) "原回复 · 提示词" else "候选 $version · 提示词"
        if (showingOldHistory) {
            openedPrompt = OpenReplyPrompt(title, null)
            return
        }
        val history = encryptedHistory
        val messageId = if (history != null) row.promptMessageId else row.id
        val key = messageId?.let { ReplyPromptKey(promptScope, it, version) }
        val local = key?.let { promptMemory.get(it) }
        if (local != null || (history == null && journal == null) || messageId == null) {
            openedPrompt = OpenReplyPrompt(title, local)
            return
        }
        val epoch = visibilityVersion
        busy = true
        scope.launch {
            try {
                val record = withContext(Dispatchers.IO) {
                    check(accountScope == null || ChatGptSubscription.chatScope(context) == accountScope)
                    journal?.forReply(messageId, version) ?: history?.promptSnapshot(messageId, version) {
                        it.contextOwner == accountScope
                    }
                }
                if (visibilityVersion == epoch) openedPrompt = OpenReplyPrompt(title, record)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (visibilityVersion == epoch) status = "无法读取本次记录。"
            } finally {
                busy = false
            }
        }
    }
    val sheet = replySheet
    if (sheet != null) {
        fun changeVersion(index: Int?, publicPrompt: String = "") {
            if (busy || (index == null && (availability != null || !roleAvailable))) return
            val selectedMode = mode
            val epoch = visibilityVersion
            val selectedContinuity = continuity
            val priorCandidateTurns = if (encryptedHistory == null && selectedContinuity.enabled) {
                val selectedIndex = pageRows.indexOfFirst { it.id == sheet.row.id }
                if (selectedIndex > 0) DialogueContextBuilder.turns(pageRows.take(selectedIndex - 1), DialogueOlderContextTurns)
                else emptyList()
            } else emptyList()
            busy = true
            replyError = null
            val replyId = sheet.row.promptMessageId?.let { UUID.fromString(it) } ?: UUID.randomUUID()
            val journalId = if (encryptedHistory == null) sheet.row.id else replyId.toString()
            val persistJournal = savePrompts && journal != null
            val capture = if (index == null) {
                journal?.takeIf { persistJournal }?.capture(journalId, sheet.versions.alternatives.size + 1, captureBody)
                    ?: PromptRequestCapture(capturePrivateText = captureBody)
                        .takeIf { selectedMode != UnifiedConversationMode.Temporary || captureEphemeral }
            } else null
            val persist = savePrompts && journal == null
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val endpoint = ChatGptSubscription.dialogueEndpoint(context, model, effort, capture = capture, expectedScope = accountScope) {
                            check(withContext(Dispatchers.Main.immediate) { visibilityVersion == epoch && mode == selectedMode })
                        }
                        val target = sheet.archiveTarget
                        if (encryptedHistory != null && target != null) {
                            var messageId: String? = null
                            if (index == null) {
                                val generated = send.generateArchiveCandidate(encryptedHistory, target, publicPrompt, endpoint, capture.takeIf { persist }, replyId, selectedContinuity)
                                when (generated) {
                                    is UnifiedChatResult.Rejected -> return@withContext ReplyUpdate(error = generated.message)
                                    is UnifiedChatResult.Sent -> {
                                        messageId = generated.reply.messageId
                                        capture?.snapshot?.let { if (persistJournal) journal?.attach(it) }
                                    }
                                }
                            } else if (!send.chooseArchiveVersion(encryptedHistory, target, index)) {
                                return@withContext ReplyUpdate(error = "档案已有更新，请重新打开版本。")
                            }
                            return@withContext ReplyUpdate(
                                archived = conversations.loadHistory(ConversationHistorySource.UnlockedArchive(encryptedHistory)),
                                promptMessageId = messageId,
                                promptVersion = if (index == null) sheet.versions.alternatives.size + 1 else null,
                            )
                        }
                        val repository = if (selectedMode == UnifiedConversationMode.Ordinary) {
                            MessageRepository(BetalockerDatabase.get(context).dao())
                        } else null
                        if (repository != null && !repository.hasReply(sheet.row.id, sheet.row.replyVersions)) {
                            return@withContext ReplyUpdate(error = "本机记录已有更新，请重新打开版本。")
                        }
                        val candidate = if (index == null) {
                            send.generateCandidate(sheet.question, endpoint, useWorkingCopy = selectedMode != UnifiedConversationMode.Temporary,
                                continuity = selectedContinuity, priorTurns = priorCandidateTurns)
                        } else null
                        if (candidate is UnifiedChatResult.Rejected) {
                            return@withContext ReplyUpdate(error = candidate.message)
                        }
                        val generated = (candidate as? UnifiedChatResult.Sent)?.reply
                        val variants = if (index != null) sheet.versions.choosing(index) else {
                            sheet.versions.added(sheet.original.text, ChatReplyVersion(checkNotNull(generated).text, provider, model))
                        } ?: return@withContext ReplyUpdate(error = "没有新的可用版本。")
                        val saved = if (repository != null) BetalockerDatabase.get(context).runInTransaction(java.util.concurrent.Callable {
                            repository.updateReplyVersions(sheet.row.id, sheet.row.replyVersions, variants).also { updated ->
                                if (updated && generated != null && persistJournal) capture?.snapshot?.let { journal?.attach(it) }
                            }
                        }) else true
                        if (!saved) return@withContext ReplyUpdate(error = "保存时记录已有更新，请重试。")
                        ReplyUpdate(
                            variants = variants,
                            promptMessageId = sheet.row.id.takeIf { index == null },
                            promptVersion = variants.alternatives.size.takeIf { index == null },
                        )
                    }
                    if (epoch == visibilityVersion && selectedMode == mode) {
                        replyError = result.error ?: if (capture?.storageFailed == true) "已收到回复，快照状态未能更新。" else null
                        capture?.snapshot?.let { wire ->
                            latestWire = wire
                            val message = result.promptMessageId
                            val version = result.promptVersion
                            if (message != null && version != null) promptMemory.put(ReplyPromptKey(promptScope, message, version), wire)
                        }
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
            sheet, busy, availability == null && roleAvailable, replyError,
            onDismiss = { replySheet = null }, onChoose = { changeVersion(it) },
            onPrompt = { version -> replySheet = null; openReplyPrompt(sheet.row, version) },
            onGenerate = { changeVersion(null, it) },
        )
    }
    key(mode, selectedNamed?.info?.id, showingOldHistory, roomCursors.lastOrNull()) {
        CompanionChatScreen(
            messages = lines,
            busy = busy,
            status = status ?: availability ?: libraryFailure.takeIf { !roleAvailable },
            sendAvailable = availability == null && roleAvailable && ownedReady && !showingOldHistory && (!mode.encrypted || archiveView != null),
            attachmentsAllowed = availability == null && !mode.encrypted && !showingOldHistory,
            feedbackEnabled = mode == UnifiedConversationMode.Ordinary && !showingOldHistory,
            historyOnly = showingOldHistory,
            latestSpokenReplyId = latestSpokenReplyId,
            onReplyVersions = { row ->
                replyError = null
                replySheet = chatReplySheet(row, lines, archiveView)
            },
            onReplyPrompt = { row -> openReplyPrompt(row) },
            onArchiveFeedback = encryptedHistory?.let { selectedHistory ->
                { row ->
                    val selected = chatReplySheet(row, lines, archiveView)
                    val target = selected?.archiveTarget
                    val turn = expressionTurnAt(lines, lines.indexOfFirst { it.id == row.id })
                    if (selected != null && target != null && turn != null) {
                        archiveFeedback = ArchiveFeedbackTarget(
                            turn, ArchiveExpressionEditor(selectedHistory, target, selected.versions.selected, turn.messageId),
                        )
                    }
                }
            },
            toolbar = {
                val scopeLabel = when (mode) {
                    UnifiedConversationMode.Ordinary -> if (showingOldHistory) "设备旧记录" else "设备旧会话"
                    UnifiedConversationMode.NamedOrdinary -> selectedNamed?.info?.title ?: "普通会话"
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
                                DropdownMenuItem(text = { Text("新建或切换普通会话") }, onClick = { showOptions = false; showNamed = true })
                                DropdownMenuItem(text = { Text("本地工具") }, onClick = { showOptions = false; showTools = true })
                                DropdownMenuItem(text = { Text("角色设置") }, onClick = { showOptions = false; showRole = true })
                                DropdownMenuItem(text = { Text("角色版本库") }, enabled = baseForVersionLibrary != null,
                                    onClick = { showOptions = false; showSafeRoles = true })
                                DropdownMenuItem(text = { Text("角色记忆") }, onClick = { showOptions = false; showMemory = true })
                                if (openedMemory != null) DropdownMenuItem(
                                    text = { Text(when {
                                        useMemory -> "停止引用记忆"
                                        mode == UnifiedConversationMode.NamedOrdinary -> "在本档案普通会话间引用已确认记忆"
                                        else -> "引用已确认记忆"
                                    }) },
                                    onClick = { useMemory = !useMemory; showOptions = false },
                                )
                            }
                            if (!showingOldHistory) DropdownMenuItem(
                                text = { Text("会话连续与输入预算") },
                                onClick = { showOptions = false; showContinuity = true },
                            )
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
                            DropdownMenuItem(
                                text = { Text("Persona Lab") },
                                onClick = { showOptions = false; showPersonaLab = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Prompt Lab") },
                                onClick = { showOptions = false; showPromptLab = true },
                            )
                            DropdownMenuItem(text = { Text("切换本地档案") }, onClick = { showOptions = false; showArchives = true })
                            if (mode != UnifiedConversationMode.Ordinary) DropdownMenuItem(
                                text = { Text("返回设备旧会话") }, onClick = { switchMode(UnifiedConversationMode.Ordinary) },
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
                            if (latestWire != null && !showingOldHistory) DropdownMenuItem(
                                text = { Text("最近发送的提示词") },
                                onClick = {
                                    showOptions = false
                                    openedPrompt = OpenReplyPrompt("最近请求 · 提示词", latestWire?.takeIf {
                                        journal != null || it.retainedAt(System.currentTimeMillis())
                                    })
                                },
                            )
                            if (encryptedHistory != null || journal != null || mode == UnifiedConversationMode.Temporary) DropdownMenuItem(
                                text = { Text("提示词留存设置") },
                                onClick = { showOptions = false; showPromptRetention = true },
                            )
                            if (encryptedHistory == null && journal == null && latestWire != null) DropdownMenuItem(
                                text = { Text("清除提示词记录") },
                                onClick = { showOptions = false; clearPrompts = true },
                            )
                        }
                    }
                }
                if (showingOldHistory) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val older = olderRoomCursor
                    TextButton(enabled = !busy && older != null, onClick = { if (older != null) openRoomPage(roomCursors + older) }) {
                        Text("更早")
                    }
                    TextButton(enabled = !busy && roomCursors.size > 1, onClick = { openRoomPage(roomCursors.dropLast(1)) }) {
                        Text("更新")
                    }
                    TextButton(enabled = !busy, onClick = { roomHistory = null }) { Text("关闭历史") }
                }
            },
            onSend = { input, photos ->
                if (availability == null && roleAvailable && ownedReady && !busy && roomHistory == null) {
                    val selectedMode = mode
                    val selectedHistory = encryptedHistory
                    val selectedMemory = openedMemory.takeIf { useMemory && selectedMode != UnifiedConversationMode.Temporary }
                    val allowExpressions = useExpressions
                    val recent = if (continuity.enabled && !selectedMode.encrypted) {
                        DialogueContextBuilder.turns(pageRows, DialogueOlderContextTurns)
                    } else emptyList()
                    val selectedContinuity = continuity
                    val selectedPractice = tools.allowedPractice(studyPractice)
                    studyPractice = null
                    val requestedVersion = visibilityVersion
                    val replyId = UUID.randomUUID()
                    val persistJournal = savePrompts && journal != null
                    val persist = savePrompts && journal == null
                    val capture = journal?.takeIf { persistJournal }?.capture(replyId.toString(), 0, captureBody)
                        ?: PromptRequestCapture(capturePrivateText = captureBody)
                            .takeIf { selectedMode != UnifiedConversationMode.Temporary || captureEphemeral }
                    busy = true
                    status = null
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                val answer = send.send(
                                    selectedMode, input, photos.size, photos.isNotEmpty(), allowExpressions,
                                    selectedMemory, ChatGptSubscription.dialogueEndpoint(context, model, effort, photos, capture, expectedScope = accountScope) {
                                        check(withContext(Dispatchers.Main.immediate) { visibilityVersion == requestedVersion })
                                    },
                                    archive = selectedHistory,
                                    role = if (selectedMode == UnifiedConversationMode.Temporary) DialogueRoleGuidance()
                                    else localRole.guidance(DialoguePolicy.choose(input)),
                                    studyPractice = selectedPractice, approvedRecentTurns = recent,
                                    savePromptFrom = capture.takeIf { persist },
                                    continuity = selectedContinuity, accountScope = accountScope, replyId = replyId,
                                )
                                val newRows = (answer as? UnifiedChatResult.Sent)?.reply?.let { reply ->
                                    if (selectedMode.encrypted) emptyList() else {
                                        val owner = accountScope.takeIf { selectedMode == UnifiedConversationMode.Ordinary }
                                        listOf(
                                            ChatLine("user", reply.userText, at = reply.at, contextOwner = owner),
                                            ChatLine("assistant", reply.text, at = reply.at, id = reply.messageId,
                                                expressionProvider = provider, expressionModel = model, contextOwner = owner),
                                        )
                                    }
                                }.orEmpty()
                                if (newRows.isNotEmpty() && selectedMode == UnifiedConversationMode.Ordinary && accountScope != null) {
                                    val database = BetalockerDatabase.get(context)
                                    database.runInTransaction {
                                        database.dao().insertChatMessages(newRows.map { it.toChatEntity() })
                                        if (persistJournal) capture?.snapshot?.let { journal?.attach(it) }
                                    }
                                }
                                if (answer is UnifiedChatResult.Sent && selectedMode != UnifiedConversationMode.Temporary) {
                                    if (selectedMode.encrypted && persistJournal) capture?.snapshot?.let { journal?.attach(it) }
                                    localRole.recordCompletedTurn(answer.reply.diagnostics.scene)
                                }
                                val updated = if (answer is UnifiedChatResult.Sent && selectedHistory != null) {
                                    conversations.loadHistory(ConversationHistorySource.UnlockedArchive(selectedHistory))
                                } else null
                                Triple(answer, updated, newRows)
                            }
                            if (mode == selectedMode && visibilityVersion == requestedVersion) when (val answer = result.first) {
                                is UnifiedChatResult.Rejected -> {
                                    status = answer.message
                                    capture?.snapshot?.let { latestWire = it }
                                }
                                is UnifiedChatResult.Sent -> {
                                    val reply = answer.reply
                                    if (capture?.storageFailed == true) status = "回复已收到，请求快照的完成状态未能写入。"
                                    capture?.snapshot?.let { wire ->
                                        latestWire = wire
                                        promptMemory.put(ReplyPromptKey(promptScope, reply.messageId, 0), wire)
                                    }
                                    if (selectedMode.encrypted) {
                                        archiveView = result.second
                                        latestSpokenReplyId = visibleUnifiedChatLines(selectedMode, emptyList(), null, result.second)
                                            .lastOrNull()?.id
                                    } else {
                                        val additions = result.third
                                        pageRows = (pageRows + additions).takeLast(DialogueOlderContextTurns * 2)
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
