package com.roulete.chastity

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PromptLabScreen(
    session: PromptLabSession,
    model: PromptLabModel,
    loadLocal: (() -> PromptLabLocalContext)?,
    endpoint: (PromptLabConfirmation, PromptRequestCapture) -> DialogueTextEndpoint,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val presets = remember { PromptLabGroup.entries.associateWith(PromptLabGroup::defaults) }
    var groups by remember { mutableStateOf(presets) }
    var group by remember { mutableStateOf(PromptLabGroup.A) }
    var question by remember { mutableIntStateOf(0) }
    var memoryLimit by remember { mutableIntStateOf(0) }
    var localContext by remember { mutableStateOf<PromptLabLocalContext?>(null) }
    var picker by remember { mutableStateOf<PromptLabLocalContext?>(null) }
    var consent by remember { mutableStateOf<PromptLabConfirmation?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var questionPicker by remember { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(false) }
    var showComparison by remember { mutableStateOf(false) }
    var showWire by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var resultsVersion by remember { mutableIntStateOf(0) }
    DisposableEffect(session) { onDispose { session.clear() } }

    val config = groups.getValue(group)
    val previews = remember(session, question, groups, memoryLimit, localContext, resultsVersion) {
        PromptLabGroup.entries.associateWith { arm ->
            runCatching { session.preview(PromptLabSlot(arm, question), groups.getValue(arm), memoryLimit, localContext) }
        }
    }
    val draft = previews[group]?.getOrNull()
    val record = remember(draft, resultsVersion) { draft?.let(session::record) }

    fun update(value: PromptLabConfig) {
        groups = groups + (group to value)
        status = null
    }

    val confirmation = consent
    if (confirmation != null) {
        AlertDialog(
            onDismissRequest = { session.cancelConsent(confirmation); consent = null },
            title = { Text("确认发送一条合成试题？") },
            text = {
                val localRole = confirmation.preview.diagnostics.inspectedSections.any { it.kind == PromptSectionKind.UserRole }
                val extra = if (localRole) "\n请求会附上预览已选的本机角色正文。" else ""
                Text("${confirmation.message}\n${model.model} · ${confirmation.group.name} 组\n${confirmation.question}$extra")
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    consent = null
                    busy = true
                    status = null
                    val capture = PromptRequestCapture()
                    scope.launch {
                        try {
                            val attempt = withContext(Dispatchers.IO) {
                                session.send(confirmation, endpoint(confirmation, capture), usage = { capture.snapshot?.usage })
                            }
                            when (attempt) {
                                is PromptLabAttempt.Completed -> resultsVersion++
                                PromptLabAttempt.Failed -> status = "本次试发未获得可显示的结果。"
                                PromptLabAttempt.Discarded -> Unit
                            }
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("确认并发送") }
            },
            dismissButton = { TextButton(onClick = { session.cancelConsent(confirmation); consent = null }) { Text("取消") } },
        )
    }

    val selection = picker
    if (selection != null) {
        PromptLabLocalPicker(selection, onClose = { picker = null }) {
            localContext = it
            memoryLimit = it.approvedFacts.size.coerceAtMost(2)
            picker = null
            status = null
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空本次实验？") },
            text = { Text("会清除实验配置、样本、回复与评分。") },
            confirmButton = { TextButton(onClick = {
                session.clear()
                groups = presets
                localContext = null
                group = PromptLabGroup.A
                question = 0
                memoryLimit = 0
                status = null
                resultsVersion++
                confirmClear = false
            }) { Text("清空") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
    Column(
        Modifier.fillMaxWidth().heightIn(max = 530.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Prompt Lab", style = MaterialTheme.typography.titleLarge)
        Text("角色版本 ${session.roleVersion}", style = MaterialTheme.typography.labelSmall)
        Text(if (model.sendAvailable) {
            "ChatGPT SIWC · ${model.model}" + model.effort.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()
        } else "仅本机预览 · 试发需要当前已授权的 ChatGPT SIWC 文字模型")
        Row(
            Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PromptLabGroup.entries.forEach { arm ->
                FilterChip(selected = group == arm, enabled = !busy, onClick = { group = arm; status = null }, label = { Text(arm.name) })
            }
        }
        Text(group.label + if (config == presets[group]) "" else " · 已调整", style = MaterialTheme.typography.labelLarge)
        Column {
            TextButton(enabled = !busy, onClick = { questionPicker = true }) {
                Text("${question + 1} / ${PromptLabQuestions.size} · ${PromptLabQuestions[question]}")
            }
            DropdownMenu(expanded = questionPicker, onDismissRequest = { questionPicker = false }) {
                PromptLabQuestions.forEachIndexed { index, text ->
                    DropdownMenuItem(text = { Text("${index + 1}. $text") }, onClick = {
                        question = index
                        questionPicker = false
                        status = null
                    })
                }
            }
        }
        if (loadLocal != null) {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        picker = withContext(Dispatchers.IO) { loadLocal() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        status = "无法读取当前档案。"
                    } finally {
                        busy = false
                    }
                }
            }) { Text("选择已解锁档案的本机样本") }
        }
        if (localContext != null) {
            Text("本机样本 · ${localContext?.history?.size} 轮 · ${localContext?.approvedFacts?.size} 条已批准记忆")
            PromptLabValue("已批准记忆上限（所有组）", memoryLimit, 0..2, !busy) { memoryLimit = it }
            TextButton(enabled = !busy, onClick = { localContext = null; memoryLimit = 0 }) { Text("改用合成测试") }
        }
        TextButton(onClick = { showComparison = !showComparison }) { Text(if (showComparison) "收起四组对照" else "查看同题四组对照") }
        if (showComparison) {
            PromptLabGroup.entries.forEach { arm ->
                val alternative = previews[arm]?.getOrNull()
                val tested = alternative?.let(session::record)
                Text("${arm.name} · " + (alternative?.let { "约 ${it.diagnostics.estimatedTokens} tokens" } ?: "无法组装"),
                    style = MaterialTheme.typography.labelLarge)
                if (tested != null) {
                    Text(tested.response, maxLines = 3)
                    Text(PromptLabMetric.entries.joinToString(" · ") { "${it.label} ${tested.scores[it] ?: "未评"}" },
                        style = MaterialTheme.typography.bodySmall)
                } else Text("当前配置未获得响应。", style = MaterialTheme.typography.bodySmall)
            }
        }

        TextButton(enabled = !busy, onClick = { showControls = !showControls }) {
            Text(if (showControls) "收起实验配置" else "编辑本组实验配置")
        }
        if (showControls) {
            val sorted = config.modules + RurikoV4TextModule.entries.filterNot { it in config.modules }
            sorted.forEach { module ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val index = config.modules.indexOf(module)
                    FilterChip(
                        selected = index >= 0, enabled = !busy, onClick = { update(config.toggle(module)) },
                        label = { Text(module.label) },
                    )
                    if (index >= 0) {
                        TextButton(enabled = !busy && index > 0, onClick = { update(config.move(module, -1)) }) { Text("上移") }
                        TextButton(enabled = !busy && index < config.modules.lastIndex, onClick = { update(config.move(module, 1)) }) { Text("下移") }
                    }
                }
            }
            PromptLabValue("示例上限", config.exampleLimit, 0..2, !busy) { update(config.copy(exampleLimit = it)) }
            OutlinedTextField(
                value = config.styleDraft, onValueChange = { if (it.length <= 240) update(config.copy(styleDraft = it)) },
                label = { Text("临时系统文案") }, enabled = !busy, maxLines = 4,
                supportingText = { Text("每行一条审核句式。可插入、删减或调序。") },
            )
            PromptLabStyleLines.forEach { line ->
                TextButton(enabled = !busy && line !in config.styleDraft.lineSequence(), onClick = {
                    val value = (config.styleDraft.trimEnd() + "\n" + line).trim()
                    if (value.length <= 240) update(config.copy(styleDraft = value))
                }) { Text(line) }
            }
            TextButton(enabled = !busy, onClick = { update(presets.getValue(group)) }) { Text("恢复本组预设") }
        }
        if (draft != null) {
            val checks = draft.diagnostics
            Text("本机请求预览 · ${checks.characters} 字符 · 约 ${checks.estimatedTokens} tokens")
            val builtinEstimate = remember(draft) {
                runCatching {
                    session.builtinEstimate(PromptLabSlot(group, question), config, memoryLimit, localContext)
                }.getOrNull()
            }
            if (builtinEstimate != null) Text("同配置内置版本 · 约 $builtinEstimate tokens")
            Text("已选模块 ${checks.curatedModules.size} · 记忆 ${checks.approvedMemoryCount} · 近轮 ${checks.recentTurns}")
            TextButton(onClick = { showWire = !showWire }) { Text(if (showWire) "收起请求 JSON" else "查看请求 JSON") }
            if (showWire) Text(draft.wire, style = MaterialTheme.typography.bodySmall)
            if (draft.localOnly) Text("本机档案样本只用于预览，发送按钮已停用。")
        } else {
            val reason = when (val error = previews[group]?.exceptionOrNull()) {
                is PersonaConfigurationException -> error.asset
                is RoleMarkdownException -> error.detail
                else -> "请检查临时文案、模块文件与预算"
            }
            Text("无法组装本组。$reason。", color = MaterialTheme.colorScheme.error)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (draft != null) {
                TextButton(enabled = !busy && model.sendAvailable && !draft.localOnly, onClick = {
                    consent = session.requestConsent(draft)
                }) { Text("试发一条") }
            }
            TextButton(enabled = !busy, onClick = { confirmClear = true }) { Text("清空实验") }
            TextButton(onClick = onClose) { Text("关闭") }
        }
        status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (record != null) {
            Text(if (record.origin == PromptLabOrigin.Live) "服务端响应" else "模拟响应", style = MaterialTheme.typography.titleSmall)
            Text(record.response)
            Text(record.usage?.let { "实际 tokens · 输入 ${it.input ?: "未提供"} · 输出 ${it.output ?: "未提供"} · 合计 ${it.total ?: "未提供"}" }
                ?: "未提供实际 Token 用量。")
            Text("手动评分 · 前五项 1–5 分，后三项 0–2 表示出现频度。")
            PromptLabMetric.entries.forEach { metric ->
                PromptLabValue(metric.label, record.scores[metric], metric.minimum..metric.maximum, !busy) {
                    if (session.score(record, metric, it) != null) resultsVersion++
                }
            }
        }
    }
}

@Composable
private fun PromptLabValue(label: String, current: Int?, values: IntRange, enabled: Boolean, onChoose: (Int) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            values.forEach { value ->
                FilterChip(selected = current == value, enabled = enabled, onClick = { onChoose(value) }, label = { Text(value.toString()) })
            }
        }
    }
}

@Composable
private fun PromptLabLocalPicker(
    available: PromptLabLocalContext,
    onClose: () -> Unit,
    onChoose: (PromptLabLocalContext) -> Unit,
) {
    var history by remember(available) { mutableStateOf(emptySet<Int>()) }
    var memory by remember(available) { mutableStateOf(emptySet<RoleMemoryFact>()) }
    val sample = available.history
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("选择仅本机使用的样本") },
        text = {
            Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) {
                sample.forEachIndexed { index, turn ->
                    FilterChip(selected = index in history, enabled = index in history || history.size < 2, onClick = {
                        history = if (index in history) history - index else history + index
                    }, label = { Text("近轮 ${index + 1} · " + redactPromptPreview(turn.user).take(30)) })
                }
                available.approvedFacts.forEach { fact ->
                    FilterChip(selected = fact in memory, enabled = fact in memory || memory.size < 2, onClick = {
                        memory = if (fact in memory) memory - fact else memory + fact
                    }, label = { Text(fact.label) })
                }
                if (sample.isEmpty() && available.approvedFacts.isEmpty()) Text("本档案没有可选样本。")
            }
        },
        confirmButton = {
            TextButton(enabled = history.isNotEmpty() || memory.isNotEmpty(), onClick = {
                onChoose(PromptLabLocalContext(history.sorted().map(sample::get), available.approvedFacts.filter { it in memory }))
            }) { Text("用于本机预览") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}
