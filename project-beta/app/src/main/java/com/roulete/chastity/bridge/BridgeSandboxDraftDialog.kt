package com.roulete.chastity.bridge

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.roulete.chastity.BetalockerDatabase
import com.roulete.chastity.DailyTask
import com.roulete.chastity.toDailyTask
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Composable
internal fun BridgeSandboxDraftDialog(
    onCreate: (BridgeDraftRequest, () -> Boolean) -> BridgeDraftResult,
    onOpenTasks: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val currentCreate by rememberUpdatedState(onCreate)
    val gate = remember { AtomicReference<Any?>(null) }
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var permit by remember { mutableStateOf<Any?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val software = remember(active) { BridgeSoftwareRuntime.status(context) }
    var allowSettlement by remember { mutableStateOf(false) }
    var allowPoints by remember { mutableStateOf(false) }
    var allowWalletRead by remember { mutableStateOf(false) }
    var allowTimerRead by remember { mutableStateOf(false) }
    var statePreview by remember { mutableStateOf<String?>(null) }
    var allowTaskRead by remember { mutableStateOf(false) }
    var allowedTaskWrites by remember { mutableStateOf(emptySet<BridgeOrdinaryTaskAction>()) }
    var taskPreview by remember { mutableStateOf(emptyList<DailyTask>()) }
    var allowTimer by remember { mutableStateOf(false) }
    var localTimer by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var localBalance by remember { mutableStateOf<Pair<Int, Long>?>(null) }
    var localCandidates by remember { mutableStateOf(emptyList<DailyTask>()) }
    var selectedTask by remember { mutableStateOf<String?>(null) }
    var previousTitle by remember { mutableStateOf<String?>(null) }
    var claimed by remember { mutableStateOf<BridgeDraftRequest?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var created by remember { mutableStateOf(false) }

    fun revoke() {
        gate.set(null)
        permit = null
        job?.cancel()
        claimed = null
        previousTitle = null
        allowSettlement = false
        allowPoints = false
        allowTimer = false
        allowWalletRead = false
        allowTimerRead = false
        statePreview = null
        allowTaskRead = false
        allowedTaskWrites = emptySet()
        taskPreview = emptyList()
        localTimer = null
        localBalance = null
        localCandidates = emptyList()
        selectedTask = null
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> active = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> { active = false; revoke() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            revoke()
            lifecycle.removeObserver(observer)
        }
    }

    fun runAction(label: String, block: suspend (() -> Boolean) -> Unit) {
        val ticket = permit ?: return
        if (job != null || !active) return
        message = label
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block { gate.get() === ticket }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (blocked: BridgeException) {
                message = blocked.issue.label
            } catch (_: Exception) {
                message = "暂时无法核对。可重新领取或重送已保存的回执。"
            } finally {
                job = null
            }
        }
        job?.start()
    }

    suspend fun exchange(
        allowed: () -> Boolean, claim: Boolean, withSettlement: Boolean = false, withPoints: Boolean = false, withTimer: Boolean = false,
    ) =
        withSandboxDraftEngine(context, allowed) { engine ->
            val dao = BetalockerDatabase.get(context).dao()
            val softwareReady = BridgeSoftwareRuntime.status(context) == BridgeSoftwareStatus.Available
            engine.claimSandboxDraft(allowed,
                pending = { dao.pendingBridgeDraftReceipts(it.toString()) },
                delivered = { device, receipt, at -> dao.acknowledgeBridgeDraftReceipt(receipt.operationId, device.toString(), at) },
                claim = claim, revisions = true, softwareCompletion = withSettlement && softwareReady,
                pointsAdjustment = withPoints && softwareReady, timerAdjustment = withTimer && softwareReady,
                taskRead = allowTaskRead && softwareReady, taskWrites = if (softwareReady) allowedTaskWrites else emptySet(),
                walletRead = allowWalletRead && softwareReady, timerRead = allowTimerRead && softwareReady)
        }

    suspend fun readLocalBalance() = withContext(Dispatchers.IO) {
        BetalockerDatabase.get(context).dao().getMeta()?.let { it.betaTokens to it.bridgeBalanceRevision }
    }

    suspend fun readLocalTimer() = withContext(Dispatchers.IO) {
        BetalockerDatabase.get(context).dao().getMeta()?.takeIf { it.bridgeTimerOwned }
            ?.let { it.lockedUntilMillis to it.bridgeTimerRevision }
    }

    fun fetch(claim: Boolean) = runAction(if (claim) "正在补发回执并领取…" else "正在核对待发送回执…") { allowed ->
        val result = exchange(allowed, claim, withSettlement = claim && allowSettlement, withPoints = claim && allowPoints,
            withTimer = claim && allowTimer)
        if (allowPoints && allowed()) localBalance = readLocalBalance()
        if (allowTimer && allowed()) localTimer = readLocalTimer()
        val candidates = if (result?.softwareCompletion == true && allowed()) withContext(Dispatchers.IO) {
            BetalockerDatabase.get(context).dao().getMissions().map { it.toDailyTask() }
                .filter { it.isOrdinarySoftwareRewardCandidate() &&
                    (result.completionTarget?.matches(it, checkNotNull(result.sandbox).device) != false) }
        } else emptyList()
        val taskChange = result?.taskManagement
        val pairedDevice = result?.sandbox?.device
        val tasks = if (taskChange != null && pairedDevice != null && allowed()) withContext(Dispatchers.IO) {
            val local = BetalockerDatabase.get(context).dao().getOriginalCustomMissions().map { it.toDailyTask() }
            if (taskChange.action.readsText) softwareTaskReadPreview(local, taskChange, pairedDevice)
            else local.filter { it.isOriginalSoftwareTask() && it.bridgeTaskReference(pairedDevice) == taskChange.reference }
        } else emptyList()
        val kind = result?.stateRead
        val shareable = if (kind != null && pairedDevice != null && allowed()) withContext(Dispatchers.IO) {
            val rows = RoomBridgeSoftwareSettlementRows(BetalockerDatabase.get(context))
            BridgeSoftwareStateReader(rows).preview(kind, pairedDevice, result.pointReceiptCursor)?.toString()
        } else null
        val target = result?.change?.target?.toString()
        val device = result?.sandbox?.device?.toString()
        val title = if (target != null && device != null && allowed()) withContext(Dispatchers.IO) {
            BetalockerDatabase.get(context).dao().sandboxDraftTitle(BridgeDraftPrefix + target, target, device)
        } else null
        if (allowed()) {
            previousTitle = title
            taskPreview = tasks
            statePreview = shareable
            localCandidates = candidates
            selectedTask = null
            claimed = result
            message = when {
                !claim -> "已核对本机待发回执。可在沙盒按操作 ID 查询。"
                result == null -> "沙盒没有等待确认的任务。"
                else -> "已领取，等待你确认。"
            }
        }
    }

    fun save(draft: BridgeDraftRequest, decline: Boolean = false, shareBalances: Boolean = false) = runAction("正在记录操作结果…") { allowed ->
        val localSelection = selectedTask
        val settledPermission = allowSettlement
        val pointPermission = allowPoints
        val timerPermission = allowTimer
        val taskChange = draft.taskManagement
        val taskPermission = taskChange == null || if (taskChange.action.readsText) allowTaskRead else taskChange.action in allowedTaskWrites
        val statePermission = when (draft.stateRead) {
            null -> true
            BridgeSoftwareStateKind.Timer -> allowTimerRead
            else -> allowWalletRead
        }
        val approvedState = statePreview.takeIf { draft.stateRead != null }
        val readStamp = if (taskChange?.action?.readsText == true) softwareTaskReadStamp(taskPreview, checkNotNull(draft.sandbox).device) else null
        val gateForAction = { allowed() && (!draft.softwareCompletion || settledPermission) &&
            (draft.pointsChange == null || pointPermission) && (draft.timerChange == null || timerPermission) && taskPermission && statePermission && (!shareBalances || allowWalletRead) }
        val result = withSandboxDraftEngine(context, gateForAction) { engine ->
            engine.confirmSandboxDraft(draft.copy(decline = decline, selectedTask = localSelection.takeIf { draft.softwareCompletion }, approvedTaskRead = readStamp, approvedStateRead = approvedState, shareCompletionBalances = shareBalances), gateForAction) { request, permitted ->
                // Commit and publish via the existing main-thread AppStore entry.
                withContext(Dispatchers.Main.immediate) { currentCreate(request, permitted) }
            }
        }
        if (allowed()) {
            val resultLabel = when (result.status) {
                BridgeDraftStatus.Saved -> when {
                    draft.softwareCompletion -> "普通任务已结算"
                    draft.pointsChange != null -> "Beta 点已调整"
                    draft.timerChange != null -> "纯软件倒计时已调整"
                    draft.taskManagement?.action?.readsText == true -> "普通任务读取已确认"
                    draft.taskManagement != null -> "普通任务操作已完成"
                    draft.stateRead != null -> "状态读取已确认"
                    draft.change?.action == BridgeDraftAction.Update -> "草稿已更新"
                    draft.change?.action == BridgeDraftAction.Archive -> "草稿已归档"
                    else -> "草稿已保存"
                }
                BridgeDraftStatus.Denied -> "本页授权或当前任务设置不允许保存"
                BridgeDraftStatus.Invalid -> "该任务不符合普通学习或运动范围"
                BridgeDraftStatus.Expired -> "操作已过期"
                BridgeDraftStatus.Conflict -> "操作标识冲突"
                BridgeDraftStatus.Declined -> "已拒绝该操作"
                BridgeDraftStatus.Unavailable -> when (result.receipt?.reason) {
                    "points_out_of_range" -> "调整后余额超出范围，未扣点"
                    "no_active_timer" -> "没有正在运行的纯软件倒计时"
                    "timer_limit" -> "超出计时增量上限"
                    "timer_unavailable" -> "当前计时未被批准用于纯软件调整"
                    else -> "所选记录不能执行此操作"
                }
                BridgeDraftStatus.Stale -> if (draft.pointsChange != null) "余额版本已变化，未调整" else "记录版本已变化，请重新提交"
            }
            message = "$resultLabel。"
            claimed = null
            selectedTask = null
            taskPreview = emptyList()
            statePreview = null
            localCandidates = emptyList()
            if (result.status == BridgeDraftStatus.Saved && draft.pointsChange == null && draft.timerChange == null) created = true
            if (allowPoints && allowed()) localBalance = readLocalBalance()
            if (allowTimer && allowed()) localTimer = readLocalTimer()
            if (result.receipt != null) {
                val id = draft.operationId
                val pending = "$resultLabel，回执尚未确认。操作 ID：$id"
                message = pending
                message = try {
                    exchange(allowed, false)
                    "$resultLabel，沙盒已确认回执。操作 ID：$id"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (blocked: BridgeException) {
                    "$pending\n${blocked.issue.label}"
                } catch (_: Exception) {
                    pending
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { revoke(); onClose() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("沙盒任务与回执") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("只在本页手动领取已配对的独立沙盒任务。确认后以草稿进入原任务页。离开页面授权失效。")
                Text(software.label)
                if (software == BridgeSoftwareStatus.Available && permit != null && claimed == null) {
                    TextButton(enabled = job == null, onClick = { allowSettlement = !allowSettlement }) {
                        Text(if (allowSettlement) "关闭本页普通任务结算授权" else "授权本页普通任务结算")
                    }
                    TextButton(enabled = job == null, onClick = {
                        if (allowPoints) {
                            allowPoints = false
                            localBalance = null
                        } else runAction("正在读取本机余额版本…") { allowed ->
                            val snapshot = readLocalBalance()
                            if (allowed() && BridgeSoftwareRuntime.status(context) == BridgeSoftwareStatus.Available) {
                                allowPoints = snapshot != null
                                localBalance = snapshot
                                message = if (snapshot == null) "余额尚不可用。" else "本页积分调整授权已启用。"
                            }
                        }
                    }) { Text(if (allowPoints) "关闭本页积分调整授权" else "授权本页积分调整") }
                }
                if (software == BridgeSoftwareStatus.Available && permit != null && claimed == null) {
                    TextButton(enabled = job == null, onClick = {
                        if (allowTimer) {
                            allowTimer = false
                            localTimer = null
                        } else runAction("正在读取本机纯软件计时…") { allowed ->
                            val snapshot = readLocalTimer()
                            if (allowed() && BridgeSoftwareRuntime.status(context) == BridgeSoftwareStatus.Available) {
                                allowTimer = true
                                localTimer = snapshot
                                message = if (snapshot == null) "请先在首页启用纯软件倒计时。" else "本页倒计时调整授权已启用。"
                            }
                        }
                    }) { Text(if (allowTimer) "关闭本页计时调整授权" else "授权本页计时调整") }
                }
                if (software == BridgeSoftwareStatus.Available && permit != null && claimed == null) {
                    TextButton(enabled = job == null, onClick = { allowTaskRead = !allowTaskRead }) {
                        Text(if (allowTaskRead) "关闭本页任务读取授权" else "授权本页共享普通任务摘要")
                    }
                    listOf(
                        BridgeOrdinaryTaskAction.Create to "创建普通任务",
                        BridgeOrdinaryTaskAction.Update to "修改普通任务",
                        BridgeOrdinaryTaskAction.Review to "审核普通任务",
                        BridgeOrdinaryTaskAction.Archive to "归档普通任务",
                    ).forEach { (action, label) ->
                        val enabled = action in allowedTaskWrites
                        TextButton(enabled = job == null, onClick = {
                            allowedTaskWrites = if (enabled) allowedTaskWrites - action else allowedTaskWrites + action
                        }) { Text(if (enabled) "撤销本页：$label" else "授权本页：$label") }
                    }
                }
                if (software == BridgeSoftwareStatus.Available && permit != null && claimed == null) {
                    TextButton(enabled = job == null, onClick = { allowTimerRead = !allowTimerRead }) {
                        Text(if (allowTimerRead) "关闭本页倒计时读取授权" else "授权本页共享倒计时状态")
                    }
                    TextButton(enabled = job == null, onClick = { allowWalletRead = !allowWalletRead }) {
                        Text(if (allowWalletRead) "关闭本页积分读取授权" else "授权本页共享余额和普通积分记录")
                    }
                }
                if (allowTimer) localTimer?.let { (end, version) -> Text("本机计时版本 $version · 截止 ${java.time.Instant.ofEpochMilli(end)}") }
                if (allowPoints) localBalance?.let { (balance, version) -> Text("本机 Beta 点 $balance · 余额版本 $version") }
                message?.let { Text(it) }
                claimed?.let { draft ->
                    val fields = checkNotNull(draft.sandbox)
                    val change = draft.change
                    if (change != null) {
                        Text(if (change.action == BridgeDraftAction.Archive) "归档已有草稿" else "更新已有草稿")
                        previousTitle?.let { Text("当前草稿：$it") }
                        Text("原草稿操作 ID：${change.target} · 预期版本 ${change.expectedRevision}")
                    }
                    if (draft.stateRead != null) {
                        Text("确认后向独立沙盒共享这些软件字段。计时剩余秒数以执行时为准。")
                        Text(statePreview ?: "当前没有可共享的状态。")
                    } else if (draft.taskManagement != null) {
                        val management = draft.taskManagement
                        Text(when (management.action) {
                            BridgeOrdinaryTaskAction.ListTasks, BridgeOrdinaryTaskAction.Get -> "向已配对沙盒共享下列任务摘要，确认后才发送。"
                            BridgeOrdinaryTaskAction.Create -> "创建普通任务"
                            BridgeOrdinaryTaskAction.Update -> "更新普通任务并重新审核"
                            BridgeOrdinaryTaskAction.Review -> "人工审核普通任务，核准后奖励 ${(management.difficulty ?: com.roulete.chastity.MissionDifficulty.Easy).tokens} 点"
                            BridgeOrdinaryTaskAction.Archive -> "归档普通任务，保留记录"
                        })
                        taskPreview.forEach {
                            val review = when (it.validationStatus) {
                                com.roulete.chastity.MissionValidationStatus.Draft -> "草稿"
                                com.roulete.chastity.MissionValidationStatus.Validated -> "已审核"
                                com.roulete.chastity.MissionValidationStatus.Rejected -> "已拒绝"
                                com.roulete.chastity.MissionValidationStatus.Failed -> "未通过"
                            }
                            val state = if (it.bridgeArchived) "已归档" else if (it.completed) "已完成" else "未完成"
                            Text("${it.title} · $review · $state · ${it.rewardTokens} 点 · 版本 ${it.bridgeRevision}")
                            if (management.action.readsText) {
                                Text(if (it.ordinaryTaskSchedule() == "daily") "每日" else "一次性")
                            }
                            if (management.action == BridgeOrdinaryTaskAction.Get || management.action == BridgeOrdinaryTaskAction.Review) {
                                it.bridgeDetails?.takeIf { detail -> safeDraftText(detail, 0, 480) && !excludedActivity.containsMatchIn(detail) }
                                    ?.let { detail -> Text(detail) }
                                it.bridgeAcceptance?.takeIf { value -> safeDraftText(value, 1, 320) && !excludedActivity.containsMatchIn(value) }
                                    ?.let { value -> Text("完成标准：$value") }
                                it.bridgeDueAt?.let { due -> Text("截止 $due") }
                            }
                        }
                        management.content?.let { content ->
                            Text(content.title)
                            if (content.details.isNotEmpty()) Text(content.details)
                            content.acceptance?.let { Text("完成标准：$it") }
                            val category = if (content.category == "study") "学习" else "运动"
                            val schedule = if (content.schedule == "daily") "每日" else "一次性"
                            Text("$category · $schedule")
                            content.dueAt?.let { Text("截止 ${it}") }
                        }
                    } else if (draft.timerChange != null) {
                        val adjustment = draft.timerChange
                        val signed = if (adjustment.deltaSeconds > 0) "+${adjustment.deltaSeconds}" else adjustment.deltaSeconds.toString()
                        Text("纯软件倒计时 $signed 秒 · 预期版本 ${adjustment.expectedVersion}")
                        Text("预期截止 ${java.time.Instant.ofEpochMilli(adjustment.expectedEndMillis)}")
                    } else if (draft.pointsChange != null) {
                        val adjustment = draft.pointsChange
                        val signed = if (adjustment.delta > 0) "+${adjustment.delta}" else adjustment.delta.toString()
                        Text("Beta 点 $signed · 预期余额版本 ${adjustment.expectedVersion}")
                        Text(adjustment.reason)
                    } else if (draft.softwareCompletion) {
                        Text("请从本机选择一项已经审核的普通任务。确认已按完成标准完成后，将发放任务核准的点数。")
                        if (localCandidates.isEmpty()) Text("没有可结算的普通任务，或指定任务版本已变化。")
                        if (draft.completionTarget != null && allowWalletRead && selectedTask != null) {
                            TextButton(enabled = job == null, onClick = { save(draft, shareBalances = true) }) {
                                Text("确认完成并同时共享结算前后余额")
                            }
                        }
                        localCandidates.forEach { task ->
                            TextButton(enabled = job == null, onClick = { selectedTask = task.id }) {
                                Text((if (selectedTask == task.id) "已选 · " else "") + "${task.title} · +${task.rewardTokens} 点")
                            }
                        }
                        localCandidates.singleOrNull { it.id == selectedTask }?.bridgeAcceptance?.let { Text("完成标准：$it") }
                    } else if (change?.action != BridgeDraftAction.Archive) {
                        Text(draft.title)
                        if (fields.details.isNotEmpty()) Text(fields.details)
                        val category = if (fields.category == "study") "学习" else "运动"
                        val schedule = if (fields.schedule == "daily") "每日" else "一次性"
                        Text("$category · $schedule")
                        fields.dueAt?.let { Text("截止 $it") }
                    }
                    Text("本次领取有效至 ${draft.expiresAt}")
                    TextButton(enabled = job == null, onClick = { save(draft, decline = true) }) {
                        Text("拒绝并发送回执")
                    }
                }
                if (permit != null && claimed == null) {
                    TextButton(enabled = job == null, onClick = { fetch(false) }) { Text("发送待发回执") }
                }
                if (created) TextButton(onClick = { revoke(); onOpenTasks() }) { Text("查看原任务页") }
            }
        },
        confirmButton = {
            val draft = claimed
            when {
                permit == null -> TextButton(enabled = active, onClick = { permit = Any().also(gate::set) }) {
                    Text("授权本页沙盒任务")
                }
                draft != null -> TextButton(enabled = job == null && (!draft.softwareCompletion || selectedTask != null), onClick = { save(draft) }) {
                    Text(when {
                        draft.softwareCompletion -> "确认已完成并结算"
                        draft.pointsChange != null || draft.timerChange != null -> "确认调整并发送回执"
                        draft.taskManagement?.action?.readsText == true -> "确认共享任务摘要"
                        draft.taskManagement != null -> "确认任务操作并发送回执"
                        draft.stateRead != null -> "确认共享状态"
                        draft.change?.action == BridgeDraftAction.Archive -> "确认归档并发送回执"
                        else -> "确认保存并发送回执"
                    })
                }
                else -> TextButton(enabled = job == null, onClick = { fetch(true) }) { Text("领取下一项") }
            }
        },
        dismissButton = { TextButton(onClick = { revoke(); onClose() }) { Text("关闭并撤销") } },
    )
}

private suspend fun <T> withSandboxDraftEngine(
    context: Context,
    allowed: () -> Boolean,
    action: suspend (BridgeEngine) -> T,
): T = withContext(Dispatchers.IO) {
    val directory = bridgeDirectory(context)
    AndroidBridgeSql(directory).use { storage ->
        val ledger = BridgeLedger(storage)
        bridgeSyncLock.withLock { ledger.initialize() }
        val engine = BridgeEngine(ledger, LocalBridgeVault(File(directory, "pairing.encrypted")),
            BridgeApi(foreground = allowed), allowed, serial = bridgeSyncLock)
        action(engine)
    }
}
