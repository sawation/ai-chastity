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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

internal data class OpenReplyPrompt(val label: String, val snapshot: ReplyPromptSnapshot?)

@Composable
internal fun ReplyPromptDialog(view: OpenReplyPrompt, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(view.label) },
        text = {
            val record = view.snapshot
            if (record == null) {
                Text("没有此版本的请求快照。旧消息、未保存的记录和已清理的记录无法复原。")
            } else {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val time = DateFormat.getDateTimeInstance().format(Date(record.sentAt))
                    Text("ChatGPT SIWC · ${record.model ?: "模型标识已隐藏"} · $time")
                    Text("请求 ${record.requestId}")
                    Text(listOfNotNull(record.pack, record.effort?.let { "推理级别 $it" }).joinToString(" · "))
                    val status = when (record.outcome) {
                        PromptWireOutcome.Completed -> "响应已完成"
                        PromptWireOutcome.HttpFailure -> "服务端拒绝或返回错误"
                        PromptWireOutcome.Unfinished -> "请求未完成"
                        PromptWireOutcome.Cancelled -> "请求已取消"
                    }
                    Text(listOfNotNull(status, record.httpStatus?.let { "HTTP $it" }, "${record.elapsedMillis} 毫秒").joinToString(" · "))
                    val parts = record.messages.flatMap { it.parts }
                    Text("${parts.sumOf { it.characters }} / ${record.limit} 字符 · 逐段估算 ${parts.sumOf { it.tokens }} tokens")
                    val usage = record.usage
                    Text(if (usage == null) "接口未提供实际用量" else
                        "实际 tokens · 输入 ${usage.input ?: "未提供"} · 输出 ${usage.output ?: "未提供"} · 合计 ${usage.total ?: "未提供"}")
                    record.messages.forEachIndexed { index, message ->
                        Text(
                            "${index + 1} · ${message.role.name.lowercase()}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        message.parts.forEach { part ->
                            Text("${part.name} · ${part.characters} 字符 · 约 ${part.tokens} tokens",
                                style = MaterialTheme.typography.labelLarge)
                            Text(part.preview ?: if (part.kind == "image") "仅保留附件元信息" else "正文已隐藏")
                        }
                    }
                    if (record.skipped.isNotEmpty()) Text("取舍记录", style = MaterialTheme.typography.titleSmall)
                    record.skipped.forEach { Text("${it.name} · ${it.reason}") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
