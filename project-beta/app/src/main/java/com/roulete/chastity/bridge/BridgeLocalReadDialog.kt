package com.roulete.chastity.bridge

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.roulete.chastity.BetalockerDatabase
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BridgeLocalReadDialog(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val grant = remember { BridgeLocalReadGrant() }
    var ticket by remember { mutableStateOf<Any?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    var snapshot by remember { mutableStateOf<BridgeLocalSnapshot?>(null) }
    var selected by remember { mutableStateOf<UUID?>(null) }
    var failed by remember { mutableStateOf(false) }
    var expired by remember { mutableStateOf(false) }
    var elapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }

    fun revoke() {
        grant.revoke()
        ticket = null
        request?.cancel()
        request = null
        snapshot = null
        selected = null
        failed = false
        expired = false
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    resumed = false
                    revoke()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            revoke()
            lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(snapshot) {
        val current = snapshot ?: return@LaunchedEffect
        while (true) {
            elapsed = SystemClock.elapsedRealtime()
            if (!current.isFresh(elapsed)) {
                expired = true
                selected = null
                snapshot = null
                break
            }
            delay(500)
        }
    }

    fun read(current: Any) {
        snapshot = null
        selected = null
        failed = false
        expired = false
        request = scope.launch {
            try {
                val data = withContext(Dispatchers.IO) {
                    grant.read(current) {
                        BridgeLocalReader(BetalockerDatabase.get(context)).read(Instant::now, SystemClock::elapsedRealtime)
                    }
                }
                if (resumed && ticket === current) {
                    elapsed = SystemClock.elapsedRealtime()
                    snapshot = data
                    failed = data == null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (ticket === current) failed = true
            } finally {
                if (ticket === current) request = null
            }
        }
    }

    val data = snapshot
    AlertDialog(
        onDismissRequest = { revoke(); onClose() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("本机只读预览") },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("在本页查看正式余额和符合规则的普通任务草稿。授权随离页或切到后台而撤销，数据只显示在本机。")
                when {
                    ticket == null -> Text("本机读取授权关闭。")
                    request != null -> Text("正在读取本机数据库…")
                    failed -> Text("当前无法读取本机数据库。")
                    expired -> Text("快照已过期。刷新后可查看当前记录。")
                    data == null -> Text("等待本机读取。")
                    !data.isFresh(elapsed) -> Text("快照已过期。刷新后可查看当前记录。")
                    else -> {
                        Text("本机读取时间 · ${data.observedAt}（UTC）")
                        Text(data.getPoints()?.let { "余额 $it Beta 点" } ?: "余额尚未初始化。")
                        when (data.listPointTransactions()) {
                            BridgeLocalTransactions.IndependentProvenanceUnavailable ->
                                Text("流水不可显示：旧账本缺少可验证的独立来源。")
                        }
                        val tasks = data.listTasks()
                        if (tasks.isEmpty()) Text("没有符合规则的任务草稿。")
                        tasks.forEach { task ->
                            TextButton(onClick = { selected = task.alias }) { Text(task.title) }
                        }
                        selected?.let(data::getTask)?.let {
                            Text("${it.category.label}草稿 · ${if (it.completed) "已完成" else "未完成"}")
                        }
                    }
                }
            }
        },
        confirmButton = {
            val authorized = ticket
            if (authorized == null) {
                TextButton(enabled = resumed, onClick = {
                    val current = grant.allow()
                    ticket = current
                    read(current)
                }) { Text("授权本页读取") }
            } else {
                TextButton(enabled = resumed && request == null, onClick = { read(authorized) }) { Text("刷新") }
                TextButton(onClick = ::revoke) { Text("撤销授权") }
            }
        },
        dismissButton = { TextButton(onClick = { revoke(); onClose() }) { Text("返回") } },
    )
}
