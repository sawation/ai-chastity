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
internal fun ChatContinuityDialog(current: ChatContinuity, onClose: () -> Unit, onSave: (ChatContinuity) -> Unit) {
    var enabled by remember { mutableStateOf(current.enabled) }
    var condensed by remember { mutableStateOf(current.condensedRole) }
    var examples by remember { mutableStateOf(current.examples) }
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
                    Switch(checked = examples, onCheckedChange = { examples = it })
                    Text("参考相关的本机风格示例")
                }
                Row {
                    Switch(checked = condensed, onCheckedChange = { condensed = it })
                    Text("精简安全角色投影（仅常驻身份、人格和语言）")
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(10, 20, 40, 60).forEach { value ->
                        FilterChip(selected = count == value, onClick = { rounds = value.toString() }, label = { Text("$value") })
                    }
                }
                OutlinedTextField(rounds, { rounds = it.filter(Char::isDigit).take(2) }, label = { Text("近期轮数（1–60）") })
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(6000, 12000, 22000, 32000).forEach { value ->
                        FilterChip(selected = budget == value, onClick = { tokens = value.toString() }, label = { Text("$value") })
                    }
                }
                OutlinedTextField(tokens, { tokens = it.filter(Char::isDigit).take(5) }, label = { Text("输入 tokens（估算，2000–32000）") })
                Text("这是应用的输入上限。服务实际限制取决于已选模型；图片及输出用量以服务返回为准。")
            }
        },
        confirmButton = {
            TextButton(enabled = count != null && budget != null, onClick = {
                if (count != null && budget != null) onSave(ChatContinuity(enabled, count, budget, examples, condensed))
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}
