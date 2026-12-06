package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ChatLocalToolsDialog(
    tools: ChatLocalTools,
    memory: MemoryRepository?,
    selectedPractice: StudyPractice?,
    onPractice: (StudyPractice?) -> Unit,
    onDismiss: () -> Unit,
) {
    val available = tools.available(memoryUnlocked = memory != null)
    val scope = rememberCoroutineScope()
    var approved by remember(tools, memory) { mutableStateOf<List<RoleMemoryFact>?>(null) }
    var memoryLoading by remember(tools, memory) { mutableStateOf(false) }
    var memoryError by remember(tools, memory) { mutableStateOf(false) }
    var proposal by remember(tools) { mutableStateOf<FocusProposal?>(null) }
    var seconds by remember(tools) { mutableStateOf(tools.remainingSeconds()) }

    LaunchedEffect(tools) {
        while (isActive) {
            seconds = tools.remainingSeconds()
            delay(1_000L)
        }
    }

    val pending = proposal
    if (pending != null) {
        fun cancel() { tools.cancel(pending); proposal = null }
        AlertDialog(
            onDismissRequest = ::cancel,
            title = { Text(pending.change.label + "？") },
            text = { Text("计时只在这个聊天会话内显示。") },
            confirmButton = {
                TextButton(onClick = {
                    tools.confirm(pending)
                    seconds = tools.remainingSeconds()
                    proposal = null
                }) { Text("确认") }
            },
            dismissButton = { TextButton(onClick = ::cancel) { Text("取消") } },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本地工具") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ChatLocalTool.StudyPractice in available) {
                    Text(ChatLocalTool.StudyPractice.label, style = MaterialTheme.typography.titleSmall)
                    Text(selectedPractice?.let { "下次发送会附上：${it.label}" } ?: "选择要附在下次消息中的固定练习。")
                    StudyPractice.entries.forEach { practice ->
                        TextButton(onClick = { onPractice(practice) }) { Text("下次附上${practice.label}") }
                    }
                    if (selectedPractice != null) TextButton(onClick = { onPractice(null) }) { Text("移除本次练习") }
                }
                if (ChatLocalTool.ApprovedMemory in available) {
                    Text(ChatLocalTool.ApprovedMemory.label, style = MaterialTheme.typography.titleSmall)
                    TextButton(enabled = !memoryLoading, onClick = {
                        memoryLoading = true
                        memoryError = false
                        scope.launch {
                            try {
                                approved = withContext(Dispatchers.IO) { tools.approvedMemory(memory) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                approved = null
                                memoryError = true
                            } finally {
                                memoryLoading = false
                            }
                        }
                    }) { Text("查看已确认的固定资料") }
                    if (memoryError) Text("无法读取当前档案。")
                    approved?.let { facts ->
                        if (facts.isEmpty()) Text("暂无已确认资料。")
                        facts.forEach { Text(it.wording) }
                    }
                }
                if (ChatLocalTool.FocusTimer in available) {
                    Text(ChatLocalTool.FocusTimer.label, style = MaterialTheme.typography.titleSmall)
                    if (seconds > 0) {
                        Text("剩余 ${seconds / 60} 分 ${seconds % 60} 秒")
                        TextButton(onClick = { proposal = tools.propose(FocusChange.Stop) }) { Text(FocusChange.Stop.label) }
                    } else {
                        listOf(FocusChange.FiveMinutes, FocusChange.FifteenMinutes).forEach { change ->
                            TextButton(onClick = { proposal = tools.propose(change) }) { Text(change.label) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
