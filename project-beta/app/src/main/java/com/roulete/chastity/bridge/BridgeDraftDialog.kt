package com.roulete.chastity.bridge

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@Composable
internal fun BridgeDraftDialog(
    onCreate: (BridgeDraftRequest, () -> Boolean) -> BridgeDraftResult,
    onOpenTasks: () -> Unit,
    onClose: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val gate = remember { AtomicReference<Any?>(null) }
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var permit by remember { mutableStateOf<Any?>(null) }
    var title by remember { mutableStateOf(BridgeOrdinaryTitles.keys.first()) }
    var confirming by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<BridgeDraftResult?>(null) }
    var storeFailed by remember { mutableStateOf(false) }
    fun revoke() {
        gate.set(null)
        permit = null
        confirming = false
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

    fun submit() {
        val ticket = permit ?: return
        val now = Instant.now()
        confirming = false
        storeFailed = false
        outcome = try {
            onCreate(BridgeDraftRequest(BridgeDraftNamespace, UUID.randomUUID(), UUID.randomUUID(), title,
                now, now.plusSeconds(120))) { gate.get() === ticket }
        } catch (_: Exception) {
            storeFailed = true
            null
        }
    }

    AlertDialog(
        onDismissRequest = { if (confirming) confirming = false else { revoke(); onClose() } },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("添加普通任务草稿") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirming) {
                    Text("在现有任务表中添加「$title」？草稿奖励为 0，等待独立审核。")
                } else {
                    Text("只允许从本机添加普通学习或运动草稿。关闭页面后授权失效。")
                    if (permit == null) Text("本页写授权关闭。")
                    else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BridgeOrdinaryTitles.keys.forEach { choice ->
                            FilterChip(selected = title == choice, onClick = { title = choice }, label = { Text(choice) })
                        }
                    }
                    if (storeFailed) Text("数据库写入失败，任务与回执均未提交。")
                    outcome?.let {
                        Text(when (it.status) {
                            BridgeDraftStatus.Saved -> "已保存到原任务页 · 回执 ${it.receipt?.operationId}"
                            BridgeDraftStatus.Denied -> "本页没有写权限，或当前设置禁止新增任务。"
                            BridgeDraftStatus.Invalid -> "请求不在普通草稿范围内。"
                            BridgeDraftStatus.Expired -> "本次确认已过期。"
                            BridgeDraftStatus.Conflict -> "操作标识冲突。"
                            BridgeDraftStatus.Declined, BridgeDraftStatus.Unavailable, BridgeDraftStatus.Stale -> "草稿未保存。"
                        })
                        if (it.status == BridgeDraftStatus.Saved) TextButton(onClick = { revoke(); onOpenTasks() }) {
                            Text("查看原任务页")
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                confirming -> TextButton(enabled = active && permit != null, onClick = ::submit) { Text("确认添加") }
                permit == null -> TextButton(enabled = active, onClick = { permit = Any().also(gate::set) }) {
                    Text("授权本页新增草稿")
                }
                else -> {
                    TextButton(enabled = active, onClick = { confirming = true }) { Text("添加") }
                    TextButton(onClick = ::revoke) { Text("撤销授权") }
                }
            }
        },
        dismissButton = { TextButton(onClick = { if (confirming) confirming = false else { revoke(); onClose() } }) {
            Text(if (confirming) "取消" else "返回")
        } },
    )
}
