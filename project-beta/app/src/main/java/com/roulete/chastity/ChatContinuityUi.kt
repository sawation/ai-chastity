package com.roulete.chastity

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

@Composable
internal fun ChatContinuityDialog(current: ChatContinuity, onClose: () -> Unit, exactSource: Boolean = false, onSave: (ChatContinuity) -> Unit) {
    var enabled by remember { mutableStateOf(current.enabled) }
    var condensed by remember { mutableStateOf(current.condensedRole) }
    var examples by remember { mutableStateOf(current.examples) }
    var summary by remember { mutableStateOf(current.earlierSummary) }
    var traceState by remember { mutableStateOf(current.traceState) }
    var legacyProjection by remember { mutableStateOf(current.legacyRoleProjection) }
    var rounds by remember { mutableStateOf(current.rounds.toString()) }
    var tokens by remember { mutableStateOf(current.inputTokens.toString()) }
    val count = rounds.toIntOrNull()?.takeIf { it in 1..60 }
    val budget = tokens.toIntOrNull()?.takeIf { it in 2000..32000 }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("会话连续与输入预算") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row {
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                    Text("发送当前会话的近期对话")
                }
                Text("关闭后只发当前消息和已分别启用的资料。临时聊天的历史只在当前页面内。旧设备记录不会自动发送。")
                Row {
                    Switch(checked = enabled && summary, enabled = enabled, onCheckedChange = { summary = it })
                    Text("发送同会话相关的较早用语摘录")
                }
                Text("默认关闭。开启后在本机摘录至多两句相关旧话，不改写近期对话或保存为记忆。")
                Row {
                    Switch(checked = enabled && traceState, enabled = enabled, onCheckedChange = { traceState = it })
                    Text("在当前会话启用本机动态状态")
                }
                Text("只依据本次发送的同会话近期对话，诊断可看理由。切会话时关闭。")
                if (exactSource) Text("完整角色使用原文内嵌示例。此预算与实验预算独立。")
                else {
                Row {
                    Switch(checked = examples, onCheckedChange = { examples = it })
                    Text("参考相关的本机风格示例")
                }
                Row {
                    Switch(checked = condensed, onCheckedChange = { condensed = it })
                    Text("精简角色（仅常驻身份、人格和语言）")
                }
                Row {
                    Switch(checked = legacyProjection, onCheckedChange = { legacyProjection = it })
                    Text("使用上一版短角色投影做对照")
                }
                Text("默认使用通过原稿校验的角色正文及安全选段；缺少原版社交意图，明确使用项目模块。")
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(10, 20, 40, 60).forEach { value ->
                        FilterChip(selected = count == value, onClick = { rounds = value.toString() }, label = { Text("$value") })
                    }
                }
                OutlinedTextField(rounds, { rounds = it.filter(Char::isDigit).take(2) }, label = { Text("近期轮数（1–60）") })
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    (DialogueInputPresets + 16000).distinct().sorted().forEach { value ->
                        FilterChip(selected = budget == value, onClick = { tokens = value.toString() }, label = { Text("$value") })
                    }
                }
                OutlinedTextField(tokens, { tokens = it.filter(Char::isDigit).take(5) }, label = { Text("输入 tokens（估算，2000–32000）") })
                Text("这是本机估算的输入上限。计划另留 $DialoguePlanningOutputReserve tokens 给输出。服务端上限未知，实际用量以服务返回为准。")
            }
        },
        confirmButton = {
            TextButton(enabled = count != null && budget != null, onClick = {
                if (count != null && budget != null) onSave(ChatContinuity(enabled, count, budget, examples, condensed, summary, legacyProjection, enabled && traceState))
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}
