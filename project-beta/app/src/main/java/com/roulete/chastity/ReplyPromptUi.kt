package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

internal data class OpenReplyPrompt(val label: String, val snapshot: ReplyPromptSnapshot?)

@Composable
internal fun ReplyPromptDialog(
    view: OpenReplyPrompt,
    export: (ReviewedDocument) -> Unit,
    reveal: suspend (ReplyPromptSnapshot) -> ReplyPromptSnapshot = { it },
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var format by remember(view) { mutableStateOf(ReviewedDocumentType.Text) }
    var query by remember(view) { mutableStateOf("") }
    var confirmCopy by remember(view) { mutableStateOf(false) }
    var confirmExport by remember(view) { mutableStateOf(false) }
    var notice by remember(view) { mutableStateOf<String?>(null) }
    var showBody by remember(view) { mutableStateOf(false) }
    var revealed by remember(view) { mutableStateOf<ReplyPromptSnapshot?>(null) }
    var fields by remember(view) { mutableStateOf(PromptLocalField.entries.toSet()) }
    LaunchedEffect(view, showBody) {
        if (!showBody) return@LaunchedEffect
        val snapshot = view.snapshot ?: return@LaunchedEffect
        try {
            revealed = reveal(snapshot)
            if (revealed?.messages?.none { row -> row.parts.any { it.localText != null } } == true) {
                notice = "本次请求未采集正文。旧记录不会补写。"
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice = "无法在当前作用域解密正文。"
        }
    }
    val exportDoc = remember(view, format) { view.snapshot?.reviewedDocument(format) }
    val doc = remember(view, format, showBody, revealed, fields) {
        if (showBody && revealed != null) revealed?.inspectorDocument(format, revealLocal = true, fields = fields) else exportDoc
    }
    if (exportDoc != null && (confirmCopy || confirmExport)) {
        val copying = confirmCopy
        fun dismiss() { confirmCopy = false; confirmExport = false }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(if (copying) "复制脱敏记录？" else "导出脱敏记录？") },
            text = { Text("将${if (copying) "复制" else "导出"}当前格式的脱敏快照。聊天、历史、摘要和记忆正文只在本机查看。搜索只影响显示。") },
            confirmButton = {
                TextButton(onClick = {
                    dismiss()
                    if (copying) {
                        notice = if (copyReviewedDocument(context, exportDoc.text)) "已复制脱敏记录。" else "无法访问剪贴板。"
                    } else export(exportDoc)
                }) { Text("确认") }
            },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("取消") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(securePolicy = if (showBody) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
        title = { Text(view.label) },
        text = {
            if (doc == null) Text("没有此版本的请求快照。旧消息、未保存的记录和已清理的记录无法复原。")
            else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = format != ReviewedDocumentType.Text, onClick = { format = ReviewedDocumentType.Text }) { Text("采集文本") }
                    TextButton(enabled = format != ReviewedDocumentType.Json, onClick = { format = ReviewedDocumentType.Json }) { Text("格式化 JSON") }
                }
                TextButton(onClick = {
                    showBody = !showBody
                    if (!showBody) { revealed = null; query = ""; notice = null }
                }) { Text(if (showBody) "隐藏本机正文" else "在本机查看脱敏正文") }
                if (showBody && revealed != null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PromptLocalField.entries.forEach { field ->
                        FilterChip(selected = field in fields, onClick = {
                            fields = if (field in fields) fields - field else fields + field
                            query = ""
                        }, label = { Text(field.label) })
                    }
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
