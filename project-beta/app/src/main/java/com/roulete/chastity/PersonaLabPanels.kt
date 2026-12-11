package com.roulete.chastity

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun LabContextControls(
    options: LabContextOptions, busy: Boolean, canReadMemory: Boolean, canReadExpressions: Boolean,
    onMemorySnapshot: () -> Unit, onExpressionSnapshot: () -> Unit, onChange: (LabContextOptions) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) { Text(if (open) "收起上下文选项" else "选择实验上下文") }
    if (!open) return
    LabSwitch("场景说明", options.scene, !busy) { onChange(options.copy(scene = it)) }
    LabSwitch("既有内置示例", options.legacyExamples, !busy) { onChange(options.copy(legacyExamples = it)) }
    Text("D1 原文内嵌的已批准示例随七模块保留。独立偏好例句当前无可用来源。")
    LabSwitch("同一角色分支的近期历史", options.history, !busy) { onChange(options.copy(history = it)) }
    if (options.history) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(2, 4, 8, 20).forEach { count -> FilterChip(options.historyWindow == count,
                { onChange(options.copy(historyWindow = count)) }, { Text("$count 轮") }, enabled = !busy) }
        }
        LabSwitch("较早会话摘录", options.earlierSummary, !busy) { onChange(options.copy(earlierSummary = it)) }
    }
    LabSwitch("加入已授权的只读记忆快照", options.memory, !busy && options.memoryFacts.isNotEmpty()) { onChange(options.copy(memory = it)) }
    Text(if (options.memoryFacts.isNotEmpty()) "草稿已选取 ${options.memoryFacts.size} 条已审核记忆。"
        else if (canReadMemory) "可从已授权会话显式选取当前审核记忆。" else "当前没有授权的记忆来源。")
    TextButton(enabled = !busy && canReadMemory, onClick = onMemorySnapshot) { Text("读取已审核记忆") }
    LabSwitch("加入已授权的表达提示", options.expressions, !busy && options.expressionHints.isNotEmpty()) { onChange(options.copy(expressions = it)) }
    Text(if (options.expressionHints.isNotEmpty()) "草稿已选取 ${options.expressionHints.size} 条表达提示。"
        else if (canReadExpressions) "用预览输入查找已认可的表达提示。" else "当前没有授权的表达来源。")
    TextButton(enabled = !busy && canReadExpressions, onClick = onExpressionSnapshot) { Text("读取已认可表达") }
    Text("业务上下文 · 普通练习示例")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        (listOf<StudyPractice?>(null) + StudyPractice.entries).forEach { practice -> FilterChip(options.business == practice,
            { onChange(options.copy(business = practice)) }, { Text(practice?.label ?: "关闭") }, enabled = !busy) }
    }
    Text("动态状态 · 模拟语气")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        (listOf<DialogueRoleTone?>(null) + DialogueRoleTone.entries).forEach { tone -> FilterChip(options.state == tone,
            { onChange(options.copy(state = tone)) }, { Text(tone?.label ?: "关闭") }, enabled = !busy) }
    }
    Text("实际任务、媒体和工具在实验里不可用。程序安全规则与角色七模块始终生效。")
}

@Composable
private fun LabSwitch(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Switch(checked, onChange, enabled = enabled)
        Text(label)
    }
}

@Composable
internal fun LabPreviewDialog(previews: List<LabRequestPreview>, onClose: () -> Unit, onExport: (ReviewedDocument) -> Unit) {
    var index by remember(previews) { mutableStateOf(0) }
    var confirmExport by remember(previews) { mutableStateOf(false) }
    val preview = previews[index]
    val json = remember(preview) { preview.json() }
    AlertDialog(onDismissRequest = onClose, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (confirmExport) "导出离线预览？" else "离线请求预览 · 0 次发送") }, text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirmExport) Text("JSON 包含角色原文、已授权上下文和用户文字。只写入你选定的本机或文件服务位置。")
                else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        previews.forEachIndexed { option, value -> FilterChip(index == option, { index = option }, { Text(value.role.label) }) }
                    }
                    Text("应用侧实际组装的请求。服务内部提示词与推理未提供。")
                    Text("输入上限 ${preview.diagnostics.inputTokenBudget ?: "未知"} · 预留 ${preview.diagnostics.outputTokenReserve ?: "未知"} · 估算 ${preview.diagnostics.estimatedInputTokens ?: "未知"}")
                    Text("SHA-256 ${preview.revision.request}")
                    Text(json.toString(2), style = MaterialTheme.typography.bodySmall)
                }
            }
        }, confirmButton = {
            if (confirmExport) TextButton(onClick = {
                confirmExport = false
                val packet = JSONObject().put("previews", JSONArray(previews.map(LabRequestPreview::json))).toString(2)
                onExport(ReviewedDocument(ReviewedDocumentType.Json, "persona-lab-offline-previews.json", packet))
            }) { Text("确认导出") }
            else TextButton(onClick = onClose) { Text("关闭") }
        }, dismissButton = {
            if (confirmExport) TextButton(onClick = { confirmExport = false }) { Text("取消") }
            else TextButton(onClick = { confirmExport = true }) { Text("导出预览") }
        })
}

@Composable
internal fun LabComparisonPanel(
    run: LabExperiment, enabled: Boolean, draftSettings: LabSettings?, queueFreeRound: (String, Set<UUID>, LabSettings?) -> Unit,
    inspect: (LabAttempt) -> Unit, preview: (LabSlot) -> Unit, selectReply: (LabSlot) -> Unit, send: (LabSlot, Boolean) -> Unit,
) {
    val allowed = run.allowedSlots
    var scene by remember(run.id) { mutableStateOf(allowed.firstOrNull()?.scene ?: LabFreeScene) }
    var repeat by remember(run.id, scene) { mutableIntStateOf(0) }
    val sceneSlots = allowed.filter { it.scene == scene && it.repeat == repeat }
    val turns = sceneSlots.map(LabSlot::turn).distinct()
    var turn by remember(run.id, scene, repeat, turns) { mutableIntStateOf(turns.firstOrNull() ?: 0) }
    var whole by remember(run.id, scene, repeat) { mutableStateOf(false) }
    val rowSlots = if (whole) sceneSlots else sceneSlots.filter { it.turn == turn }
    val ready = enabled && run.state == LabRunState.Ready
    Text("${run.mode.label} · ${run.phaseLabel} · ${run.completedRounds.size}/${run.allSlots.size} 轮完成")
    if (run.mode == LabMode.Free) {
        var input by remember(run.id, run.freeRounds.size) { mutableStateOf("") }
        var chosen by remember(run.id) { mutableStateOf(run.roles.map(LabVersion::id).toSet()) }
        var overrideSettings by remember(run.id) { mutableStateOf(false) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            run.roles.forEach { role -> FilterChip(role.id in chosen,
                { chosen = if (role.id in chosen) chosen - role.id else chosen + role.id }, { Text(role.label) }, enabled = enabled) }
        }
        OutlinedTextField(input, { if (it.length <= DialogueV2InputLimit) input = it }, label = { Text("下一轮自由输入") },
            enabled = ready && run.next == null, modifier = Modifier.width(300.dp))
        LabSwitch("本轮使用「资料与计划」的模型、推理、预算和上下文草稿", overrideSettings && draftSettings != null, ready && draftSettings != null) { overrideSettings = it }
        TextButton(enabled = ready && run.next == null && input.isNotBlank() && chosen.isNotEmpty(), onClick = {
            queueFreeRound(input, chosen, draftSettings.takeIf { overrideSettings })
        }) { Text("加入 ${chosen.size} 个角色队列") }
    } else {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            allowed.map(LabSlot::scene).distinct().forEach { item -> FilterChip(item == scene, { scene = item }, { Text(item) }) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            allowed.filter { it.scene == scene }.map(LabSlot::repeat).distinct().forEach { item ->
                FilterChip(item == repeat, { repeat = item }, { Text("重复 ${item + 1}") })
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        turns.forEach { item -> FilterChip(!whole && item == turn, { turn = item; whole = false }, { Text("第 ${item + 1} 轮") }) }
        FilterChip(whole, { whole = true }, { Text("多轮") }, enabled = turns.size > 1)
    }
    if (!whole) rowSlots.firstOrNull()?.let { Text("用户 · ${run.input(it)}") }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        rowSlots.groupBy(LabSlot::role).values.forEach { slots ->
            Column(Modifier.width(205.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(run.persona(slots.first()).label, style = MaterialTheme.typography.titleSmall)
                slots.sortedBy(LabSlot::turn).forEach { slot ->
                if (whole) Text("第 ${slot.turn + 1} 轮 · ${run.input(slot)}", style = MaterialTheme.typography.labelMedium)
                val config = run.settingsFor(slot)
                Text("${config.model} · ${config.effort.ifBlank { "默认" }} · ${config.tokens}", style = MaterialTheme.typography.labelSmall)
                val attempts = run.attempts.filter { it.slot.original() == slot }
                val versions = attempts.filter { it.status == LabStatus.Completed }
                val chosen = run.selectedReplies[slot] ?: 0
                if (attempts.isEmpty()) Text("待发送")
                attempts.forEach { item ->
                    Text(if (item.slot.generation == 0) "原轮 · ${item.status.name}" else "再生成 ${item.slot.generation} · ${item.status.name}")
                    item.reply?.let { Text(it) }
                    TextButton(enabled = enabled, onClick = { inspect(item) }) { Text("查看该次快照") }
                    if (versions.size > 1 && item.status == LabStatus.Completed) {
                        TextButton(enabled = enabled && run.state != LabRunState.Cancelled && chosen != item.slot.generation,
                            onClick = { selectReply(item.slot) }) { Text(if (chosen == item.slot.generation) "后续使用此回复" else "改用此回复继续") }
                    }
                }
                TextButton(enabled = enabled, onClick = { preview(slot) }) { Text("离线预览本轮") }
                val previous = run.recentAttempt(slot)
                val retry = previous?.status in setOf(LabStatus.Failed, LabStatus.Uncertain)
                if (run.ready(slot) && (previous == null || retry)) TextButton(enabled = ready, onClick = { send(slot, retry) }) {
                    Text(if (retry) "准备重试该角色" else "准备发送该角色")
                }
                run.nextRegeneration(slot)?.let { variant ->
                    val retryVariant = run.recentAttempt(variant) != null
                    TextButton(enabled = enabled, onClick = { preview(variant) }) { Text("预览再生成请求") }
                    TextButton(enabled = ready, onClick = { send(variant, retryVariant) }) {
                        Text(if (retryVariant) "准备重试再生成" else "为此角色再生成")
                    }
                }
                }
            }
        }
    }
}
