package com.roulete.chastity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExpressionFeedbackDialog(
    turn: ExpressionTurn,
    previousTurn: ExpressionTurn?,
    store: ExpressionFeedbackEditor,
    onClose: () -> Unit,
    existingOnly: Boolean = false,
) {
    var draft by remember(turn.messageId) { mutableStateOf<ExpressionFeedback?>(null) }
    var hasSavedFeedback by remember(turn.messageId) { mutableStateOf(false) }
    var selection by remember(turn.messageId) { mutableStateOf(TextFieldValue(turn.reply)) }
    var busy by remember(turn.messageId) { mutableStateOf(false) }
    var loadFailed by remember(turn.messageId) { mutableStateOf(false) }
    var error by remember(turn.messageId) { mutableStateOf<String?>(null) }
    var confirmWithdrawal by remember(turn.messageId) { mutableStateOf(false) }
    var newLabelTone by remember(turn.messageId) { mutableStateOf<ExpressionTone?>(null) }
    val labelFlow = remember(store) { store.observeLabels() }
    val labels by labelFlow.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()

    LaunchedEffect(turn.messageId, store) {
        try {
            val existing = store.load(turn)
            hasSavedFeedback = existing != null
            draft = existing ?: ExpressionFeedback()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }

    fun persist(withdraw: Boolean) {
        val feedback = draft ?: return
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                if (withdraw) {
                    store.withdraw(turn.messageId)
                } else {
                    store.save(turn, previousTurn, feedback, existingOnly = existingOnly)
                }
                onClose()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = if (withdraw) "撤销失败，请重试。" else "保存失败，请重试。"
            } finally {
                busy = false
            }
        }
    }

    if (confirmWithdrawal) {
        AlertDialog(
            onDismissRequest = { confirmWithdrawal = false },
            title = { Text("撤销表达评价？") },
            text = { Text("这条回复的评分、标签、选区和改写都会从本地评价中删除。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmWithdrawal = false
                    persist(withdraw = true)
                }) { Text("撤销评价") }
            },
            dismissButton = { TextButton(onClick = { confirmWithdrawal = false }) { Text("返回") } },
        )
        return
    }

    val labelStore = store as? ExpressionFeedbackStore
    newLabelTone?.takeIf { labelStore != null }?.let { tone ->
        ExpressionLabelDialog(tone, checkNotNull(labelStore), onClose = { newLabelTone = null }) { label ->
            draft = draft?.let { feedback ->
                when (tone) {
                    ExpressionTone.Positive -> feedback.copy(positiveTags = feedback.positiveTags + label)
                    ExpressionTone.Negative -> feedback.copy(negativeTags = feedback.negativeTags + label)
                }
            }
            newLabelTone = null
        }
        return
    }
    val feedback = draft
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("评价表达") },
        text = {
            if (feedback == null) {
                Text(if (loadFailed) "评价暂时无法读取，请关闭后重试。" else "正在读取本地评价…")
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (labelStore == null) "评价仅保存在当前加密档案。" else "表达评价保存在本机。")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (rating in 1..5) {
                            FilterChip(
                                selected = feedback.rating == rating,
                                onClick = { draft = feedback.copy(rating = rating.takeUnless { it == feedback.rating }) },
                                label = { Text("$rating 星") },
                                enabled = !busy,
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ExpressionTone.entries.forEach { tone ->
                            FilterChip(
                                selected = feedback.vote == tone,
                                onClick = { draft = feedback.copy(vote = tone.takeUnless { it == feedback.vote }) },
                                label = { Text(if (tone == ExpressionTone.Positive) "👍 点赞" else "👎 点踩") },
                                enabled = !busy,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = feedback.note,
                        onValueChange = { if (it.length <= ExpressionTextLimit) draft = feedback.copy(note = it) },
                        label = { Text("文字评价（选填）") },
                        maxLines = 4,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ExpressionTone.entries.forEach { tone ->
                        val selected = feedback.tags(tone)
                        ExpressionTagChoices(
                            "${tone.label}标签",
                            (tone.builtInTags() + labels.forTone(tone) + selected).distinct(),
                            selected,
                            !busy,
                            onAdd = if (labelStore == null) null else { { newLabelTone = tone } },
                        ) { tags ->
                            draft = when (tone) {
                                ExpressionTone.Positive -> feedback.copy(positiveTags = tags)
                                ExpressionTone.Negative -> feedback.copy(negativeTags = tags)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = selection,
                        onValueChange = { selection = it },
                        readOnly = true,
                        enabled = !busy,
                        label = { Text("原回复（长按选取片段）") },
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ExpressionTone.entries.forEach { tone ->
                            TextButton(
                                enabled = !busy && !selection.selection.collapsed,
                                onClick = {
                                    val range = selection.selection
                                    val fragment = ExpressionFragment(range.min, range.max, tone)
                                    try {
                                        draft = feedback.withFragment(fragment, turn.reply)
                                        error = null
                                    } catch (failure: IllegalStateException) {
                                        error = failure.message
                                    }
                                },
                            ) { Text("标为${tone.label}片段") }
                        }
                    }
                    feedback.fragments.forEachIndexed { index, fragment ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${fragment.tone.label} · ${turn.reply.substring(fragment.start, fragment.end)}",
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(enabled = !busy, onClick = {
                                draft = feedback.copy(fragments = feedback.fragments.filterIndexed { i, _ -> i != index })
                            }) { Text("移除片段 ${index + 1}") }
                        }
                    }
                    OutlinedTextField(
                        value = feedback.rewrite,
                        onValueChange = { if (it.length <= ExpressionTextLimit) draft = feedback.copy(rewrite = it) },
                        label = { Text("理想回复（选填）") },
                        supportingText = { Text("改写仅用于评价，聊天记录保留原回复。") },
                        maxLines = 4,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        enabled = !busy && feedback.rewrite.isEmpty() && turn.reply.length <= ExpressionTextLimit,
                        onClick = { draft = feedback.copy(rewrite = turn.reply) },
                    ) { Text("以原回复开始改写") }
                    if (previousTurn != null || feedback.includePreviousTurn) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = feedback.includePreviousTurn,
                                enabled = !busy,
                                onCheckedChange = { draft = feedback.copy(includePreviousTurn = it) },
                            )
                            Text("附上上一轮普通对话的短摘录")
                        }
                    }
                    if (feedback.hasFeedback()) {
                        val samples = feedback.samples(turn.reply)
                        val summary = buildList {
                            if (samples.positive.isNotEmpty()) add("正面样本 ${samples.positive.size}")
                            if (samples.negative.isNotEmpty()) add("负面样本 ${samples.negative.size}")
                            if (samples.correction != null) add("改写样本 1")
                        }
                        if (summary.isNotEmpty()) Text(summary.joinToString(" · "))
                    }
                    if (hasSavedFeedback) {
                        TextButton(enabled = !busy, onClick = { confirmWithdrawal = true }) { Text("撤销已保存评价") }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && feedback?.hasFeedback() == true, onClick = { persist(withdraw = false) }) {
                Text("保存评价")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("取消") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpressionTagChoices(
    heading: String,
    tags: List<String>,
    selected: Set<String>,
    enabled: Boolean,
    onAdd: (() -> Unit)?,
    onChange: (Set<String>) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(enabled = enabled, onClick = { expanded = !expanded }) {
        Text(if (selected.isEmpty()) heading else "$heading（${selected.size}）")
    }
    if (expanded) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tags.forEach { tag ->
                FilterChip(
                    selected = tag in selected,
                    onClick = { onChange(if (tag in selected) selected - tag else selected + tag) },
                    label = { Text(tag) },
                    enabled = enabled,
                )
            }
            if (onAdd != null) TextButton(enabled = enabled, onClick = onAdd) { Text("新增标签") }
        }
    }
}
