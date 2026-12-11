package com.roulete.chastity

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private enum class LabFile { Role, Scene, Zip }
private enum class LabPage(val title: String) { Setup("资料与计划"), Run("队列与请求"), Compare("横向对比"), Review("真人盲审") }
private val secureLabDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
internal fun PersonaLabDialog(
    accountScope: String?,
    provider: String,
    linked: Boolean,
    confirmed: Boolean,
    currentModel: String,
    currentEffort: String,
    memorySource: (() -> List<RoleMemoryFact>)? = null,
    expressionSource: (suspend (String) -> List<DialogueStyleHint>)? = null,
    libraryBase: PersonaLibraryBase? = null,
    reviewBudget: (PersonaSelection) -> Int? = { null },
    onOfficialChange: (LabWorkspace) -> Unit = {},
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val coroutine = rememberCoroutineScope()
    val foreground = remember { AtomicBoolean(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var resumed by remember { mutableStateOf(foreground.get()) }
    val liveProgress = remember { MutableStateFlow<LabDispatchStep?>(null) }
    val currentProgress by liveProgress.collectAsState()
    val repo = remember(context, accountScope) { personaLabRepository(context, accountScope) }
    val persona = remember(context) {
        RurikoSkillRouter { path -> context.assets.open(path).bufferedReader().use { it.readText() } }.withReviewedOriginal(true)
    }
    val d1 = remember(context) { D1PersonaAssets { path -> context.assets.open(path).bufferedReader().use { it.readText() } } }
    val assembler = remember(persona) { UnifiedChat(persona) }
    val runner = remember(repo, assembler) { PersonaLabRunner(repo, assembler) }
    var workspace by remember(repo) { mutableStateOf<LabWorkspace?>(null) }
    var notice by remember(repo) { mutableStateOf<String?>(null) }
    var busy by remember(repo) { mutableStateOf(false) }
    var liveJob by remember(repo) { mutableStateOf<Job?>(null) }
    var page by remember { mutableStateOf(LabPage.Setup) }
    var runId by remember(repo) { mutableStateOf<UUID?>(null) }
    var compareRunId by remember(repo) { mutableStateOf<UUID?>(null) }
    val reviewWrites = remember(repo) { Mutex() }
    var roles by remember(repo) { mutableStateOf(emptySet<UUID>()) }
    var scenes by remember(repo) { mutableStateOf(emptySet<String>()) }
    var catalog by remember(accountScope) { mutableStateOf(emptyList<ChatModelChoice>()) }
    var model by remember(currentModel) { mutableStateOf(currentModel.ifBlank { "gpt-synthetic-model" }) }
    var effort by remember(currentEffort) { mutableStateOf(currentEffort) }
    var tokens by remember { mutableStateOf("6000") }
    var options by remember(repo) { mutableStateOf(LabContextOptions(injection = LabInjection.Full)) }
    var cloneSource by remember(repo) { mutableStateOf<UUID?>(null) }
    var collectionId by remember(repo) { mutableStateOf<UUID?>(null) }
    var showCollections by remember(repo) { mutableStateOf(false) }
    var cloneRounds by remember(repo) { mutableStateOf(emptyList<LabFreeRound>()) }
    var showPreferences by remember(repo) { mutableStateOf(false) }
    var selectPreferences by remember(repo) { mutableStateOf(false) }
    var planMode by remember(repo) { mutableStateOf(LabMode.Fixed) }
    var repeats by remember(repo) { mutableIntStateOf(1) }
    var order by remember(repo) { mutableStateOf(LabOrder.RoundFirst) }
    var turnLimit by remember(repo) { mutableIntStateOf(20) }
    var freeInput by remember(repo) { mutableStateOf("") }
    var probeInput by remember(repo) { mutableStateOf("") }
    var retainedRoles by remember(repo) { mutableStateOf(emptyList<LabVersion>()) }
    var retainedScenes by remember(repo) { mutableStateOf(emptyList<LabScene>()) }
    var previews by remember(repo) { mutableStateOf(emptyList<LabRequestPreview>()) }
    var elapsedSeconds by remember(repo) { mutableIntStateOf(0) }
    var importKind by remember { mutableStateOf(LabFile.Role) }
    var editRole by remember { mutableStateOf<LabVersion?>(null) }
    var showVersionLibrary by remember { mutableStateOf(false) }
    var confirm by remember(repo) { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var sendTicket by remember(repo) { mutableStateOf<LabSendTicket?>(null) }
    var inspect by remember(repo) { mutableStateOf<LabAttempt?>(null) }
    val active = workspace?.runs?.firstOrNull { it.id == runId }

    fun presentDraft(draft: LabPlanDraft) {
        retainedRoles = draft.roles; retainedScenes = draft.scenes
        cloneSource = draft.source
        collectionId = draft.collectionId
        cloneRounds = draft.clonedRounds
        roles = draft.roles.map(LabVersion::id).toSet(); scenes = draft.scenes.map(LabScene::id).toSet()
        model = draft.settings.model; effort = draft.settings.effort; tokens = draft.settings.tokens.toString()
        options = draft.settings.context ?: LabContextOptions(legacyExamples = draft.settings.examples)
        planMode = draft.mode; repeats = draft.repeats; order = draft.order; turnLimit = draft.turnLimit; freeInput = draft.freeInput
    }
    val roleChoices = (workspace?.versions.orEmpty() + retainedRoles).distinctBy(LabVersion::id)
    val collection = workspace?.collections?.firstOrNull { it.id == collectionId }
    val sceneChoices = collection?.scenes ?: (retainedScenes + workspace?.scenes.orEmpty()).distinctBy(LabScene::id)
    fun settingsDraft() = LabSettings(model, effort, tokens.toIntOrNull() ?: 0, options.legacyExamples, options)
    fun activeDraft(): LabPlanDraft {
        val chosen = (retainedRoles.map(LabVersion::id) + roleChoices.map(LabVersion::id)).distinct()
            .mapNotNull { id -> roleChoices.firstOrNull { it.id == id && id in roles } }
        val remapped = if (planMode == LabMode.Free && chosen.size == retainedRoles.size && cloneRounds.isNotEmpty()) {
            val swaps = retainedRoles.map(LabVersion::id).zip(chosen.map(LabVersion::id)).toMap()
            cloneRounds.map { round -> round.copy(roles = round.roles.map { swaps[it] ?: it }.toSet()) }
        } else cloneRounds.takeIf { planMode == LabMode.Free }.orEmpty()
        return LabPlanDraft(chosen, sceneChoices.filter { it.id in scenes }, settingsDraft(), planMode,
            if (planMode == LabMode.Fixed) repeats else 1, order, turnLimit, freeInput, cloneSource, remapped, collectionId)
    }
    fun probe() = probeInput.takeIf(String::isNotBlank) ?: freeInput.takeIf(String::isNotBlank)
        ?: sceneChoices.firstOrNull { it.id in scenes }?.turns?.firstOrNull() ?: "你好，今天想聊些什么？"

    LaunchedEffect(liveJob) {
        elapsedSeconds = 0
        while (liveJob != null) { delay(1000); elapsedSeconds++ }
    }

    DisposableEffect(lifecycle, foreground) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { foreground.set(true); resumed = true }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    foreground.set(false)
                    resumed = false
                    liveJob?.cancel()
                    confirm = null
                    inspect = null
                    previews = emptyList()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { foreground.set(false); liveJob?.cancel(); lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(repo) {
        try {
            workspace = withContext(Dispatchers.IO) {
                val current = repo.recover()
                if (libraryBase != null) repo.installCatalog(libraryBase.seeds)
                else if (!d1.present()) current else try { repo.installD1(d1.versions()) }
                catch (invalid: PersonaConfigurationException) {
                    withContext(Dispatchers.Main) { notice = invalid.asset }
                    current
                }
            }
            runId = workspace?.runs?.lastOrNull()?.id
            workspace?.draft?.let(::presentDraft)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { notice = "无法解锁本机实验仓储。原记录仍保留。" }
    }

    fun operation(action: suspend () -> LabWorkspace) {
        if (busy) return
        busy = true
        notice = null
        coroutine.launch {
            try { workspace = withContext(Dispatchers.IO) { action() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { notice = failure.message?.take(160) ?: "操作未完成。" }
            finally { busy = false }
        }
    }

    val imports = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) operation {
            val imported = loadExperimentDocument(context, uri, importKind)
            repo.applyImport(imported)
        }
    }
    val preferenceImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) operation {
            check(accountScope == null || ChatGptSubscription.chatScope(context) == accountScope)
            val file = File.createTempFile("preference-import-", ".zip", context.cacheDir)
            try {
                val bytes = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readLabBytes(2 * 1024 * 1024) }
                file.writeBytes(bytes)
                repo.importPreferences(readPreferenceArchive(file))
            } finally { file.delete() }
        }
    }
    val exportText = rememberReviewedDocumentExport(context) { saved -> notice = if (saved) "文件已导出。" else "无法导出文件。" }
    var pendingZip by remember { mutableStateOf<LabExportPacket?>(null) }
    var exportRun by remember(repo) { mutableStateOf<Pair<LabExperiment, LabExportMode>?>(null) }
    val exportZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val report = pendingZip
        pendingZip = null
        if (uri != null && report != null) operation {
            check(accountScope == null || ChatGptSubscription.chatScope(context) == accountScope)
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use(report::writeZip)
            repo.read()
        }
    }

    val mayReadCatalog = provider == "chatgpt" && linked && confirmed && accountScope != null
    fun modelAllowed(settings: LabSettings): Boolean = (
        settings.model == currentModel && settings.effort == currentEffort ||
            catalog.any { it.id == settings.model && (settings.effort.isBlank() || settings.effort in it.efforts) }
        )

    fun refreshCatalog() = operation {
        check(mayReadCatalog && ChatGptSubscription.chatScope(context) == accountScope) { "请先确认原实验账户的订阅授权。" }
        val offered = ChatGptSubscription.models(context)
        check(ChatGptSubscription.chatScope(context) == accountScope) { "原实验账户已改变。" }
        withContext(Dispatchers.Main) { catalog = offered; notice = "模型菜单已更新。" }
        repo.read()
    }

    fun localGate(settings: LabSettings, inUse: Boolean): LabDispatchStep? = labDispatchGate(
        resumed, provider, linked, accountScope != null, confirmed, modelAllowed(settings), inUse,
    )

    fun showDraftPreviews(allD1: Boolean) {
        val candidates = if (allD1) libraryBase?.seeds.orEmpty().filter { it.exactSource }.mapNotNull { seed -> roleChoices.firstOrNull { it.id == seed.id } }
            else roleChoices.filter { it.id in roles }
        if (candidates.isEmpty() || allD1 && candidates.size != 3) { notice = "请先选择角色或打开包含三版 D1 的私有 APK。"; return }
        val settings = runCatching(::settingsDraft).getOrElse { notice = "请检查模型、推理和预算。"; return }
        val input = probe()
        operation {
            val result = candidates.map { previewPrompt(assembler, input, emptyList(), it.seal(), settings) }
            withContext(Dispatchers.Main) { previews = result }
            repo.read()
        }
    }
    fun showSlotPreview(run: LabExperiment, slot: LabSlot) = operation {
        val shot = runner.preview(run, slot)
        val state = repo.notePreview(run.id, slot, shot.revision)
        withContext(Dispatchers.Main) { previews = listOf(shot) }
        state
    }

    fun beginSend(run: LabExperiment, slot: LabSlot, retry: Boolean) {
        val blocked = localGate(run.settingsFor(slot), busy)
        if (blocked != null) {
            if (busy) notice = blocked.message
            else operation { repo.noteDispatch(run.id, blocked) }
            return
        }
        operation {
            val ticket = try { repo.requestConfirmation(run.id, slot, retry, run.previews[slot]) }
            catch (rejection: LabDispatchRejected) { return@operation repo.noteDispatch(run.id, rejection.step) }
            withContext(Dispatchers.Main) { sendTicket = ticket }
            repo.read()
        }
    }

    fun dismissSend(ticket: LabSendTicket) {
        sendTicket = null
        operation { repo.noteDispatch(ticket.runId, LabDispatchStep.ConfirmationCancelled, ticket) }
    }

    fun send(ticket: LabSendTicket) {
        val selected = active?.takeIf { it.id == ticket.runId }
        val blocked = if (selected == null) LabDispatchStep.QueueChanged else localGate(selected.settingsFor(ticket.slot), busy)
        if (blocked != null || selected == null) {
            sendTicket = null
            val reason = blocked ?: LabDispatchStep.QueueChanged
            if (busy) notice = reason.message
            else operation { repo.noteDispatch(ticket.runId, reason, ticket) }
            return
        }
        val allowedModel = modelAllowed(selected.settingsFor(ticket.slot))
        fun runtimeGate(): LabDispatchStep? {
            if (!foreground.get()) return LabDispatchStep.ForegroundRequired
            val signedIn = ChatGptSubscription.isLinked(context)
            return labDispatchGate(true, provider, signedIn, signedIn && ChatGptSubscription.chatScope(context) == accountScope,
                ChatGptSubscription.confirmed(context), allowedModel, false)
        }
        sendTicket = null
        busy = true
        notice = null
        liveProgress.value = LabDispatchStep.Preparing
        liveJob = coroutine.launch(start = CoroutineStart.LAZY) {
            try {
                workspace = withContext(Dispatchers.IO) {
                    runner.sendOne(ticket, ::runtimeGate, { liveProgress.value = it }) { locked, capture ->
                        val requireRuntime = { runtimeGate()?.let { throw LabDispatchRejected(it) } }
                        ChatGptSubscription.dialogueEndpoint(context, locked.model, locked.effort, capture = capture,
                            expectedScope = accountScope, maySend = { requireRuntime(); true },
                            onAuthorizationUnavailable = { throw LabDispatchRejected(LabDispatchStep.AuthorizationUnavailable) }) { requireRuntime() }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (rejection: LabDispatchRejected) { notice = rejection.step.message }
            catch (_: Exception) { notice = LabDispatchStep.StorageFailure.message }
            finally {
                withContext(NonCancellable) {
                    val updated = withContext(Dispatchers.IO) { runCatching { repo.recover() }.getOrNull() }
                    if (updated != null) workspace = updated
                }
                busy = false
                liveJob = null
                liveProgress.value = null
            }
        }
        liveJob?.start()
    }

    confirm?.let { (message, go) ->
        AlertDialog(onDismissRequest = { confirm = null }, properties = secureLabDialog, title = { Text("确认实验操作") },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { confirm = null; go() }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
        return
    }
    exportRun?.let { (run, initialMode) ->
        val baseline = workspace?.runs?.firstOrNull { it.id != run.id && it.id == (compareRunId ?: run.contrast?.source) }
        LabExportDialog(run, initialMode, baseline, close = { exportRun = null }) { packet ->
            exportRun = null
            pendingZip = packet
            exportZip.launch("persona-lab-v24-${run.id.toString().take(8)}.zip")
        }
        return
    }
    if (showCollections) {
        LabScenarioLibraryDialog(workspace?.collections.orEmpty(), sceneChoices.filter { it.id in scenes }, busy, notice,
            save = { parent, label, kind, chosen -> operation { repo.saveCollection(parent, label, kind, chosen) } },
            use = { picked ->
                collectionId = picked.id
                planMode = LabMode.Fixed
                retainedScenes = picked.scenes
                scenes = picked.scenes.map(LabScene::id).toSet()
                turnLimit = 20
                if (picked.kind == LabCollectionKind.Holdout) {
                    repeats = 1
                    cloneSource = null
                }
                showCollections = false
            },
            close = { showCollections = false })
        return
    }
    if (showPreferences) {
        val pool = workspace?.preferences ?: PreferenceArchive()
        LabPreferenceDialog(pool, options.preferenceExamples, selectPreferences, busy, notice,
            import = { preferenceImport.launch(arrayOf("*/*")) },
            remove = { id -> operation { repo.removePreference(id) } },
            select = { picked ->
                options = options.copy(preferenceExamples = picked, approvedExamples = picked.isNotEmpty(),
                    injection = options.injection ?: LabInjection.Full)
                showPreferences = false
            },
            onClose = { showPreferences = false })
        return
    }
    if (showVersionLibrary && libraryBase != null) {
        PersonaVersionLibraryDialog(repo, libraryBase, { SafeRolePack(markdown = persona.required().toMap()) },
            persona::resolveLegacyDraft, reviewBudget, { accountScope == null || ChatGptSubscription.chatScope(context) == accountScope },
            onChange = { workspace = it; onOfficialChange(it) }, onClose = { showVersionLibrary = false })
        return
    }
    if (previews.isNotEmpty()) {
        LabPreviewDialog(previews, onClose = { previews = emptyList() }, onExport = exportText)
        return
    }
    editRole?.let { version ->
        LabRoleEditor(version, onClose = { editRole = null }, onlyDraft = { label, pack ->
            val temporary = LabVersion(UUID.randomUUID(), label, pack, archived = false, at = System.currentTimeMillis(),
                origin = if (version.origin == PersonaOrigin.Ablation) PersonaOrigin.Ablation else PersonaOrigin.Draft, parent = version.id.takeIf { id -> workspace?.versions.orEmpty().any { it.id == id } }).seal()
            retainedRoles = retainedRoles.filterNot { it.id == version.id } + temporary
            roles = roles - version.id + temporary.id
            editRole = null
            notice = "草稿角色已更新。可保存实验草稿或另存实验角色。"
        }, export = { pack ->
            exportText(ReviewedDocument(ReviewedDocumentType.Json, "persona-role.json", pack.packageJson().toString(2)))
        }) { label, pack ->
            editRole = null
            operation {
                repo.saveVersion(version.id.takeIf { id -> repo.read().versions.any { it.id == id } }, label, pack, "",
                    ablation = version.origin == PersonaOrigin.Ablation)
            }
        }
        return
    }
    inspect?.let { attempt ->
        val comparable = active?.attempts?.firstOrNull { it.id != attempt.id && it.slot.scene == attempt.slot.scene &&
            it.slot.turn == attempt.slot.turn && it.slot.repeat == attempt.slot.repeat && it.slot.role != attempt.slot.role && it.request != null }
        LabAttemptDialog(attempt, comparable, exportText) { inspect = null }
        return
    }

    AlertDialog(onDismissRequest = { val ticket = sendTicket; if (ticket != null) dismissSend(ticket) else if (!busy) onClose() }, properties = secureLabDialog, title = { Text("Persona Lab V2.4") },
        text = {
            val scroll = key(page) { rememberScrollState() }
            Column(Modifier.heightIn(max = 540.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    LabPage.entries.forEach { tab -> FilterChip(page == tab, { page = tab }, { Text(tab.title) }, enabled = sendTicket == null && !busy) }
                }
                notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) Text(if (liveJob != null) "本轮处理中 · ${elapsedSeconds} 秒" else "正在处理…")
                if (page == LabPage.Compare) {
                    (currentProgress ?: active?.dispatch?.step)?.let { Text(it.message) }
                    active?.dispatch?.detail?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                sendTicket?.let { ticket -> active?.takeIf { it.id == ticket.runId }?.let { run ->
                    Text("待确认 ${run.persona(ticket.slot).label} · ${ticket.slot.scene} 第 ${ticket.slot.turn + 1} 轮 · 第 ${ticket.slot.repeat + 1} 次" +
                        if (ticket.slot.generation > 0) " · 再生成 ${ticket.slot.generation}" else "")
                    Text(if (ticket.retry) "上次可能已由服务端处理，明确重试可能再次占用额度。" else "点底部确认才会用当前授权的模型发送这一轮，可能占用额度。")
                } }
                val data = workspace
                if (data != null) when (page) {
                    LabPage.Setup -> {
                        Text("可编辑草稿 · 角色、输入与上下文都会在锁定时复制到实验。")
                        TextButton(enabled = !busy, onClick = { showCollections = true }) { Text("场景集合版本库") }
                        if (collection != null) {
                            Text("${collection.kind.label} · ${collection.label} · ${collection.revisionHash.take(12)}")
                            TextButton(enabled = !busy, onClick = { collectionId = null; scenes = emptySet(); retainedScenes = emptyList() }) {
                                Text("取消选用集合")
                            }
                        }
                        val source = data.runs.firstOrNull { it.id == cloneSource }
                        if (source != null) {
                            val report = runCatching { contrastLab(source, activeDraft()) }.getOrNull()
                            Text("源实验 ${source.id.toString().take(8)} · ${report?.label ?: "先检查草稿配置"}")
                            Text("此标签只比较锁定配置；回复差异仍需重复实验和真人判断。")
                            TextButton(enabled = !busy, onClick = { presentDraft(source.comparisonDraft()) }) { Text("重置为源配置") }
                            TextButton(enabled = !busy, onClick = { cloneSource = null; cloneRounds = emptyList() }) { Text("解除对照关联与复制轮次") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            LabMode.entries.forEach { mode -> FilterChip(mode == planMode, { planMode = mode }, { Text(mode.label) }, enabled = !busy && (collection == null || mode == LabMode.Fixed)) }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            listOf(LabFile.Role to "角色 JSON", LabFile.Scene to "场景 JSON/JSONL", LabFile.Zip to "实验 ZIP").forEach { (kind, label) ->
                                TextButton(enabled = !busy, onClick = {
                                    importKind = kind
                                    imports.launch(arrayOf("*/*"))
                                }) { Text(label) }
                            }
                        }
                        TextButton(enabled = !busy && libraryBase != null, onClick = { showVersionLibrary = true }) { Text("角色版本库") }
                        TextButton(enabled = !busy, onClick = {
                            try { editRole = LabVersion(UUID.randomUUID(), "新角色", SafeRolePack(markdown = persona.required().toMap())) }
                            catch (_: Exception) { notice = "无法读取内置安全角色模板。" }
                        }) { Text("从安全模板创建") }
                        if (data.versions.any(LabVersion::archived)) Text("A1 / B1 / C1 已归档，原冻结计划与记录仍可打开。")
                        roleChoices.filter { !it.archived || it.id in roles }.forEach { item ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(item.id in roles, { roles = if (item.id in roles) roles - item.id else roles + item.id }, { Text(item.label + if (item.archived) "（归档）" else "") }, enabled = !busy)
                                TextButton(enabled = !busy && !item.archived && item.pack.markdown != null, onClick = { editRole = item }) { Text("查看／另存") }
                            }
                        }
                        if (roles.size >= 2) {
                            val chosen = roleChoices.filter { it.id in roles }.take(2)
                            if (chosen.size == 2) LabVersionDiff(chosen[0], chosen[1])
                        }
                        if (planMode == LabMode.Fixed) {
                            TextButton(enabled = !busy && sceneChoices.isNotEmpty(), onClick = { scenes = sceneChoices.map(LabScene::id).toSet() }) { Text("选择全部场景") }
                            sceneChoices.forEach { item ->
                                FilterChip(item.id in scenes, { scenes = if (item.id in scenes) scenes - item.id else scenes + item.id },
                                    { Text("${item.id} · ${item.label} · ${item.turns.size} 轮") }, enabled = !busy)
                            }
                            Text("每场景轮数")
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                (listOf(1, 2, 4, 20) + turnLimit).distinct().sorted().forEach { count -> FilterChip(count == turnLimit,
                                    { turnLimit = count }, { Text(if (count == 20) "全部" else "$count 轮") }, enabled = !busy) }
                            }
                            Text("各角色与场景独立重复")
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                (1..5).forEach { count -> FilterChip(count == repeats, { repeats = count }, { Text("$count") }, enabled = !busy) }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                LabOrder.entries.forEach { style -> FilterChip(style == order, { order = style }, { Text(style.label) }, enabled = !busy) }
                            }
                        } else if (cloneRounds.isNotEmpty()) Text("已复制 ${cloneRounds.size} 个自由输入轮及各自的请求覆盖。")
                        else OutlinedTextField(freeInput, { if (it.length <= DialogueV2InputLimit) freeInput = it },
                            label = { Text("自由输入（也可锁定后再填写）") }, enabled = !busy)
                        TextButton(enabled = mayReadCatalog && !busy && resumed, onClick = ::refreshCatalog) { Text("读取当前授权账户的模型菜单") }
                        Text("锁定模型 $model · 推理 ${effort.ifBlank { "默认" }}")
                        val priorConfigs = data.runs.flatMap { run -> listOf(run.settings) + run.freeRounds.mapNotNull { it.overrides } }
                            .distinctBy { it.model to it.effort }
                        if (priorConfigs.isNotEmpty()) {
                            Text("本机历史模型与推理 · 正式发送仍按当前账户校验")
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                priorConfigs.forEach { prior -> FilterChip(model == prior.model && effort == prior.effort, {
                                    model = prior.model; effort = prior.effort
                                }, { Text("${prior.model} · ${prior.effort.ifBlank { "默认" }}") }, enabled = !busy) }
                            }
                        }
                        if (catalog.isNotEmpty()) {
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                catalog.forEach { option -> FilterChip(model == option.id, { model = option.id; effort = "" }, { Text(option.label) }) }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                (listOf("") + catalog.firstOrNull { it.id == model }?.efforts.orEmpty()).distinct().forEach { level ->
                                    FilterChip(effort == level, { effort = level }, { Text(level.ifBlank { "默认" }) })
                                }
                            }
                        }
                        Text("新计划输入上限 · 估算 tokens")
                        Text("此处只修改草稿；已锁定计划不会改变。")
                        (DialogueInputPresets + 16000).distinct().sorted().chunked(3).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { value -> FilterChip(tokens == value.toString(), { tokens = value.toString() }, { Text(value.toString()) }, enabled = !busy) }
                            }
                        }
                        val validBudget = tokens.toIntOrNull() in 2000..32000
                        OutlinedTextField(tokens, { if (it.length <= 5 && it.all(Char::isDigit)) tokens = it },
                            label = { Text("自定义输入上限") }, singleLine = true, isError = !validBudget,
                            enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            supportingText = { Text(if (validBudget) "允许 2,000–32,000" else "请输入 2,000–32,000 之间的整数") })
                        LabContextControls(options, busy, memorySource != null, expressionSource != null,
                            onMemorySnapshot = {
                                val source = memorySource
                                if (source != null) operation {
                                    val facts = source().distinct().take(2)
                                    withContext(Dispatchers.Main) { options = options.copy(memoryFacts = facts, memory = facts.isNotEmpty()) }
                                    repo.read()
                                }
                            }, onExpressionSnapshot = {
                                val source = expressionSource
                                val input = probe()
                                if (source != null && LabText.accepts(input) && DialogueTextBoundary.acceptsUserText(input)) operation {
                                    val hints = source(input).distinct().take(3)
                                    withContext(Dispatchers.Main) { options = options.copy(expressionHints = hints, expressions = hints.isNotEmpty()) }
                                    repo.read()
                                }
                            }, onChange = { options = it }, onChoosePreferences = { selectPreferences = true; showPreferences = true })
                        OutlinedTextField(probeInput, { if (it.length <= DialogueV2InputLimit) probeInput = it }, enabled = !busy,
                            label = { Text("离线预览消息（可选）") })
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(enabled = !busy, onClick = { showDraftPreviews(false) }) { Text("预览所选角色") }
                            TextButton(enabled = !busy, onClick = { showDraftPreviews(true) }) { Text("预览三版 D1") }
                            TextButton(enabled = !busy, onClick = {
                                runCatching(::activeDraft).onSuccess { draft -> operation { repo.saveDraft(draft) } }
                                    .onFailure { notice = "请检查草稿的模型、预算和输入。" }
                            }) { Text("保存草稿") }
                        }
                        val planned = if (planMode == LabMode.Fixed) roles.size * repeats * sceneChoices.filter { it.id in scenes }.sumOf { minOf(it.turns.size, turnLimit) }
                            else if (cloneRounds.isNotEmpty()) cloneRounds.sumOf { it.roles.size }
                            else if (freeInput.isBlank()) 0 else roles.size
                        Text("已计划 $planned 次请求。角色 ${roles.size} 个 · ${if (planMode == LabMode.Fixed) "场景 ${scenes.size} 个、重复 $repeats 次" else "自由输入"}。每次发送都需重新确认。")
                        TextButton(enabled = !busy, onClick = {
                            if (!validBudget) { notice = "预算无效：请输入 2,000–32,000。"; return@TextButton }
                            val locked = runCatching {
                                activeDraft().let { draft -> draft.copy(roles = draft.roles.map(LabVersion::seal)) }
                            }.getOrElse {
                                notice = it.message ?: "模型、预算或草稿输入无效。"
                                return@TextButton
                            }
                            if (locked.roles.isEmpty() || (locked.mode == LabMode.Fixed && locked.scenes.isEmpty())) {
                                notice = "请至少选择一个角色，连续场景还需选择场景。"; return@TextButton
                            }
                            val lanes = if (locked.mode == LabMode.Fixed) "场景 ${locked.scenes.joinToString { it.id }}，各重复 ${locked.repeats} 次，${locked.order.label}。" else "自由实验可逐轮扩展。"
                            val contrastLabel = source?.let { " " + contrastLab(it, locked).label + "。" }.orEmpty()
                            val holdoutLabel = if (collection?.kind == LabCollectionKind.Holdout) "确认时记录所选留出场景已开封。" else ""
                            confirm = "锁定 ${locked.mode.label}，目前共 $planned 次请求？角色 ${locked.roles.size} 个。$lanes 模型 ${locked.settings.model}，推理 ${locked.settings.effort.ifBlank { "默认" }}，输入上限 ${locked.settings.tokens} tokens。这里只保存计划。$holdoutLabel$contrastLabel" to {
                                operation {
                                    val inputs = if (locked.mode == LabMode.Fixed) locked.scenes.flatMap { it.turns.take(locked.turnLimit) }
                                        else locked.clonedRounds.map(LabFreeRound::input) + listOf(locked.freeInput).filter(String::isNotBlank)
                                    val probe = inputs.maxByOrNull(::estimateDialogueTokens) ?: "你好。"
                                    locked.roles.forEach { previewPrompt(assembler, probe, emptyList(), it, locked.settings) }
                                    locked.clonedRounds.filter { it.overrides != null }.forEach { round ->
                                        locked.roles.filter { it.id in round.roles }.forEach { role ->
                                            previewPrompt(assembler, round.input, emptyList(), role, checkNotNull(round.overrides))
                                        }
                                    }
                                    val run = repo.startDraft(locked)
                                    withContext(Dispatchers.Main) { runId = run.id; page = LabPage.Compare }
                                    repo.read()
                                }
                            }
                        }) { Text("锁定实验计划") }
                    }
                    LabPage.Run -> {
                        Text("每次确认只发一轮。退后台会暂停正在处理的轮次。既有 credits 由 ChatGPT 设置决定。")
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            data.runs.forEachIndexed { index, run -> FilterChip(run.id == runId, { runId = run.id }, { Text("实验 ${index + 1}") }, enabled = !busy && sendTicket == null) }
                        }
                        val run = active
                        if (run == null) Text("请先锁定实验计划。") else {
                            Text("已成功 ${run.completedRounds.size}/${run.allSlots.size} · 本阶段 ${run.allowedSlots.size} · 尝试 ${run.attempts.size} · 已捕获请求 ${run.attempts.count { it.request != null }}")
                            val measured = run.attempts.mapNotNull { it.snapshot?.usage }
                            Text("实值用量 ${measured.size} 条 · 输入 ${measured.mapNotNull { it.input }.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() } ?: "未知"} · 输出 ${measured.mapNotNull { it.output }.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() } ?: "未知"} · 剩余额度未知")
                            Text("${run.settings.model} · ${run.settings.effort.ifBlank { "默认" }} · ${run.phaseLabel}")
                            Text("已锁定的用户输入上限 ${run.settings.tokens} · 有效本机输入上限 ${run.settings.tokens} · 输出预留 ${DialoguePlanningOutputReserve}（本机计划）")
                            Text(modelWindowDescription(run.settings.model))
                            run.contrast?.let { link -> Text("源 ${link.source.toString().take(8)} · 锁定时 ${LabContrast(link.changes).label}") }
                            run.collection?.let { Text("${it.kind.label}集合版本 ${it.id.toString().take(8)} · ${it.hash.take(12)}") }
                            if (run.collection?.kind != LabCollectionKind.Holdout) {
                                TextButton(enabled = !busy && sendTicket == null, onClick = {
                                    presentDraft(run.comparisonDraft()); page = LabPage.Setup
                                }) { Text(if (run.collection?.kind == LabCollectionKind.Regression) "重跑所选锁定回归场景" else "以此计划建立单变量对照草稿") }
                            }
                            val candidates = data.runs.filter { it.id != run.id }
                            if (candidates.isNotEmpty()) {
                                Text("与另一锁定计划核对变量")
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    candidates.forEach { other ->
                                        FilterChip(compareRunId == other.id, { compareRunId = other.id },
                                            { Text("实验 ${data.runs.indexOf(other)+1}") }, enabled = !busy && sendTicket == null)
                                    }
                                }
                                val other = candidates.firstOrNull { it.id == compareRunId }
                                if (other != null) {
                                    Text("${contrastLab(other, run.comparisonDraft()).label} · 已开放 ${other.allowedSlots.size}/${run.allowedSlots.size} 轮")
                                    Text("模型 ${other.settings.model} → ${run.settings.model} · 推理 ${other.settings.effort.ifBlank { "默认" }} → ${run.settings.effort.ifBlank { "默认" }}")
                                    Text("输入预算 ${other.settings.tokens} → ${run.settings.tokens} · 重复 ${other.repeats} → ${run.repeats} · ${other.order.label} → ${run.order.label}")
                                    Text("只比较计划配置；实际历史、前置阶段进度、模型服务和采样都可能影响结果。")
                                    if (run.collection?.kind == LabCollectionKind.Regression && run.hasSharedRegression(other)) {
                                        run.regressionOutcomes(other).forEach { row ->
                                            fun summary(count: LabOutcomeCount) = "${count.completed}/${count.planned} 已完成 · " +
                                                count.verdicts.entries.joinToString("、") { "${it.key.label} ${it.value}" }.ifEmpty { "无真人评分" }
                                            Text("${row.scene} · 历史 ${summary(row.prior)} · 本次 ${summary(row.current)}")
                                        }
                                    }
                                }
                            }
                            run.dispatch?.let { saved ->
                                Text("本机记录 · ${saved.step.message}")
                                saved.requiredTokens?.let { Text("本轮最低估算 $it tokens，锁定上限 ${run.settings.tokens}。") }
                            }
                            run.attempts.lastOrNull()?.snapshot?.let { shot ->
                                Text("本轮估算输入 ${shot.inputEstimate ?: "未知"} · 服务输入 ${shot.usage?.input ?: "未知"} · 输出 ${shot.usage?.output ?: "未知"} · 推理 ${shot.usage?.reasoning ?: "未知"} · 总计 ${shot.usage?.total ?: "未知"}")
                            }
                            currentProgress?.let { Text(it.message) }
                            if (run.attempts.isEmpty()) Text("本计划尚无发送尝试。服务用量未知。")
                            val next = run.next
                            val previous = next?.let(run::recentAttempt)
                            val retry = previous?.status in setOf(LabStatus.Failed, LabStatus.Uncertain, LabStatus.Cancelled)
                            if (next != null) {
                                Text("下一轮 ${next.scene} / ${run.persona(next).label} / ${next.turn + 1}")
                                Text(run.input(next))
                                val gate = localGate(run.settingsFor(next), busy)
                                if (gate != null) Text(gate.message)
                                if (gate == LabDispatchStep.ModelUnavailable) {
                                    TextButton(enabled = mayReadCatalog && !busy && resumed && sendTicket == null, onClick = ::refreshCatalog) { Text("刷新原账户模型菜单") }
                                }
                                if (sendTicket == null) {
                                    TextButton(enabled = !busy, onClick = { showSlotPreview(run, next) }) { Text("离线预览下一轮") }
                                    TextButton(enabled = !busy && run.state == LabRunState.Ready && (previous == null || retry), onClick = {
                                        beginSend(run, next, retry)
                                    }) { Text(if (retry) "准备重试该轮" else "发送下一轮") }
                                }
                            } else if (run.pilot && !run.pilotApproved && run.state != LabRunState.Cancelled) {
                                TextButton(enabled = !busy, onClick = {
                                    confirm = "确认 R01 的 12 轮已通过前置验收？保留这 12 条，开放剩余 ${run.allSlots.size - 12} 轮。" to { operation { repo.approvePilot(run.id) } }
                                }) { Text("验收 R01 并开放其余场景") }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                if (liveJob != null) TextButton(onClick = { liveJob?.cancel() }) { Text("暂停当前请求") }
                                if (!busy && sendTicket == null && run.state == LabRunState.Ready) TextButton(onClick = { operation { repo.setState(run.id, LabRunState.Paused) } }) { Text("暂停队列") }
                                if (!busy && sendTicket == null && run.state == LabRunState.Paused) TextButton(onClick = { operation { repo.setState(run.id, LabRunState.Ready) } }) { Text("继续队列") }
                                if (!busy && sendTicket == null && run.state != LabRunState.Cancelled) TextButton(onClick = {
                                    confirm = "取消后仅保留记录用于查看或导出。" to { operation { repo.setState(run.id, LabRunState.Cancelled) } }
                                }) { Text("取消实验") }
                                TextButton(enabled = !busy && sendTicket == null, onClick = { operation { repo.recover() } }) { Text("刷新进度") }
                                TextButton(enabled = !busy && sendTicket == null, onClick = {
                                    exportRun = run to LabExportMode.Full
                                }) { Text("导出实验 ZIP") }
                            }
                            run.dispatch?.detail?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            run.attempts.asReversed().forEach { attempt ->
                                TextButton(enabled = !busy && sendTicket == null, onClick = { inspect = attempt }) {
                                    Text("${attempt.slot.scene} / ${run.persona(attempt.slot).label} / ${attempt.slot.turn + 1} · ${attempt.status.name} · HTTP ${attempt.snapshot?.httpStatus ?: "—"} · ${attempt.elapsed ?: "—"} ms")
                                }
                            }
                        }
                    }
                    LabPage.Compare -> if (active == null) Text("请先从资料与计划锁定实验，或从队列选择已有实验。") else key(active.id) {
                        LabComparisonPanel(active, enabled = !busy && sendTicket == null,
                            draftSettings = runCatching(::settingsDraft).getOrNull(),
                            queueFreeRound = { input, chosen, overrides ->
                                val actual = overrides ?: active.settings
                                confirm = "把同一输入加入 ${chosen.size} 个角色队列？模型 ${actual.model}，输入预算 ${actual.tokens}。这里只排队。" to {
                                    operation { repo.appendFreeRound(active.id, input, chosen, overrides) }
                                }
                            }, inspect = { inspect = it }, preview = { showSlotPreview(active, it) },
                            selectReply = { slot -> operation { repo.useReplyForContinuation(active.id, slot) } },
                            send = { slot, retry -> beginSend(active, slot, retry) })
                    }
                    LabPage.Review -> {
                        TextButton(enabled = !busy, onClick = { selectPreferences = false; showPreferences = true }) { Text("既有真人偏好档案") }
                        if (active == null) Text("先在队列中选择一个实验以继续盲评。") else key(active.id) {
                            LabReviewPanel(active, onPersist = { review ->
                                val id = active.id
                                coroutine.launch(start = CoroutineStart.UNDISPATCHED) {
                                    try {
                                        withContext(NonCancellable) {
                                            reviewWrites.withLock {
                                                workspace = withContext(Dispatchers.IO) { repo.review(id, review) }
                                            }
                                        }
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { notice = "未能保存评审，请检查内容。" }
                                }
                            }, export = {
                                exportRun = active to LabExportMode.Feedback
                            })
                        }
                    }
                }
            }
        }, confirmButton = {
            val ticket = sendTicket
            if (ticket != null) TextButton(enabled = !busy && resumed, onClick = { send(ticket) }) {
                Text(if (ticket.retry) "确认重试一轮" else "确认发送一轮")
            } else TextButton(onClick = { liveJob?.cancel(); onClose() }) { Text("关闭") }
        }, dismissButton = {
            sendTicket?.let { ticket -> TextButton(enabled = !busy, onClick = { dismissSend(ticket) }) { Text("取消发送") } }
        })
}

private fun loadExperimentDocument(context: Context, uri: Uri, kind: LabFile): LabImport {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    return checkNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
        when (kind) {
            LabFile.Role -> LabImport(libraryVersions = listOf(importPersona(stream.readLabText(), (name?.substringBeforeLast('.') ?: "导入角色").take(64))))
            LabFile.Scene -> LabImport(scenes = parseLabScenes(stream.readLabText()))
            LabFile.Zip -> {
                val file = File.createTempFile("persona-import-", ".zip", context.cacheDir)
                try { file.writeBytes(stream.readLabBytes(2 * 1024 * 1024)); readLabZip(file, ephemeral = true) } finally { file.delete() }
            }
        }
    }
}

@Composable
private fun LabRoleEditor(version: LabVersion, onClose: () -> Unit, onlyDraft: (String, SafeRolePack) -> Unit, export: (SafeRolePack) -> Unit, save: (String, SafeRolePack) -> Unit) {
    var module by remember(version) { mutableStateOf(RurikoV4TextModule.System) }
    var name by remember(version) { mutableStateOf(version.label) }
    var docs by remember(version) { mutableStateOf(version.pack.markdown.orEmpty()) }
    var error by remember(version) { mutableStateOf<String?>(null) }
    var readyToExport by remember(version) { mutableStateOf<SafeRolePack?>(null) }
    fun validated(action: (String, SafeRolePack) -> Unit) {
        try {
            require(name.isNotBlank() && name.length <= 64 && LabText.accepts(name)) { "请填写可用的角色名称" }
            action(name, version.pack.copy(markdown = docs))
        } catch (invalid: IllegalArgumentException) { error = invalid.message }
    }
    readyToExport?.let { pack ->
        AlertDialog(onDismissRequest = { readyToExport = null }, properties = secureLabDialog,
            title = { Text("导出七份角色正文？") }, text = { Text("原文会写入所选位置。") },
            confirmButton = { TextButton(onClick = { readyToExport = null; export(pack) }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { readyToExport = null }) { Text("取消") } })
        return
    }
    AlertDialog(onDismissRequest = onClose, properties = secureLabDialog, title = { Text("实验角色 · ${version.label}") }, text = {
        Column(Modifier.heightIn(max = 465.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { if (it.length <= 64) name = it }, label = { Text("角色标签") }, singleLine = true)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                RurikoSkillRouter.requiredModules.forEach { choice -> FilterChip(choice == module, { module = choice }, { Text(choice.label) }) }
            }
            OutlinedTextField(docs[module].orEmpty(), {
                if (it.length <= RoleMarkdownModuleLimit * 2) { docs = docs + (module to it); error = null }
                else error = "粘贴未生效：该模块超过可编辑长度。"
            },
                label = { Text(roleMarkdownPath(module)) }, minLines = 7, maxLines = 14, modifier = Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = { validated { _, pack -> readyToExport = pack } }) { Text("导出当前正文") }
        }
    }, confirmButton = { TextButton(onClick = { validated(save) }) { Text("另存实验角色") } }, dismissButton = {
        Row { TextButton(onClick = onClose) { Text("取消") }; TextButton(onClick = { validated(onlyDraft) }) { Text("仅放入草稿") } }
    })
}

@Composable
private fun LabVersionDiff(base: LabVersion, target: LabVersion) {
    var visible by remember(base.id, target.id) { mutableStateOf(false) }
    TextButton(onClick = { visible = !visible }) { Text(if (visible) "收起角色对照" else "比较 ${base.label} 与 ${target.label}") }
    if (visible) {
        val differences = target.pack.diffFrom(base.pack)
        if (differences.isEmpty()) Text("正文与风格一致。")
        differences.forEach { (module, change) ->
            Text(roleMarkdownPath(module), style = MaterialTheme.typography.labelLarge)
            Text("${base.label}\n${change.before.joinToString("\n")}")
            Text("${target.label}\n${change.after.joinToString("\n")}")
        }
    }
}

@Composable
private fun LabAttemptDialog(attempt: LabAttempt, comparison: LabAttempt?, export: (ReviewedDocument) -> Unit, close: () -> Unit) {
    var wire by remember(attempt.id) { mutableStateOf(false) }
    var inspector by remember(attempt.id) { mutableStateOf(false) }
    if (inspector) {
        ReplyPromptDialog(OpenReplyPrompt("实验 Prompt Inspector", attempt.snapshot), export) { inspector = false }
        return
    }
    AlertDialog(onDismissRequest = close, properties = secureLabDialog, title = { Text("${attempt.slot.scene} · 第 ${attempt.slot.turn + 1} 轮") },
        text = {
            Column(Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState())) {
                Text("${attempt.status.name} · HTTP ${attempt.snapshot?.httpStatus ?: "未知"} · ${attempt.elapsed ?: "未知"} ms")
                Text(when (attempt.bodyWritten) { true -> "客户端确认请求体已写出"; false -> "未观察到请求体写出完成"; null -> "请求体写出状态未记录" })
                attempt.reply?.let { Text(it) }
                attempt.revision?.let { revision ->
                    Text(if (revision.changed) "与此前预览不同：${revision.changedSections.joinToString("、")}。" else if (revision.preview != null) "实际请求与预览一致。" else "这次发送没有对应预览。")
                    Text("请求 SHA-256 ${revision.sent.request} · 历史修订 ${revision.sent.history}")
                    revision.preview?.let { Text("预览 ${it.request} · 历史 ${it.history}") }
                }
                if (attempt.status == LabStatus.Uncertain) Text("未收到可确认的完整响应，服务器是否执行未知。")
                TextButton(enabled = attempt.snapshot != null, onClick = { inspector = true }) { Text("Prompt Inspector") }
                TextButton(enabled = attempt.request != null, onClick = { wire = !wire }) { Text("实际请求与同轮对照") }
                if (wire) {
                    Text(attempt.request?.toString(2).orEmpty(), style = MaterialTheme.typography.bodySmall)
                    comparison?.request?.let {
                        val current = attempt.request
                        if (current != null) {
                            val fields = current.keys().asSequence().filter { name ->
                                current.opt(name)?.toString() != it.opt(name)?.toString()
                            }.toList()
                            Text("同轮另一版本差异字段 · ${fields.joinToString().ifEmpty { "相同" }}")
                        }
                        Text(it.toString(2), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = close) { Text("关闭") } })
}

@Composable
private fun LabReviewPanel(run: LabExperiment, onPersist: (LabHumanReview) -> Unit, export: () -> Unit) {
    val sceneIds = run.allowedSlots.map(LabSlot::scene).distinct()
    if (sceneIds.isEmpty()) { Text("当前没有可以盲评的轮次。"); return }
    var sceneId by remember(run.id, sceneIds) { mutableStateOf(sceneIds.first()) }
    val sceneRepeats = run.allowedSlots.filter { it.scene == sceneId }.map(LabSlot::repeat).distinct()
    var repeat by remember(run.id, sceneId, sceneRepeats) { mutableIntStateOf(sceneRepeats.first()) }
    val turns = run.reviewTurns(sceneId, repeat, null)
    var turn by remember(run.id, sceneId, repeat, turns) { mutableStateOf<Int?>(turns.firstOrNull()) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        sceneIds.forEach { id -> FilterChip(sceneId == id, { sceneId = id }, { Text(id) }) }
    }
    if (sceneRepeats.size > 1) Row(Modifier.horizontalScroll(rememberScrollState())) {
        sceneRepeats.forEach { index -> FilterChip(repeat == index, { repeat = index }, { Text("第 ${index+1} 次") }) }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        FilterChip(turn == null, { turn = null }, { Text("整组") })
        turns.forEach { number -> FilterChip(turn == number, { turn = number }, { Text("第 ${number+1} 轮") }) }
    }
    Text("真人盲评 · 同一场次版本号码稳定。评审与正式角色发布独立。")
    val variants = run.blindReview(sceneId, turn, repeat)
    val selectedTurns = run.reviewTurns(sceneId, repeat, turn)
    if (variants.size < 2 || variants.any { it.replies.size != selectedTurns.size }) {
        Text("当前缺少两组在同一轮次范围都已完成的可比候选。")
    } else key(sceneId, repeat, turn) {
        val stored = run.reviews.firstOrNull { it.scene == sceneId && it.turn == turn && it.repeat == repeat }
        var draft by remember { mutableStateOf(stored ?: LabHumanReview(sceneId, turn, LabVerdict.Unrated, null, "", "", emptyMap(), repeat)) }
        var custom by remember { mutableStateOf("") }
        val persist by rememberUpdatedState(onPersist)
        val latestStored by rememberUpdatedState(stored)
        val reviewLifecycle = LocalLifecycleOwner.current.lifecycle
        fun substantive() = draft.verdict != LabVerdict.Unrated || draft.notes.isNotEmpty() || draft.rewrite.isNotEmpty() ||
            draft.marks.isNotEmpty() || draft.tags.isNotEmpty() || draft.customLabels.isNotEmpty()
        DisposableEffect(reviewLifecycle) {
            fun flush() { if (!draft.sameAnnotations(latestStored) && (latestStored != null || substantive())) persist(draft) }
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) flush() }
            reviewLifecycle.addObserver(observer)
            onDispose { reviewLifecycle.removeObserver(observer); flush() }
        }
        LaunchedEffect(draft) {
            if (!draft.sameAnnotations(stored) && (stored != null || substantive())) { delay(300); persist(draft) }
        }
        Text(when {
            !draft.sameAnnotations(stored) && substantive() -> "正在保存 · ${draft.verdict.label}"
            stored != null -> "已保存 · ${stored.verdict.label}"
            else -> "未评分"
        })
        selectedTurns.forEach { number ->
            val slot = run.allowedSlots.first { it.scene == sceneId && it.repeat == repeat && it.turn == number }
            Text("第 ${number+1} 轮用户 · ${run.input(slot)}")
        }
        variants.forEach { choice ->
            Text("候选 ${choice.number}", style = MaterialTheme.typography.labelLarge)
            choice.replies.forEach { (index, _) ->
                Text("第 ${index+1} 轮")
                choice.sentences().filter { it.first.startsWith("${choice.number}:$index:") }.forEach { (line, sentence) ->
                    Text(sentence)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        LabMark.entries.forEach { mark -> FilterChip(draft.marks[line] == mark, {
                            draft = draft.copy(marks = if (draft.marks[line] == mark) draft.marks - line else draft.marks + (line to mark))
                        }, { Text(mark.label) }) }
                        FilterChip(draft.marks[line] == null, { draft = draft.copy(marks = draft.marks - line) }, { Text("未评分") })
                    }
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            variants.forEach { choice -> FilterChip(draft.verdict == LabVerdict.Best && draft.best == choice.number,
                { draft = draft.copy(verdict = LabVerdict.Best, best = choice.number) }, { Text("最佳 ${choice.number}") }) }
            LabVerdict.entries.filterNot { it == LabVerdict.Best }.forEach { verdict ->
                FilterChip(draft.verdict == verdict, { draft = draft.copy(verdict = verdict, best = null) }, { Text(verdict.label) })
            }
        }
        Text("问题标签")
        LabProblemTags.chunked(4).forEach { group ->
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                group.forEach { tag -> FilterChip(tag in draft.tags, {
                    draft = draft.copy(tags = if (tag in draft.tags) draft.tags - tag else draft.tags + tag)
                }, { Text(tag) }) }
            }
        }
        OutlinedTextField(custom, { if (it.length <= 40) custom = it }, label = { Text("自定义标签") }, singleLine = true)
        TextButton(enabled = custom.isNotBlank() && LabText.accepts(custom) && draft.customLabels.size < 12, onClick = {
            draft = draft.copy(customLabels = draft.customLabels + custom.trim()); custom = ""
        }) { Text("添加标签") }
        draft.customLabels.forEach { tag -> FilterChip(true, { draft = draft.copy(customLabels = draft.customLabels - tag) }, { Text(tag) }) }
        OutlinedTextField(draft.notes, { if (it.length <= 2000) draft = draft.copy(notes = it) }, label = { Text("文字意见") })
        OutlinedTextField(draft.rewrite, { if (it.length <= 4000) draft = draft.copy(rewrite = it) }, label = { Text("你的改写") })
        TextButton(enabled = stored != null || substantive(), onClick = { persist(draft) }) { Text("立即保存") }
    }
    TextButton(onClick = export) { Text("预览／导出真人评审") }
}
