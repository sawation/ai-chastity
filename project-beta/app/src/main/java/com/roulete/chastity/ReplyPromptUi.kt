package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

internal data class OpenReplyPrompt(val label: String, val snapshot: ReplyPromptSnapshot?)

@Composable
internal fun ReplyPromptDialog(view: OpenReplyPrompt, export: (ReviewedDocument) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var format by remember(view) { mutableStateOf(ReviewedDocumentType.Text) }
    var query by remember(view) { mutableStateOf("") }
    var confirmCopy by remember(view) { mutableStateOf(false) }
    var confirmExport by remember(view) { mutableStateOf(false) }
    var notice by remember(view) { mutableStateOf<String?>(null) }
    val doc = remember(view, format) { view.snapshot?.reviewedDocument(format) }
    if (doc != null && (confirmCopy || confirmExport)) {
        val copying = confirmCopy
        fun dismiss() { confirmCopy = false; confirmExport = false }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(if (copying) "复制脱敏记录？" else "导出脱敏记录？") },
            text = { Text("将${if (copying) "复制" else "导出"}当前格式的完整脱敏快照。搜索只影响显示。") },
            confirmButton = {
                TextButton(onClick = {
                    dismiss()
                    if (copying) {
                        notice = if (copyReviewedDocument(context, doc.text)) "已复制脱敏记录。" else "无法访问剪贴板。"
                    } else export(doc)
                }) { Text("确认") }
            },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("取消") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(view.label) },
        text = {
            if (doc == null) Text("没有此版本的请求快照。旧消息、未保存的记录和已清理的记录无法复原。")
            else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = format != ReviewedDocumentType.Text, onClick = { format = ReviewedDocumentType.Text }) { Text("采集文本") }
                    TextButton(enabled = format != ReviewedDocumentType.Json, onClick = { format = ReviewedDocumentType.Json }) { Text("格式化 JSON") }
                }
                OutlinedTextField(value = query, onValueChange = { query = it.take(160) }, label = { Text("搜索这份快照") }, singleLine = true)
                if (query.isNotBlank()) Text("匹配 ${doc.search(query).size} 行", style = MaterialTheme.typography.labelSmall)
                Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState())) {
                    Text(if (query.isBlank()) doc.text else doc.search(query).joinToString("\n").ifEmpty { "没有匹配。" },
                        style = MaterialTheme.typography.bodySmall)
                }
                notice?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
        dismissButton = {
            if (doc != null) Row {
                TextButton(onClick = { confirmCopy = true }) { Text("复制") }
                TextButton(onClick = { confirmExport = true }) { Text("导出") }
            }
        },
    )
}
