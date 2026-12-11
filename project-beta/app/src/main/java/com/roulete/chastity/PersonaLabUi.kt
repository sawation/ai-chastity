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
import kotlinx.coroutines.withContext

private enum class LabFile { Role, Scene, Zip }
private enum class LabPage(val title: String) { Setup("资料与计划"), Run("队列与请求"), Review("真人盲审") }
private val secureLabDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
internal fun PersonaLabDialog(
    accountScope: String?,
    provider: String,
    linked: Boolean,
    confirmed: Boolean,
    currentModel: String,
    currentEffort: String,
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val coroutine = rememberCoroutineScope()
    val foreground = remember { AtomicBoolean(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var resumed by remember { mutableStateOf(foreground.get()) }
    val liveProgress = remember { MutableStateFlow<LabDispatchStep?>(null) }
    val currentProgress by liveProgress.collectAsState()
    val repo = remember(accountScope) {
        val localPartition = dialogueFingerprint("persona-lab-install-scope:${accountScope ?: "offline"}")
        PersonaLabRepository(File(context.noBackupFilesDir, "persona-lab/$localPartition.bin"), PersonaLabDeviceProtection)
    }
    val persona = remember(context) {
        RurikoSkillRouter { path -> context.assets.open(path).bufferedReader().use { it.readText() } }.withReviewedOriginal(true)
    }
    val d1 = remember(context) { D1PersonaAssets { path -> context.assets.open(path).bufferedReader().use { it.readText() } } }
    val runner = remember(repo, persona) { PersonaLabRunner(repo, UnifiedChat(persona)) }
    var workspace by remember(repo) { mutableStateOf<LabWorkspace?>(null) }
    var notice by remember(repo) { mutableStateOf<String?>(null) }
    var busy by remember(repo) { mutableStateOf(false) }
    var liveJob by remember(repo) { mutableStateOf<Job?>(null) }
    var page by remember { mutableStateOf(LabPage.Setup) }
    var runId by remember(repo) { mutableStateOf<UUID?>(null) }
    var roles by remember(repo) { mutableStateOf(emptySet<UUID>()) }
    var scenes by remember(repo) { mutableStateOf(emptySet<String>()) }
    var catalog by remember(accountScope) { mutableStateOf(emptyList<ChatModelChoice>()) }
    var model by remember(currentModel) { mutableStateOf(currentModel.ifBlank { "gpt-synthetic-model" }) }
    var effort by remember(currentEffort) { mutableStateOf(currentEffort) }
    var tokens by remember { mutableStateOf("6000") }
    var examples by remember { mutableStateOf(false) }
    var importKind by remember { mutableStateOf(LabFile.Role) }
    var editRole by remember { mutableStateOf<LabVersion?>(null) }
    var confirm by remember(repo) { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var sendTicket by remember(repo) { mutableStateOf<LabSendTicket?>(null) }
    var inspect by remember(repo) { mutableStateOf<LabAttempt?>(null) }
    val active = workspace?.runs?.firstOrNull { it.id == runId }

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
                if (!d1.present()) current else try { repo.installD1(d1.versions()) }
                catch (invalid: PersonaConfigurationException) {
                    withContext(Dispatchers.Main) { notice = invalid.asset }
                    current
                }
            }
            runId = workspace?.runs?.lastOrNull()?.id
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
            repo.applyImport(imported.copy(versions = imported.versions.map { (label, pack) ->
                label to if (pack.markdown != null) pack else pack.copy(markdown = persona.required().toMap())
            }))
        }
    }
    val exportText = rememberReviewedDocumentExport(context) { saved -> notice = if (saved) "文件已导出。" else "无法导出文件。" }
    var pendingZip by remember { mutableStateOf<LabExperiment?>(null) }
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

    fun beginSend(run: LabExperiment, slot: LabSlot, retry: Boolean) {
        val blocked = localGate(run.settings, busy)
        if (blocked != null) {
            if (busy) notice = blocked.message
            else operation { repo.noteDispatch(run.id, blocked) }
            return
        }
        operation {
            val ticket = try { repo.requestConfirmation(run.id, slot, retry) }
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
        val blocked = if (selected == null) LabDispatchStep.QueueChanged else localGate(selected.settings, busy)
        if (blocked != null || selected == null) {
            sendTicket = null
            val reason = blocked ?: LabDispatchStep.QueueChanged
            if (busy) notice = reason.message
            else operation { repo.noteDispatch(ticket.runId, reason, ticket) }
            return
        }
        val allowedModel = modelAllowed(selected.settings)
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
    editRole?.let { version ->
        LabRoleEditor(version, onClose = { editRole = null }, export = { pack ->
            exportText(ReviewedDocument(ReviewedDocumentType.Json, "persona-role.json", pack.packageJson().toString(2)))
        }) { label, pack ->
            editRole = null
            operation { repo.applyImport(LabImport(versions = listOf(label to pack))) }
        }
        return
    }
    inspect?.let { attempt ->
        val comparable = active?.attempts?.firstOrNull { it.id != attempt.id && it.slot.scene == attempt.slot.scene &&
            it.slot.turn == attempt.slot.turn && it.slot.role != attempt.slot.role && it.request != null }
        LabAttemptDialog(attempt, comparable, exportText) { inspect = null }
        return
    }

    AlertDialog(onDismissRequest = { val ticket = sendTicket; if (ticket != null) dismissSend(ticket) else if (!busy) onClose() }, properties = secureLabDialog, title = { Text("Persona Lab V2.0") },
        text = {
            val scroll = key(page) { rememberScrollState() }
            Column(Modifier.heightIn(max = 540.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    LabPage.entries.forEach { tab -> FilterChip(page == tab, { page = tab }, { Text(tab.title) }, enabled = sendTicket == null && !busy) }
                }
                notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) Text("正在处理…")
                val data = workspace
                if (data != null) when (page) {
                    LabPage.Setup -> {
                        Text("导入资料只用于实验角色。选择角色、场景和配置后锁定计划。")
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            listOf(LabFile.Role to "角色 JSON", LabFile.Scene to "场景 JSON/JSONL", LabFile.Zip to "实验 ZIP").forEach { (kind, label) ->
                                TextButton(enabled = !busy, onClick = {
                                    importKind = kind
                                    imports.launch(arrayOf("*/*"))
                                }) { Text(label) }
                            }
                        }
                        TextButton(enabled = !busy, onClick = {
                            try { editRole = LabVersion(UUID.randomUUID(), "新角色", SafeRolePack(markdown = persona.required().toMap())) }
                            catch (_: Exception) { notice = "无法读取内置安全角色模板。" }
                        }) { Text("从安全模板创建") }
                        if (data.versions.any(LabVersion::archived)) Text("A1 / B1 / C1 已归档，原冻结计划与记录仍可打开。")
                        data.versions.filterNot(LabVersion::archived).forEach { item ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(item.id in roles, { roles = if (item.id in roles) roles - item.id else roles + item.id }, { Text(item.label) }, enabled = !busy)
                                TextButton(enabled = !busy, onClick = { editRole = item }) { Text("查看／另存") }
                            }
                        }
                        if (roles.size >= 2) {
                            val chosen = data.versions.filter { it.id in roles }.take(2)
                            if (chosen.size == 2) LabVersionDiff(chosen[0], chosen[1])
                        }
                        TextButton(enabled = !busy && data.scenes.isNotEmpty(), onClick = { scenes = data.scenes.map(LabScene::id).toSet() }) { Text("选择全部场景") }
                        data.scenes.forEach { item ->
                            FilterChip(item.id in scenes, { scenes = if (item.id in scenes) scenes - item.id else scenes + item.id },
                                { Text("${item.id} · ${item.label} · ${item.turns.size} 轮") }, enabled = !busy)
                        }
                        TextButton(enabled = mayReadCatalog && !busy && resumed, onClick = ::refreshCatalog) { Text("读取当前授权账户的模型菜单") }
                        Text("锁定模型 $model · 推理 ${effort.ifBlank { "默认" }}")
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
                        Row { Switch(examples, { examples = it }); Text("使用内置风格示例") }
                        val planned = roles.size * data.scenes.filter { it.id in scenes }.sumOf { it.turns.size }
                        Text("计划 $planned 轮。三版四轮 R01 有独立前置验收。每次确认只发一轮，剩余额度未知。")
                        TextButton(enabled = !busy && planned > 0, onClick = {
                            if (!validBudget) { notice = "预算无效：请输入 2,000–32,000。"; return@TextButton }
                            val selectedRoles = roles
                            val selectedScenes = scenes
                            val locked = runCatching { LabSettings(model, effort, tokens.toInt(), examples) }.getOrElse {
                                notice = "模型、推理或预算设置无效。"
                                return@TextButton
                            }
                            confirm = "锁定 $planned 轮的角色和场景？模型 ${locked.model}，推理 ${locked.effort.ifBlank { "默认" }}，输入上限 ${locked.tokens} tokens。现在只保存计划。" to {
                                operation {
                                    val dataToCheck = repo.read()
                                    val firstTurns = dataToCheck.scenes.filter { it.id in selectedScenes }.flatMap(LabScene::turns)
                                    val probe = firstTurns.maxByOrNull(::estimateDialogueTokens) ?: error("请选择有效场景。")
                                    dataToCheck.versions.filter { it.id in selectedRoles }.forEach { version ->
                                        UnifiedChat(persona).experimentPrompt(probe, emptyList(), version.role(), locked)
                                    }
                                    val run = repo.start(selectedRoles, selectedScenes, locked)
                                    withContext(Dispatchers.Main) { runId = run.id; page = LabPage.Run }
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
                            Text("已成功 ${run.completed.size}/${run.allSlots.size} · 本阶段 ${run.allowedSlots.size} · 尝试 ${run.attempts.size} · 已捕获请求 ${run.attempts.count { it.request != null }}")
                            val measured = run.attempts.mapNotNull { it.snapshot?.usage }
                            Text("实值用量 ${measured.size} 条 · 输入 ${measured.mapNotNull { it.input }.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() } ?: "未知"} · 输出 ${measured.mapNotNull { it.output }.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() } ?: "未知"} · 剩余额度未知")
                            Text("${run.settings.model} · ${run.settings.effort.ifBlank { "默认" }} · ${run.state.name}")
                            Text("已锁定的用户输入上限 ${run.settings.tokens} · 有效本机输入上限 ${run.settings.tokens} · 输出预留 ${DialoguePlanningOutputReserve}（本机计划）")
                            Text(modelWindowDescription(run.settings.model))
                            TextButton(enabled = !busy && sendTicket == null, onClick = {
                                roles = run.roles.map(LabVersion::id).toSet(); scenes = run.scenes.map(LabScene::id).toSet()
                                model = run.settings.model; effort = run.settings.effort; examples = run.settings.examples
                                tokens = run.settings.tokens.toString(); page = LabPage.Setup
                            }) { Text("到资料与计划新建其他预算") }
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
                            val retry = previous?.status in setOf(LabStatus.Failed, LabStatus.Uncertain)
                            if (next != null) {
                                Text("下一轮 ${next.scene} / ${run.persona(next).label} / ${next.turn + 1}")
                                Text(run.scene(next).turns[next.turn])
                                val gate = localGate(run.settings, busy)
                                if (gate != null) Text(gate.message)
                                if (gate == LabDispatchStep.ModelUnavailable) {
                                    TextButton(enabled = mayReadCatalog && !busy && resumed && sendTicket == null, onClick = ::refreshCatalog) { Text("刷新原账户模型菜单") }
                                }
                                val ticket = sendTicket
                                if (ticket != null && ticket.runId == run.id) {
                                    Text(if (ticket.retry) "上次可能已由服务端处理。底部确认重试可能再次消耗额度。"
                                        else "请在底部确认。将从当前授权的订阅发送这一轮，可能消耗额度。")
                                } else TextButton(enabled = !busy && run.state == LabRunState.Ready && (previous == null || retry), onClick = {
                                    beginSend(run, next, retry)
                                }) { Text(if (retry) "准备重试该轮" else "发送下一轮") }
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
                                    confirm = "ZIP 含实验角色正文、场景、回复、审阅和实际请求快照。只保存到你明确选择的位置。" to {
                                        pendingZip = run; exportZip.launch("persona-lab-${run.id.toString().take(8)}.zip")
                                    }
                                }) { Text("导出实验 ZIP") }
                            }
                            run.attempts.asReversed().forEach { attempt ->
                                TextButton(enabled = !busy && sendTicket == null, onClick = { inspect = attempt }) {
                                    Text("${attempt.slot.scene} / ${run.persona(attempt.slot).label} / ${attempt.slot.turn + 1} · ${attempt.status.name} · HTTP ${attempt.snapshot?.httpStatus ?: "—"} · ${attempt.elapsed ?: "—"} ms")
                                }
                            }
                        }
                    }
                    LabPage.Review -> if (active == null) Text("先在队列中选择一个实验。") else key(active.id) {
                        LabReviewPanel(active, onPersist = { review ->
                            val id = active.id
                            coroutine.launch {
                                try { workspace = withContext(Dispatchers.IO) { repo.review(id, review) } }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { notice = "未能保存评审，请检查内容。" }
                            }
                        }, export = {
                            confirm = "将真人盲审的标注、意见和改写保存到所选位置？" to {
                                exportText(ReviewedDocument(ReviewedDocumentType.Json, "persona-human-review.json", active.humanReviewsJson().toString(2)))
                            }
                        })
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
            LabFile.Role -> LabImport(versions = listOf((name?.substringBeforeLast('.') ?: "导入角色").take(64) to SafeRolePack.importPackage(stream.readLabText())))
            LabFile.Scene -> LabImport(scenes = parseLabScenes(stream.readLabText()))
            LabFile.Zip -> {
                val file = File.createTempFile("persona-import-", ".zip", context.cacheDir)
                try { file.writeBytes(stream.readLabBytes(2 * 1024 * 1024)); readLabZip(file, ephemeral = true) } finally { file.delete() }
            }
        }
    }
}

@Composable
private fun LabRoleEditor(version: LabVersion, onClose: () -> Unit, export: (SafeRolePack) -> Unit, save: (String, SafeRolePack) -> Unit) {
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
    }, confirmButton = { TextButton(onClick = { validated(save) }) { Text("另存新版本") } }, dismissButton = { TextButton(onClick = onClose) { Text("关闭") } })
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
    if (run.scenes.isEmpty()) return
    var sceneId by remember { mutableStateOf(run.scenes.first().id) }
    var turn by remember(sceneId) { mutableStateOf<Int?>(0) }
    val scene = run.scenes.single { it.id == sceneId }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        run.scenes.forEach { option -> FilterChip(scene.id == option.id, { sceneId = option.id }, { Text(option.id) }) }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        FilterChip(turn == null, { turn = null }, { Text("整组") })
        scene.turns.indices.forEach { number -> FilterChip(turn == number, { turn = number }, { Text("第 ${number + 1} 轮") }) }
    }
    Text("版本号码在本场稳定，真人记录独立保存。AI 评分未启用。")
    val options = run.blind(scene, turn)
    if (options.any { it.replies.size != (if (turn == null) scene.turns.size else 1) }) {
        Text("所有版本完成当前评审范围后可打分。")
    } else key(scene.id, turn) {
        val stored = run.reviews.firstOrNull { it.scene == scene.id && it.turn == turn }
        var draft by remember { mutableStateOf(stored ?: LabHumanReview(scene.id, turn, LabVerdict.Skip, null, "", "", emptyMap())) }
        val persist by rememberUpdatedState(onPersist)
        val latestStored by rememberUpdatedState(stored)
        DisposableEffect(Unit) {
            onDispose {
                if (draft != latestStored && (latestStored != null || draft.verdict != LabVerdict.Skip ||
                        draft.notes.isNotEmpty() || draft.rewrite.isNotEmpty() || draft.marks.isNotEmpty())) persist(draft)
            }
        }
        LaunchedEffect(draft) {
            if (draft == stored) return@LaunchedEffect
            delay(300)
            persist(draft)
        }
        if (turn == null) scene.turns.forEachIndexed { index, message -> Text("用户 ${index + 1} · $message") }
        else turn?.let { Text("用户 · ${scene.turns[it]}") }
        options.forEach { choice ->
            Text("版本 ${choice.number}", style = MaterialTheme.typography.labelLarge)
            choice.sentences().forEach { (key, sentence) ->
                Text(sentence)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    LabMark.entries.forEach { mark ->
                        FilterChip(draft.marks[key] == mark, { draft = draft.copy(marks = draft.marks + (key to mark)) }, { Text(mark.label) })
                    }
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            options.forEach { choice -> FilterChip(draft.verdict == LabVerdict.Best && draft.best == choice.number,
                { draft = draft.copy(verdict = LabVerdict.Best, best = choice.number) }, { Text("最佳 ${choice.number}") }) }
            LabVerdict.entries.filterNot { it == LabVerdict.Best }.forEach { verdict -> FilterChip(draft.verdict == verdict,
                { draft = draft.copy(verdict = verdict, best = null); if (verdict == LabVerdict.Skip) persist(draft) }, { Text(verdict.label) }) }
        }
        OutlinedTextField(draft.notes, { if (it.length <= 2000) draft = draft.copy(notes = it) }, label = { Text("文字意见") })
        OutlinedTextField(draft.rewrite, { if (it.length <= 4000) draft = draft.copy(rewrite = it) }, label = { Text("你的改写") })
        TextButton(onClick = { persist(draft) }) { Text("立即保存") }
    }
    TextButton(onClick = export) { Text("导出真人评审 JSON") }
}
