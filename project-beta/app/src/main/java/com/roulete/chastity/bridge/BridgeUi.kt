package com.roulete.chastity.bridge

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.roulete.chastity.readLabBytes
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private enum class BridgeConfirm(val title: String, val help: String) {
    Pair("确认测试站配对", "本次会向该 HTTPS 测试站发送站点令牌、一次性配对码和安装设备 ID。"),
    Rotate("更换设备令牌", "确认后重放未送达回执，再向原站请求更换。此操作不保证延长授权。响应丢失时可用同一设备 ID 重新配对。"),
    Revoke("撤销测试设备授权", "立即停止自动同步，再向原站补发待送达回执并请求撤销。"),
    Forget("移除本机授权", "移除这台设备的本机凭据，保留模拟点数、版本和待送达回执。"),
    Background("允许后台模拟同步", "允许此安装在测试页关闭或手机重启后向已配对的测试站同步模拟点数。系统联网时最短周期为 15 分钟，实际可能更晚。可随时关闭。"),
}

@Composable
internal fun BridgeSimulatorDialog(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val foreground = remember(lifecycle) { AtomicBoolean(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var active by remember { mutableStateOf(foreground.get()) }
    var engine by remember { mutableStateOf<BridgeEngine?>(null) }
    var view by remember { mutableStateOf<BridgeView?>(null) }
    var command by remember { mutableStateOf<Job?>(null) }
    var issue by remember { mutableStateOf<BridgeIssue?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var failures by remember { mutableStateOf(0) }
    var nextDue by remember { mutableLongStateOf(0L) }
    var tick by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    var wallTime by remember { mutableStateOf(Instant.now()) }
    var origin by remember { mutableStateOf(BridgeSandboxOrigin) }
    var siteToken by remember { mutableStateOf("") }
    var pairingCode by remember { mutableStateOf("") }
    var importedSite by remember { mutableStateOf<BridgeSealedSiteToken?>(null) }
    var offer by remember { mutableStateOf<BridgeProvisioning?>(null) }
    var pendingOfferText by remember { mutableStateOf<String?>(null) }
    var stagingFile by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<BridgeConfirm?>(null) }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { foreground.set(true); active = true }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    foreground.set(false); active = false
                    command?.cancel()
                    siteToken = ""; pairingCode = ""; importedSite = null; confirm = null
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            foreground.set(false)
            command?.cancel()
            lifecycle.removeObserver(observer)
        }
    }

    val exportOffer = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val public = pendingOfferText
        pendingOfferText = null
        if (uri != null && public != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(public.toByteArray()) } }.isSuccess
            }
            note = if (saved) "已保存公钥请求。请交给获授权的测试站配置人员。" else "无法写入公钥请求。"
        }
    }
    val importSealed = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expected = offer
        if (uri != null && expected != null) scope.launch {
            stagingFile = true
            try {
                val token = withContext(Dispatchers.IO) {
                    val encrypted = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readLabBytes(16_384) }
                    expected.importSiteToken(encrypted.toString(Charsets.US_ASCII), Instant.now())
                }
                if (offer === expected && BridgeOrigin.parse(origin) == expected.origin) {
                    importedSite = token
                    siteToken = ""
                    offer = null
                    note = "密封的站点令牌已载入当前页面，请输入配对码后确认。"
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { issue = BridgeIssue.Provisioning }
            finally { stagingFile = false }
        }
    }

    LaunchedEffect(context) {
        val directory = bridgeDirectory(context)
        var storage: AndroidBridgeSql? = null
        var opened: BridgeEngine? = null
        try {
            val ready = withContext(Dispatchers.IO) {
                val sql = AndroidBridgeSql(directory).also { storage = it }
                val ledger = BridgeLedger(sql)
                bridgeSyncLock.withLock { ledger.initialize() }
                BridgeEngine(ledger, LocalBridgeVault(File(directory, "pairing.encrypted")), BridgeApi(foreground = foreground::get),
                    foreground::get, serial = bridgeSyncLock).also { opened = it }
            }
            engine = ready
            val state = withContext(Dispatchers.IO) { ready.view() }
            view = state
            origin = state.local.origin?.value ?: BridgeSandboxOrigin
            if (state.background.lease != null) withContext(Dispatchers.IO) {
                try {
                    BridgePlatformScheduler.reconcile(context, ready::backgroundLease)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { issue = BridgeIssue.Schedule }
            }
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            issue = BridgeIssue.Storage
        } finally {
            val sql = storage
            if (sql != null) withContext(NonCancellable + Dispatchers.IO) {
                val current = opened
                if (current == null) sql.close() else current.close(sql)
            }
        }
    }

    fun launchBridge(
        force: Boolean = false,
        poll: Boolean = false,
        reconcile: Boolean = false,
        action: suspend (BridgeEngine) -> BridgeView,
    ) {
        val ready = engine ?: return
        val old = command
        if (old != null && !force) return
        if (force) old?.cancel()
        lateinit var thisJob: Job
        thisJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                old?.join()
                issue = null
                val hadBackground = view?.background?.lease != null
                val result = withContext(Dispatchers.IO) {
                    val after = action(ready)
                    if (reconcile || (after.background.lease == null && hadBackground)) {
                        withContext(NonCancellable) {
                            try {
                                BridgePlatformScheduler.reconcile(context, ready::backgroundLease)
                                after
                            } catch (_: Exception) {
                                after.copy(issue = after.issue ?: BridgeIssue.Schedule)
                            }
                        }
                    } else after
                }
                view = result
                issue = result.issue
                if (poll) {
                    failures = if (result.issue == BridgeIssue.Temporary) (failures + 1).coerceAtMost(4) else 0
                    tick = android.os.SystemClock.elapsedRealtime()
                    nextDue = tick + bridgePollDelay(failures)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { issue = BridgeIssue.Storage }
            finally { if (command === thisJob) command = null }
        }
        command = thisJob
        thisJob.start()
    }

    LaunchedEffect(engine, active, view?.enabled) {
        if (!active || engine == null) return@LaunchedEffect
        if (view?.enabled != true) launchBridge { it.view() }
        var sinceRefresh = 0
        while (true) {
            delay(1000)
            wallTime = Instant.now()
            tick = android.os.SystemClock.elapsedRealtime()
            sinceRefresh += 1
            if (confirm == null && view?.enabled == true && tick >= nextDue) launchBridge(poll = true) { it.syncOnce() }
            else if (sinceRefresh >= 5 && view?.background?.lease != null) {
                sinceRefresh = 0
                launchBridge { it.view() }
            }
        }
    }

    fun submit(action: BridgeConfirm) {
        confirm = null
        when (action) {
            BridgeConfirm.Pair -> {
                val requested = runCatching { BridgeOrigin.parse(origin) }.getOrElse { issue = BridgeIssue.Origin; return }
                val staged = importedSite
                if (staged != null && (staged.origin != requested || staged.expires <= Instant.now())) {
                    importedSite = null
                    issue = BridgeIssue.Provisioning
                    return
                }
                val token = staged?.token ?: siteToken.trim()
                val code = pairingCode.trim()
                siteToken = ""; pairingCode = ""; importedSite = null
                launchBridge(force = true, reconcile = true) { it.pair(requested, token, code) }
            }
            BridgeConfirm.Rotate -> launchBridge(force = true) { it.rotate() }
            BridgeConfirm.Revoke -> launchBridge(force = true, reconcile = true) { it.revoke() }
            BridgeConfirm.Forget -> launchBridge(force = true, reconcile = true) { it.forgetLocal() }
            BridgeConfirm.Background -> launchBridge(force = true, reconcile = true) { it.allowBackground(true) }
        }
    }

    val snapshot = view
    val pending = confirm
    val busy = command != null || stagingFile
    val coolingDown = failures > 0 && tick < nextDue
    val visibleIssue = issue ?: snapshot?.issue
    AlertDialog(
        onDismissRequest = { if (pending == null) onClose() else confirm = null },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(pending?.title ?: "ProjectBeta Bridge · 模拟点数") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                visibleIssue?.let { Text(it.label, color = MaterialTheme.colorScheme.error) }
                if (pending != null) {
                    Text(pending.help)
                    Text(if (pending == BridgeConfirm.Pair) origin.trim() else snapshot?.local?.origin?.value.orEmpty())
                } else {
                    Text("独立模拟数据。后台同步默认关闭，与前台同步分开控制。")
                    if (snapshot != null) {
                        Text("本机模拟点数 ${snapshot.local.points} · 版本 ${snapshot.local.version}")
                        Text("待补发回执 ${snapshot.pending} 条 · 设备 ${snapshot.local.id.toString().take(8)}")
                        Text(if (snapshot.paired) "站点令牌已保存 · 站点未提供其到期时间" else "离线 · 需要测试站令牌和一次性配对码")
                        snapshot.expires?.let { expires ->
                            val remaining = Duration.between(wallTime, expires).seconds
                            Text("设备授权 sync · 到期 $expires · ${bridgeTimeLeft(remaining)}")
                            if (remaining <= 86_400) {
                                Text(if (remaining > 0) "设备授权将在 24 小时内到期。" else "设备授权已到期。",
                                    color = MaterialTheme.colorScheme.error)
                            }
                            Text("当前协议以设备令牌验证同步，未下发独立短期访问令牌。授权不会自动续期，可向测试站申请修复后重新配对。")
                        }
                        snapshot.observed?.let { state ->
                            Text("最近读到的站点快照 ${state.points} · 版本 ${state.version} · ${if (state.online) "在线" else "离线"}")
                        }
                        snapshot.last?.let { record ->
                            Text("本机记录 ${record.receipt.status.label} · ${if (record.pending) "等待回执" else "站点已确认"}")
                            Text("最近指令有效期截止 ${record.expires}")
                        }
                        snapshot.receipt?.let { ack -> Text("最近确认的回执 ${ack.status.label} · ${ack.points} 点 · 版本 ${ack.version}") }
                        snapshot.remoteOperation?.let { record -> Text("站点报告操作 ${record.status} · 变动 ${record.delta} · 预期版本 ${record.expectedVersion}") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Switch(checked = snapshot.enabled, enabled = active && (snapshot.enabled || snapshot.paired && !busy),
                                onCheckedChange = { agreed ->
                                    failures = 0
                                    nextDue = 0
                                    launchBridge(force = !agreed) { it.allowConnection(agreed) }
                                })
                            Text(if (snapshot.enabled) "前台同步已开启" else "前台同步已关闭")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val background = snapshot.background
                            val backgroundEnabled = background.lease != null
                            val grantValid = snapshot.expires?.isAfter(wallTime) == true &&
                                visibleIssue !in setOf(BridgeIssue.Authorization, BridgeIssue.Expired, BridgeIssue.CredentialStore)
                            Switch(checked = backgroundEnabled, enabled = active && (backgroundEnabled || grantValid && !busy),
                                onCheckedChange = { agree ->
                                    if (agree) confirm = BridgeConfirm.Background
                                    else launchBridge(force = true, reconcile = true) { it.allowBackground(false) }
                                })
                            Text(when {
                                !backgroundEnabled -> "后台同步已关闭"
                                !grantValid -> "已允许后台同步 · 等待修复授权"
                                else -> "后台同步已开启 · 系统最短周期 15 分钟"
                            })
                        }
                        snapshot.background.lastAttempt?.let { time ->
                            Text("最近后台同步 $time · ${snapshot.background.lastIssue?.label ?: "完成检查"}")
                        }
                        if (visibleIssue == BridgeIssue.Schedule) {
                            TextButton(enabled = active && !busy, onClick = { launchBridge(reconcile = true) { it.view() } }) {
                                Text("重新安排后台任务")
                            }
                        }
                        Row {
                            TextButton(enabled = active && snapshot.enabled && !busy && !coolingDown, onClick = {
                                launchBridge(poll = true) { it.syncOnce() }
                            }) { Text("同步一次") }
                            val operation = snapshot.last?.receipt?.operation
                            TextButton(enabled = active && snapshot.enabled && !busy && operation != null, onClick = {
                                operation?.let { id -> launchBridge { it.lookup(id) } }
                            }) { Text("查询最近操作") }
                        }
                        if (snapshot.enabled && coolingDown) Text("暂缓重试 · 约 ${(nextDue - tick + 999) / 1000} 秒")
                    } else if (issue == null) Text("正在读取本机模拟数据…")
                    OutlinedTextField(origin, { if (it.length <= 240 && origin != it) {
                        origin = it; importedSite = null; offer = null
                    } }, label = { Text("HTTPS 测试站源地址") },
                        enabled = active && !busy, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    if (importedSite != null) Text("此源地址的密封站点令牌已载入。")
                    OutlinedTextField(siteToken, { if (it.length <= 4096) { siteToken = it; importedSite = null } }, label = { Text("站点授权令牌") },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        enabled = active && !busy, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(pairingCode, { if (it.length <= 128) pairingCode = it }, label = { Text("一次性配对码") },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        enabled = active && !busy, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Row {
                        TextButton(enabled = active && !busy && snapshot != null, onClick = {
                            val local = snapshot ?: return@TextButton
                            val requested = runCatching { BridgeOrigin.parse(origin) }.getOrElse { issue = BridgeIssue.Origin; return@TextButton }
                            scope.launch {
                                stagingFile = true
                                try {
                                    val (created, public) = withContext(Dispatchers.IO) {
                                        val draft = androidBridgeProvisioning(requested, local.local.id)
                                        draft to draft.publicOffer()
                                    }
                                    if (active && BridgeOrigin.parse(origin) == requested) {
                                        offer = created
                                        pendingOfferText = public
                                        exportOffer.launch("projectbeta-pairing-public.json")
                                    }
                                } catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { issue = BridgeIssue.Provisioning }
                                finally { stagingFile = false }
                            }
                        }) { Text("导出配对公钥") }
                        TextButton(enabled = active && !busy && offer != null, onClick = {
                            importSealed.launch(arrayOf("application/jose", "text/plain", "application/octet-stream"))
                        }) { Text("导入密封令牌") }
                    }
                    TextButton(enabled = active && !busy && engine != null && (siteToken.isNotBlank() || importedSite != null) && pairingCode.isNotBlank(),
                        onClick = {
                            val checked = runCatching { BridgeOrigin.parse(origin) }.getOrNull()
                            issue = when {
                                checked == null -> BridgeIssue.Origin
                                !(bridgeTokenValid(siteToken.trim()) || importedSite?.origin == checked) || !bridgeCodeValid(pairingCode.trim()) -> BridgeIssue.InvalidPairing
                                else -> null
                            }
                            if (issue == null) { origin = checkNotNull(checked).value; confirm = BridgeConfirm.Pair }
                        }) { Text(if (snapshot?.paired == true) "重新配对" else "配对") }
                    if (snapshot?.paired == true) {
                        Row {
                            TextButton(enabled = active && !busy, onClick = { confirm = BridgeConfirm.Rotate }) { Text("更换设备令牌") }
                            TextButton(enabled = active && !busy, onClick = { confirm = BridgeConfirm.Revoke }) { Text("站点撤销") }
                        }
                    }
                    if (snapshot?.paired == true || visibleIssue == BridgeIssue.CredentialStore) {
                        TextButton(enabled = !busy, onClick = { confirm = BridgeConfirm.Forget }) { Text("移除本机授权") }
                    }
                    TextButton(enabled = engine != null && !busy, onClick = {
                        scope.launch {
                            note = if (withContext(Dispatchers.IO) { runCatching { bridgeOfflineCheck() }.isSuccess })
                                "离线自检通过：初始 100，相同 +1 只记一次。" else "离线自检未通过。"
                        }
                    }) { Text("离线 SQLite 自检") }
                    note?.let { Text(it) }
                    if (busy) Text("正在处理…")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = pending == null || active, onClick = { if (pending == null) onClose() else submit(pending) }) {
                Text(if (pending == null) "关闭" else "确认")
            }
        },
        dismissButton = {
            if (pending != null) TextButton(onClick = { confirm = null; siteToken = ""; pairingCode = ""; importedSite = null }) { Text("取消") }
        },
    )
}

private fun bridgeTimeLeft(seconds: Long): String = when {
    seconds <= 0 -> "已到期"
    seconds < 60 -> "剩余不到 1 分钟"
    seconds < 3600 -> "剩余 ${seconds / 60} 分钟"
    else -> "剩余 ${seconds / 3600} 小时 ${seconds / 60 % 60} 分钟"
}

private fun bridgeOfflineCheck() = AndroidBridgeSql(null).use { sql ->
    val ledger = BridgeLedger(sql).apply { initialize() }
    val sandbox = BridgeOrigin.parse(BridgeSandboxOrigin)
    ledger.bind(sandbox)
    val now = Instant.now()
    val probe = BridgeOperation(UUID.randomUUID(), "offline-simulator", "adjust_points", 1, 0, now, now.plusSeconds(60))
    check(ledger.state().points == BridgeInitialPoints)
    check(ledger.apply(sandbox, probe, now) == ledger.apply(sandbox, probe, now))
    check(ledger.state().points == BridgeInitialPoints + 1 && ledger.pendingCount() == 1)
}
