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
    var claimed by remember { mutableStateOf<BridgeDraftRequest?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var created by remember { mutableStateOf(false) }

    fun revoke() {
        gate.set(null)
        permit = null
        job?.cancel()
        claimed = null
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

    suspend fun exchange(allowed: () -> Boolean, claim: Boolean) = withSandboxDraftEngine(context, allowed) { engine ->
        val dao = BetalockerDatabase.get(context).dao()
        engine.claimSandboxDraft(allowed,
            pending = { dao.pendingBridgeDraftReceipts(it.toString()) },
            delivered = { device, receipt, at -> dao.acknowledgeBridgeDraftReceipt(receipt.operationId, device.toString(), at) },
            claim = claim)
    }

    fun fetch(claim: Boolean) = runAction(if (claim) "正在补发回执并领取…" else "正在核对待发送回执…") { allowed ->
        val result = exchange(allowed, claim)
        if (allowed()) {
            claimed = result
            message = when {
                !claim -> "已核对本机待发回执。可在沙盒按操作 ID 查询。"
                result == null -> "沙盒没有等待确认的任务。"
                else -> "已领取，等待你确认。"
            }
        }
    }

    fun save(draft: BridgeDraftRequest) = runAction("正在保存到原任务页…") { allowed ->
        val result = withSandboxDraftEngine(context, allowed) { engine ->
            engine.confirmSandboxDraft(draft, allowed) { request, permitted ->
                // Commit and publish via the existing main-thread AppStore entry.
                withContext(Dispatchers.Main.immediate) { currentCreate(request, permitted) }
            }
        }
        if (allowed()) {
            message = when (result.status) {
                BridgeDraftStatus.Saved -> "已保存，等待发送回执。操作 ID：${draft.operationId}"
                BridgeDraftStatus.Denied -> "本页授权或当前任务设置不允许保存。"
                BridgeDraftStatus.Invalid -> "该任务不符合普通学习或运动范围。"
                BridgeDraftStatus.Expired -> "任务已过期，请重新领取。"
                BridgeDraftStatus.Conflict -> "操作标识冲突，未新增任务。"
            }
            claimed = null
            if (result.status == BridgeDraftStatus.Saved) {
                created = true
                val id = draft.operationId
                message = try {
                    exchange(allowed, false)
                    "已保存，沙盒已确认回执。操作 ID：$id"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (blocked: BridgeException) {
                    "已保存，沙盒回执尚未确认。操作 ID：$id\n${blocked.issue.label}"
                } catch (_: Exception) {
                    "已保存，沙盒回执尚未确认。操作 ID：$id"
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
                message?.let { Text(it) }
                claimed?.let { draft ->
                    val fields = checkNotNull(draft.sandbox)
                    Text(draft.title)
                    if (fields.details.isNotEmpty()) Text(fields.details)
                    val category = if (fields.category == "study") "学习" else "运动"
                    val schedule = if (fields.schedule == "daily") "每日" else "一次性"
                    Text("$category · $schedule")
                    fields.dueAt?.let { Text("截止 $it") }
                    Text("本次领取有效至 ${draft.expiresAt}")
                    TextButton(enabled = job == null, onClick = { claimed = null; message = "未保存。可重新领取，或等待过期。" }) {
                        Text("暂不保存")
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
                draft != null -> TextButton(enabled = job == null, onClick = { save(draft) }) { Text("确认保存并发送回执") }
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
