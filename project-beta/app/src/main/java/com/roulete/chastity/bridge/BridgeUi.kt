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
import kotlinx.coroutines.withContext

private enum class BridgeConfirm(val title: String, val help: String) {
    Pair("确认测试站配对", "本次会向该 HTTPS 测试站发送站点令牌、一次性配对码和安装设备 ID。"),
    Rotate("更换设备令牌", "确认后重放未送达回执，再向原站请求更换。响应丢失时可用同一设备 ID 重新配对。"),
    Revoke("撤销测试设备授权", "先补发待送达回执，再向原站撤销设备授权。"),
    Forget("移除本机授权", "移除这台设备的本机凭据，保留模拟点数、版本和待送达回执。"),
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
        val directory = File(context.noBackupFilesDir, "bridge-simulator-v1")
        var storage: AndroidBridgeSql? = null
        var opened: BridgeEngine? = null
        try {
            val ready = withContext(Dispatchers.IO) {
                val sql = AndroidBridgeSql(directory).also { storage = it }
                val ledger = BridgeLedger(sql).apply { initialize() }
                BridgeEngine(ledger, LocalBridgeVault(File(directory, "pairing.encrypted")), BridgeApi(foreground = foreground::get),
                    foreground::get).also { opened = it }
            }
            engine = ready
            val state = withContext(Dispatchers.IO) { ready.view() }
            view = state
            origin = state.local.origin?.value ?: BridgeSandboxOrigin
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

    fun launchBridge(force: Boolean = false, poll: Boolean = false, action: suspend (BridgeEngine) -> BridgeView) {
        val ready = engine ?: return
        val old = command
        if (old != null && !force) return
        if (force) old?.cancel()
        lateinit var thisJob: Job
        thisJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                old?.join()
                issue = null
                val result = withContext(Dispatchers.IO) { action(ready) }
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
        if (!active || engine == null || view?.enabled != true) return@LaunchedEffect
        launchBridge { it.view() }
        while (true) {
            delay(1000)
            tick = android.os.SystemClock.elapsedRealtime()
            if (tick >= nextDue) launchBridge(poll = true) { it.syncOnce() }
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
                launchBridge { it.pair(requested, token, code) }
            }
            BridgeConfirm.Rotate -> launchBridge { it.rotate() }
            BridgeConfirm.Revoke -> launchBridge { it.revoke() }
            BridgeConfirm.Forget -> launchBridge(force = true) { it.forgetLocal() }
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
                    Text("独立模拟数据。连接仅在此页位于前台时运行。")
                    if (snapshot != null) {
                        Text("本机模拟点数 ${snapshot.local.points} · 版本 ${snapshot.local.version}")
                        Text("待补发回执 ${snapshot.pending} 条 · 设备 ${snapshot.local.id.toString().take(8)}")
                        Text(if (snapshot.paired) "已储存测试设备授权 · 到期 ${snapshot.expires}" else "离线 · 需要测试站令牌和一次性配对码")
                        snapshot.observed?.let { state ->
                            Text("最近读到的站点快照 ${state.points} · 版本 ${state.version} · ${if (state.online) "在线" else "离线"}")
                        }
                        snapshot.last?.let { record ->
                            Text("本机记录 ${record.receipt.status.label} · ${if (record.pending) "等待回执" else "站点已确认"}")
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
                            Text(if (snapshot.enabled) "允许当前页前台同步" else "站点同步关闭")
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
