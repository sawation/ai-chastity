package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.unit.dp

internal data class ChatReplySheet(
    val row: ChatLine,
    val question: String,
    val original: ChatReplyVersion,
    val versions: ChatReplyVersions,
    val archiveTarget: ArchiveReplyTarget? = null,
)

internal fun chatReplySheet(row: ChatLine, lines: List<ChatLine>, archive: ConversationSnapshot?): ChatReplySheet? {
    val paired = expressionTurnAt(lines, lines.indexOfFirst { it.id == row.id }) ?: return null
    val ordinaryOriginal = ChatReplyVersion(row.text, row.expressionProvider, row.expressionModel)
    if (archive == null) return ChatReplySheet(row, paired.userMessage, ordinaryOriginal, row.versions())
    val reply = archive.messages.firstOrNull { it.id == row.id } ?: return null
    val versions = archive.messages.filter { it.ordinal == reply.ordinal && it.role == ConversationRole.Model }
    val original = versions.firstOrNull() ?: return null
    val selected = versions.indexOfFirst { it.selected }.takeIf { it >= 0 } ?: return null
    val target = ArchiveReplyTarget(archive.revision ?: return null, reply.ordinal.toInt())
    return ChatReplySheet(
        row,
        paired.userMessage,
        ChatReplyVersion(original.text.orEmpty(), original.provider, original.model),
        ChatReplyVersions(versions.drop(1).map { ChatReplyVersion(it.text.orEmpty(), it.provider, it.model) }, selected),
        target,
    )
}

internal data class ArchiveFeedbackTarget(val turn: ExpressionTurn, val editor: ArchiveExpressionEditor)

@Composable
internal fun ChatReplyVersionsDialog(
    sheet: ChatReplySheet,
    busy: Boolean,
    canGenerate: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onChoose: (Int) -> Unit,
    onPrompt: (Int) -> Unit,
    onGenerate: (String) -> Unit,
) {
    var publicPrompt by remember(sheet.archiveTarget?.turnIndex) { mutableStateOf("") }
    val archive = sheet.archiveTarget != null
    val generationAvailable = canGenerate && sheet.versions.alternatives.size + 1 < DialogueV2VersionLimit
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("回复版本") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(listOf(sheet.original) + sheet.versions.alternatives) { index, reply ->
                    Column {
                        val label = if (index == 0) "原回复" else "候选 $index"
                        Text(
                            if (index == sheet.versions.selected) "$label · 当前显示" else label,
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(reply.text)
                        TextButton(enabled = !busy, onClick = { onPrompt(index) }) { Text("提示词") }
                        if (index != sheet.versions.selected) {
                            TextButton(enabled = !busy, onClick = { onChoose(index) }) { Text("选用此版本") }
                        }
                    }
                }
                if (archive && generationAvailable) item {
                    OutlinedTextField(
                        value = publicPrompt,
                        onValueChange = { if (it.length <= DialogueV2InputLimit) publicPrompt = it },
                        label = { Text("另写可发送的提示") },
                        supportingText = { Text("档案原文、回复和评价均不会附上。") },
                        enabled = !busy,
                        maxLines = 3,
                    )
                }
                if (error != null) item { Text(error, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (generationAvailable) {
                TextButton(enabled = !busy && (!archive || publicPrompt.isNotBlank()), onClick = {
                    onGenerate(publicPrompt)
                    if (archive) publicPrompt = ""
                }) { Text(if (archive) "发送新提示生成候选" else "重发原问题生成候选") }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") } },
    )
}
