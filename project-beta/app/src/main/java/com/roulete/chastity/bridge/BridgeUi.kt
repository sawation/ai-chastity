package com.roulete.chastity.bridge

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings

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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.roulete.chastity.BuildConfig
import com.roulete.chastity.BetalockerDatabase
import com.roulete.chastity.readLabBytes
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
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
    Saving("确认省电同步", "允许 Android 在联网时按所选周期调度全局同步，实际可能晚于设定时间。重启后可继续。"),
    Live("启动前台服务", "确认后使用持续通知运行全局同步。较短周期可能触发站点限流。退出页面可以继续，停止或系统结束后必须手动启动。"),
}

@Composable
internal fun BridgeSimulatorDialog(
    onCreateDraft: (BridgeDraftRequest, () -> Boolean) -> BridgeDraftResult,
    onOpenTasks: () -> Unit,
    onClose: () -> Unit,
) {
    var route by remember { mutableStateOf(BridgePage.Home) }
    var section by remember { mutableStateOf(BridgeSection.Tools) }
    var showDraft by remember { mutableStateOf(false) }
    if (showDraft) {
        BridgeDraftDialog(onCreateDraft, onOpenTasks) { showDraft = false }
        return
    }
    var showSandboxDraft by remember { mutableStateOf(false) }
    if (showSandboxDraft) {
        BridgeSandboxDraftDialog(onCreateDraft, onOpenTasks, section) { showSandboxDraft = false }
        return
    }
    var showLocalRead by remember { mutableStateOf(false) }
    if (showLocalRead) {
        BridgeLocalReadDialog(onClose = { showLocalRead = false })
        return
    }
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val page = remember(lifecycle) { BridgePageVisibility(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var active by remember { mutableStateOf(page.isResumed()) }
    var engine by remember { mutableStateOf<BridgeEngine?>(null) }
    var view by remember { mutableStateOf<BridgeView?>(null) }
    var command by remember { mutableStateOf<Job?>(null) }
    var pageFailures by remember { mutableIntStateOf(0) }
    var pagePollDue by remember { mutableLongStateOf(0L) }
    var issue by remember { mutableStateOf<BridgeIssue?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<BridgeSyncSettings?>(null) }
    var summary by remember { mutableStateOf<BridgeSummary?>(null) }
    var worker by remember { mutableStateOf<String?>(null) }
    var wallTime by remember { mutableStateOf(Instant.now()) }
    var origin by remember { mutableStateOf(BridgeSandboxOrigin) }
    var siteToken by remember { mutableStateOf("") }
    var pairingCode by remember { mutableStateOf("") }
    var importedSite by remember { mutableStateOf<BridgeSealedSiteToken?>(null) }
    var offer by remember { mutableStateOf<BridgeProvisioning?>(null) }
    var pendingOfferText by remember { mutableStateOf<String?>(null) }
    var stagingFile by remember { mutableStateOf(false) }
    var checkingFixture by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<BridgeConfirm?>(null) }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    page.resume()
                    active = true
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    page.pause(); active = false
                    command?.cancel()
                    siteToken = ""; pairingCode = ""; importedSite = null; confirm = null
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            page.pause()
            command?.cancel()
            lifecycle.removeObserver(observer)
        }
    }

    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        note = if (granted) "已允许通知。请点击启动并确认。" else "通知权限关闭，前台服务未启动。"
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
                if (active && route == BridgePage.Pair && offer === expected && BridgeOrigin.parse(origin) == expected.origin) {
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
                val meter = BridgeTrafficMeter()
                BridgeEngine(ledger, LocalBridgeVault(File(directory, "pairing.encrypted")),
                    BridgeApi(meter = meter, foreground = page::isResumed),
                    page::isResumed, serial = bridgeSyncLock, meter = meter, business = AndroidBridgeBusiness(context)).also { opened = it }
            }
            engine = ready
            val state = withContext(Dispatchers.IO) { ready.view() }
            view = state
            origin = state.local.origin?.value ?: BridgeSandboxOrigin
            if (state.settings.mode == BridgeMode.Saving && state.background.lease != null) withContext(Dispatchers.IO) {
                try {
                    BridgePlatformScheduler.reconcile(context, ready::scheduledJob)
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
        reconcile: Boolean = false,
        startLive: Boolean = false,
        pagePoll: Boolean = false,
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
                val snapshotGeneration = view?.generation
                val result = withContext(Dispatchers.IO) {
                    val after = action(ready)
                    if (reconcile || (after.background.lease == null && hadBackground)) {
                        withContext(NonCancellable) {
                            try {
                                BridgePlatformScheduler.reconcile(context, ready::scheduledJob)
                                after
                            } catch (_: Exception) {
                                after.copy(issue = after.issue ?: BridgeIssue.Schedule)
                            }
                        }
                    } else after
                }
                view = result
                if (!result.paired || result.generation != snapshotGeneration) {
                    summary = null
                    BridgeInboxAlerts.update(context, 0)
                }
                issue = result.issue
                if (pagePoll) {
                    pageFailures = if (result.issue == BridgeIssue.Temporary) (pageFailures + 1).coerceAtMost(4) else 0
                    pagePollDue = SystemClock.elapsedRealtime() + bridgePagePollDelay(pageFailures)
                }
                if (startLive && result.issue == null) {
                    val lease = result.background.lease
                    if (lease != null) {
                        try {
                            // stopService is asynchronous. Let the previous session release
                            // ownership on the main looper, then recheck foreground consent.
                            kotlinx.coroutines.withTimeoutOrNull(2_000) {
                                while (BridgeLiveSession.isStopping()) delay(50)
                            }
                            check(page.isResumed())
                            BridgeLiveSession.start(context, lease)
                        } catch (_: Exception) {
                            withContext(NonCancellable + Dispatchers.IO) { ready.stopAutomation(lease) }
                            issue = BridgeIssue.Schedule
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                issue = BridgeIssue.Storage
                if (pagePoll) pagePollDue = SystemClock.elapsedRealtime() + 90_000
            } finally { if (command === thisJob) command = null }
        }
        command = thisJob
        thisJob.start()
    }

    LaunchedEffect(engine, active) {
        val ready = engine ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        var seconds = 0
        while (true) {
            wallTime = Instant.now()
            if (seconds % 3 == 0 && command == null) {
                val updated = withContext(Dispatchers.IO) { ready.view() }
                if (command == null) {
                    if (updated.run.success != view?.run?.success && updated.run.success != null) issue = null
                    view = updated
                }
                worker = if (updated.settings.mode == BridgeMode.Saving) withContext(Dispatchers.IO) {
                    BridgePlatformScheduler.status(context)
                } else null
                summary = withContext(Dispatchers.IO) {
                    if (!updated.paired || BridgeSoftwareRuntime.status(context) != BridgeSoftwareStatus.Available) null else runCatching {
                        val dao = BetalockerDatabase.get(context).dao()
                        val rights = BridgeAccess(dao, updated.generation)
                        val last = dao.recentBusinessCalls(updated.generation).firstOrNull()
                        BridgeSummary(rights.pending().size, last?.let {
                            val label = BusinessScope.entries.firstOrNull { s -> s.name == it.scope }?.label ?: "业务"
                            "$label · ${businessResult(it.result)}"
                        }, rights.paused(), dao.pendingBridgeDraftReceipts(updated.local.id.toString()).count {
                            dao.businessRow("call:${it.operationId}")?.pairing == updated.generation
                        })
                    }.getOrNull()
                }
            }
            val current = view
            val session = page.current()
            if (current != null && session != null && current.enabled && !bridgeOtherAutomation(current) &&
                current.expires?.isAfter(wallTime) == true && current.retryAt?.isAfter(wallTime) != true &&
                confirm == null && !stagingFile && SystemClock.elapsedRealtime() >= pagePollDue) {
                launchBridge(pagePoll = true) {
                    it.syncOnce(pageResumed = { page.allows(session) }, serviceRunning = BridgeLiveSession::isRunning)
                }
            }
            seconds += 1
            delay(1000)
        }
    }

    fun closePage() {
        page.pause()
        command?.cancel()
        onClose()
    }

    fun applySettings(settings: BridgeSyncSettings) {
        BridgeLiveSession.stop(context)
        launchBridge(force = true, reconcile = true) { ready ->
            ready.configure(settings)
        }
        draft = null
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
                BridgeLiveSession.stop(context)
                launchBridge(force = true, reconcile = true) { it.pair(requested, token, code) }
            }
            BridgeConfirm.Rotate -> launchBridge(force = true) { it.rotate() }
            BridgeConfirm.Revoke -> {
                BridgeLiveSession.stop(context)
                launchBridge(force = true, reconcile = true) { it.revoke() }
            }
            BridgeConfirm.Forget -> {
                BridgeLiveSession.stop(context)
                launchBridge(force = true, reconcile = true) { it.forgetLocal() }
            }
            BridgeConfirm.Saving -> { (draft ?: view?.settings)?.let(::applySettings); route = BridgePage.Home }
            BridgeConfirm.Live -> {
                val next = draft ?: view?.settings ?: return
                BridgeLiveSession.stop(context)
                launchBridge(force = true, reconcile = true, startLive = true) { ready ->
                    val saved = ready.configure(next)
                    if (saved.issue != null) saved else ready.authorizeLive()
                }
                route = BridgePage.Home
                draft = null
            }
        }
    }

    val snapshot = view
    val pending = confirm
    val busy = command != null || stagingFile
    val retryAt = snapshot?.retryAt?.takeIf { it.isAfter(wallTime) }
    val visibleIssue = issue ?: snapshot?.issue
    fun leaveSubpage() {
        siteToken = ""; pairingCode = ""; importedSite = null; offer = null; pendingOfferText = null
        draft = null
        route = if (route == BridgePage.Pair) BridgePage.Advanced else BridgePage.Home
    }
    fun selectMode(mode: BridgeMode) {
        val saved = snapshot?.settings ?: return
        if (mode == BridgeMode.Manual) {
            BridgeLiveSession.stop(context)
            launchBridge(force = true, reconcile = true) { ready ->
                ready.allowConnection(false)
                ready.configure(saved.copy(mode = BridgeMode.Manual, seconds = 0))
            }
            draft = null
            return
        }
        val options = draft ?: saved
        draft = if (options.mode == mode) options else options.copy(mode = mode, seconds = mode.defaultSeconds)
        when {
            snapshot.paired.not() -> route = BridgePage.Pair
            mode == BridgeMode.Saving -> confirm = BridgeConfirm.Saving
            BridgeLiveSession.canNotify(context) -> confirm = BridgeConfirm.Live
            Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED -> notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    fun showBusiness(which: BridgeSection) {
        section = which
        page.pause()
        command?.cancel()
        showSandboxDraft = true
    }
    if (route == BridgePage.Home && pending == null) {
        BridgeHome(snapshot,wallTime,BridgeLiveSession.isRunning(snapshot?.background?.lease),worker,summary,
            bridgePagePollDelay(pageFailures) / 1000,visibleIssue,note,active && !busy && snapshot != null,
            open = { target ->
                if (target == BridgePage.Interval) {
                    val saved = snapshot?.settings ?: BridgeSyncSettings()
                    draft = if (saved.mode == BridgeMode.Manual) saved.copy(mode = BridgeMode.Live,seconds = 3) else saved
                }
                route = target
            }, section = ::showBusiness, select = ::selectMode,
            manual = { launchBridge { it.syncOnce(explicit = true) } }, close = ::closePage)
        return
    }
    val secret = route == BridgePage.Pair
    AlertDialog(
        onDismissRequest = { if (pending == null) leaveSubpage() else confirm = null },
        properties = DialogProperties(securePolicy = if (secret) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
        title = { Text(pending?.title ?: when (route) {
            BridgePage.Pair -> "设备配对与凭证"
            BridgePage.Interval -> "全局同步间隔"
            else -> "高级设置与诊断"
        }) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                visibleIssue?.let { Text(it.label, color = MaterialTheme.colorScheme.error) }
                if (pending != null) {
                    Text(pending.help)
                    Text(if (pending == BridgeConfirm.Pair) origin.trim() else snapshot?.local?.origin?.value.orEmpty())
                } else {
                    when (route) {
                        BridgePage.Pair -> {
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
                        }
                        BridgePage.Interval -> {
                            val settings = draft ?: BridgeSyncSettings(BridgeMode.Live,3)
                            BridgeOptions(BridgeMode.entries.filter { it != BridgeMode.Manual }, settings.mode, { it.label }, active) {
                                draft = settings.copy(mode = it, seconds = it.defaultSeconds)
                            }
                            if (settings.mode != BridgeMode.Manual) {
                                BridgeOptions(settings.mode.intervals, settings.seconds, ::bridgeIntervalLabel, active) {
                                    draft = settings.copy(seconds = it)
                                }
                            }
                            if (settings.mode.usesService) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Switch(checked = settings.adaptive, enabled = active, onCheckedChange = {
                                        draft = settings.copy(adaptive = it)
                                    })
                                    Text("空闲或电量低时降频")
                                }
                                if (settings.adaptive) {
                                    Text("空闲阈值")
                                    BridgeOptions(listOf(60, 180, 300), settings.idleSeconds, ::bridgeIntervalLabel, active) {
                                        draft = settings.copy(idleSeconds = it)
                                    }
                                    Text("低电量阈值")
                                    BridgeOptions(listOf(15, 25, 35), settings.lowBattery, { "$it%" }, active) {
                                        draft = settings.copy(lowBattery = it)
                                    }
                                    Text("降频目标间隔")
                                    BridgeOptions(listOf(60, 180, 600, 1800), settings.slowSeconds, ::bridgeIntervalLabel, active) {
                                        draft = settings.copy(slowSeconds = it)
                                    }
                                }
                            }
                            Text("实时和均衡须启动前台服务。实际周期间隔还取决于请求耗时、系统和限流。")
                            TextButton(enabled = !busy && active, onClick = { selectMode(settings.mode) }) { Text("应用并开启后台同步") }
                        }
                        else -> {
                            TextButton(onClick = { route = BridgePage.Pair }) { Text("设备配对与凭证") }
                            TextButton(onClick = { route = BridgePage.Interval }) { Text("全局同步间隔") }
                            Text("业务授权单独管理。下方为旧模拟账本，不代表 Beta 余额。")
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
                                val saved = snapshot.settings
                                val workerOn = saved.mode == BridgeMode.Saving && snapshot.background.lease != null
                                val grantValid = snapshot.expires?.isAfter(wallTime) == true
                                Text("业务队列 · ${snapshot.run.businessStatus} · 上次检查 ${snapshot.run.checked?.localLabel() ?: "暂无"}")
                                Text("最近失败 ${snapshot.run.failure?.localLabel() ?: "暂无"} · ${snapshot.run.lastError?.label.orEmpty()}")
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Switch(checked = snapshot.enabled, enabled = active && !busy && (snapshot.enabled || grantValid),
                                        onCheckedChange = { value ->
                                            pagePollDue = 0L
                                            launchBridge { it.allowConnection(value) }
                                        })
                                    Text("仅在 App 内自动同步（独立选项）")
                                }
                                Text("该选项仅在 Bridge 页面可见时生效。有后台调度时不重复轮询。关闭它不会停用后台业务。")
                                snapshot.background.lastAttempt?.let { time ->
                                    Text("最近自动同步 $time · ${snapshot.background.lastIssue?.label ?: "完成检查"}")
                                }
                                if (visibleIssue == BridgeIssue.Schedule && workerOn) {
                                    TextButton(enabled = active && !busy, onClick = { launchBridge(reconcile = true) { it.view() } }) {
                                        Text("重新安排后台任务")
                                    }
                                }
                                retryAt?.let { Text("站点限流 · 最早可在 $it 重试（UTC）") }
                                Row {
                                    TextButton(enabled = active && grantValid && !busy && retryAt == null, onClick = {
                                        launchBridge { it.syncOnce(explicit = true) }
                                    }) { Text("同步一次") }
                                    val operation = snapshot.last?.receipt?.operation
                                    TextButton(enabled = active && grantValid && !busy && operation != null && retryAt == null, onClick = {
                                        operation?.let { id -> launchBridge { it.lookup(id) } }
                                    }) { Text("查询最近操作") }
                                }
                                val stats = snapshot.stats
                                if (stats.attempts > 0) {
                                    val percent = stats.successes.toDouble() * 100 / stats.attempts
                                    Text("本机统计 · ${stats.attempts} 次同步 · 成功 ${"%.1f".format(percent)}% · 平均 ${stats.meanMillis} ms")
                                    Text("HTTP 调用 ${stats.httpCalls} 次 · 正文流量估算 ${stats.bodyBytes} 字节，未计请求头及 TLS")
                                    stats.errors.forEach { (error, count) -> Text("${error.label} $count 次") }
                                }
                            } else if (issue == null) Text("正在读取本机模拟数据…")
                            TaskExclusionSummary(context)
                            TextButton(enabled = engine != null && !busy, onClick = {
                                scope.launch {
                                    note = if (withContext(Dispatchers.IO) { runCatching { bridgeOfflineCheck() }.isSuccess })
                                        "离线自检通过：初始 100，相同 +1 只记一次。" else "离线自检未通过。"
                                }
                            }) { Text("离线 SQLite 自检") }
                            if (BuildConfig.ENABLE_DEBUG_TOOLS) {
                                TextButton(enabled = active && !checkingFixture, onClick = {
                                    page.pause()
                                    command?.cancel()
                                    showLocalRead = true
                                }) { Text("本机只读预览") }
                                TextButton(enabled = active && !checkingFixture, onClick = {
                                    page.pause()
                                    command?.cancel()
                                    showDraft = true
                                }) { Text("添加普通任务草稿") }
                                TextButton(enabled = active && command == null, onClick = {
                                    showBusiness(BridgeSection.Tools)
                                }) { Text("手动领取、补发回执与旧草稿授权") }
                                TextButton(enabled = active && !checkingFixture, onClick = {
                                    checkingFixture = true
                                    scope.launch {
                                        try {
                                            note = withContext(Dispatchers.IO) { bridgeV3aOfflineCheck(context) }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            note = "V3A 离线 Room 自检未通过。"
                                        } finally {
                                            checkingFixture = false
                                        }
                                    }
                                }) {
                                    Text(if (checkingFixture) "正在验收独立 Room…" else "V3A 离线 Room 自检")
                                }
                                Text("只使用临时合成任务和测试点数，不连接站点。")
                            }
                        }
                    }
                    note?.let { Text(it) }
                    if (busy) Text("正在处理…")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = pending == null || active, onClick = { if (pending == null) leaveSubpage() else submit(pending) }) {
                Text(if (pending == null) "返回" else "确认")
            }
        },
        dismissButton = {
            if (pending != null) TextButton(onClick = { confirm = null; siteToken = ""; pairingCode = ""; importedSite = null }) { Text("取消") }
        },
    )
}

private fun bridgeOtherAutomation(view: BridgeView): Boolean {
    val lease = view.background.lease ?: return false
    return view.settings.mode == BridgeMode.Saving || BridgeLiveSession.isRunning(lease)
}

@Composable
private fun <T> BridgeOptions(options: List<T>, selected: T, label: (T) -> String, enabled: Boolean, pick: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { value ->
            FilterChip(selected = selected == value, enabled = enabled, onClick = { pick(value) }, label = { Text(label(value)) })
        }
    }
}

private fun bridgeIntervalLabel(seconds: Int) = if (seconds < 60) "${seconds} 秒" else "${seconds / 60} 分钟"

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

@Composable
private fun TaskExclusionSummary(context: android.content.Context) {
    var rows by remember { mutableStateOf<List<TaskDiagnostic>?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    Row {
        TextButton(onClick = {
            scope.launch {
                issue = null
                page = 0
                rows = withContext(Dispatchers.IO) {
                    runCatching {
                        check(BridgeSoftwareRuntime.status(context) == BridgeSoftwareStatus.Available)
                        BetalockerDatabase.get(context).dao().getMissions().map { it.localTaskDiagnostic() }
                    }.getOrNull()
                }
                if (rows == null) issue = "无法读取本机任务，请检查软件配置。"
            }
        }) { Text(if (rows == null) "查看本机任务筛选原因" else "刷新本机任务诊断") }
        if (rows != null) TextButton(onClick = { rows = null }) { Text("收起") }
    }
    issue?.let { Text(it) }
    rows?.let { all ->
        val excluded = all.mapNotNull { it.reason }
        Text("本机记录 ${all.size} · 分类可共享 ${all.size - excluded.size} · 排除 ${excluded.size}")
        if (excluded.isNotEmpty()) Text(excluded.groupingBy { it }.eachCount().entries
            .joinToString(" · ") { "${it.key.label} ${it.value}" })
        Text("只在本机查看，含已完成和归档记录。分类通过后还需任务读取授权。请求可按完成状态、周期或指定任务筛选，每页最多 12 项。truncated=false 只表示该查询没有下一页。")
        val first = page * 8
        all.drop(first).take(8).forEachIndexed { index, diagnostic ->
            Text("${first + index + 1}. ${diagnostic.row}")
        }
        if (all.size > 8) Row {
            TextButton(enabled = page > 0, onClick = { page-- }) { Text("上一页") }
            TextButton(enabled = first + 8 < all.size, onClick = { page++ }) { Text("下一页") }
        }
    }
}
