package com.roulete.chastity

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ExpressionLibraryTab(val label: String) {
    Samples("样本"), Labels("自定义标签"), Preferences("偏好审批"), Retrieval("检索诊断"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExpressionLibraryScreen(store: ExpressionFeedbackStore, onBack: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val recordsFlow = remember(store) {
        store.observeLibrary().map { records ->
            withContext(Dispatchers.Default) { records.map { ExpressionLibraryRecord(it) } }
        }
    }
    val tagsFlow = remember(store) { store.observeLabels() }
    val decisionFlow = remember(store) { store.observePreferences() }
    val records by recordsFlow.collectAsState(initial = emptyList())
    val labels by tagsFlow.collectAsState(initial = emptyList())
    val decisions by decisionFlow.collectAsState(initial = emptyList())
    var tab by rememberSaveable { mutableStateOf(ExpressionLibraryTab.Samples) }
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf<ExpressionSampleKind?>(null) }
    var retrievalQuery by rememberSaveable { mutableStateOf("") }
    var submittedQuery by rememberSaveable { mutableStateOf<String?>(null) }
    val diagnostics by produceState<ExpressionDiagnostics?>(null, records, submittedQuery) {
        value = submittedQuery?.let { submitted ->
            withContext(Dispatchers.Default) { retrieveExpressions(records, submitted, System.currentTimeMillis()) }
        }
    }
    var manageBackup by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var editor by remember { mutableStateOf<ExpressionTurn?>(null) }
    var deleteRecord by remember { mutableStateOf<ExpressionTurn?>(null) }
    var newLabel by remember { mutableStateOf<ExpressionTone?>(null) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var backupToImport by remember { mutableStateOf<ExpressionBackup?>(null) }
    var editPreference by remember { mutableStateOf<ExpressionPreferenceEntity?>(null) }

    fun perform(errorMessage: String, operation: suspend () -> String?) {
        if (busy) return
        busy = true
        notice = null
        failed = false
        scope.launch {
            try {
                notice = operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
                notice = errorMessage
            } finally {
                busy = false
            }
        }
    }

    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) perform("导出失败。请选择可写入的位置，并检查备份大小。") {
            val backup = store.readBackup()
            withContext(Dispatchers.IO) {
                val data = backup.encode()
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) }
            }
            "已导出 ${backup.records.size} 条评价。"
        }
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform("读取失败。请选择格式有效且不超过 4 MiB 的表达库备份。") {
            backupToImport = withContext(Dispatchers.IO) {
                checkNotNull(resolver.openInputStream(uri)).use { ExpressionBackup.decode(it) }
            }
            null
        }
    }
    BackHandler { if (!busy) onBack() }

    editor?.let { turn ->
        ExpressionFeedbackDialog(turn, null, store, onClose = { editor = null }, existingOnly = true)
    }
    newLabel?.let { tone ->
        ExpressionLabelDialog(tone, store, onClose = { newLabel = null }) { newLabel = null }
    }
    editPreference?.let { preference ->
        ExpressionPreferenceSceneDialog(preference, onDismiss = { editPreference = null }) { scene ->
            editPreference = null
            perform("偏好未保存，请重新打开偏好。") {
                store.changePreferenceScene(preference.id, preference.revision, scene)
                "已更新适用场景。"
            }
        }
    }
    deleteRecord?.let { turn ->
        ExpressionConfirmation(
            "删除这条表达评价？", "会删除样本和评价。原始聊天记录会保留。", "删除",
            onDismiss = { deleteRecord = null },
        ) {
            deleteRecord = null
            perform("评价删除失败。") { store.withdraw(turn.messageId); "已删除评价。" }
        }
    }
    if (confirmReset) {
        ExpressionConfirmation(
            "重置表达库？", "会删除全部表达评价、自定义标签和偏好审批记录。原始聊天记录会保留。", "重置表达库",
            onDismiss = { confirmReset = false },
        ) {
            confirmReset = false
            perform("表达库重置失败。") { store.resetLibrary(); "已重置表达库。" }
        }
    }
    backupToImport?.let { backup ->
        ExpressionConfirmation(
            "合并备份？",
            "备份包含 ${backup.records.size} 条评价和 ${backup.labels.size} 个自定义标签。已有同一消息的评价会保留。",
            "合并",
            onDismiss = { backupToImport = null },
        ) {
            backupToImport = null
            perform("导入失败。请检查合并后的标签数量。") {
                val inserted = store.importBackup(backup)
                "已导入 $inserted 条评价，跳过 ${backup.records.size - inserted} 条重复评价。"
            }
        }
    }

    val displayed = remember(records, query, kind) {
        records.filter { it.matches(query.trim(), kind) }
    }
    val ratings = remember(records) { records.mapNotNull { it.feedback.rating } }
    val proposals = remember(records, tab) {
        if (tab == ExpressionLibraryTab.Preferences) expressionPreferenceProposals(records.map { it.entity }) else emptyList()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            TextButton(enabled = !busy, onClick = onBack) { Text("返回聊天") }
            Text("表达库", style = MaterialTheme.typography.headlineMedium)
            val average = if (ratings.isEmpty()) "" else " · 平均 ${String.format(Locale.ROOT, "%.1f", ratings.average())} 星"
            Text("${records.size} 条评价$average")
            notice?.let {
                Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
            if (busy) Text("处理中…")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExpressionLibraryTab.entries.forEach { option ->
                    FilterChip(selected = tab == option, onClick = { tab = option }, label = { Text(option.label) })
                }
            }
            TextButton(onClick = { manageBackup = !manageBackup }) { Text("备份与重置") }
            if (manageBackup) {
                Text("导出包含评价、原问答及已选择的前文摘录。偏好审批留在本机。")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy, onClick = { exportFile.launch("project-beta-expression.json") }) {
                        Text("导出 JSON")
                    }
                    TextButton(enabled = !busy, onClick = {
                        importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }) { Text("导入 JSON") }
                    TextButton(enabled = !busy, onClick = { confirmReset = true }) { Text("重置表达库") }
                }
            }
        }
        when (tab) {
            ExpressionLibraryTab.Samples -> {
                item {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it.take(200) },
                        label = { Text("搜索聊天、标签或评价") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = kind == null, onClick = { kind = null }, label = { Text("全部") })
                        ExpressionSampleKind.entries.forEach { filter ->
                            FilterChip(selected = kind == filter, onClick = { kind = filter }, label = { Text(filter.label) })
                        }
                    }
                    if (displayed.isEmpty()) Text("没有符合条件的评价。")
                }
                items(displayed, key = { it.entity.messageId }) { record ->
                    ExpressionSampleCard(
                        record, busy,
                        onEdit = { editor = record.entity.turn() },
                        onDelete = { deleteRecord = record.entity.turn() },
                        onSetEnabled = { enabled ->
                            perform("样本状态更新失败。") { store.setEnabled(record.entity.messageId, enabled); null }
                        },
                        onWeight = { weight ->
                            perform("样本权重更新失败。") { store.setWeight(record.entity.messageId, weight); null }
                        },
                    )
                }
            }
            ExpressionLibraryTab.Labels -> {
                ExpressionTone.entries.forEach { tone ->
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${tone.label}自定义标签", modifier = Modifier.weight(1f))
                            TextButton(enabled = !busy, onClick = { newLabel = tone }) { Text("新增") }
                        }
                    }
                    items(labels.filter { it.tone == tone.name }, key = { "${it.tone}:${it.label}" }) { label ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label.label, modifier = Modifier.weight(1f))
                            TextButton(enabled = !busy, onClick = {
                                perform("标签移除失败。") { store.removeLabel(label); "已从可选标签移除，过去的评价仍保留该标签。" }
                            }) { Text("移除") }
                        }
                    }
                }
            }
            ExpressionLibraryTab.Preferences -> {
                val rows = ExpressionPreferenceSpecs.filter { spec ->
                    proposals.any { it.spec == spec } || decisions.any {
                        it.id == spec.id && it.status != ExpressionPreferenceStatus.Pending.name
                    }
                }
                if (rows.isEmpty()) item { Text("同一偏好至少需要三条启用的标签评价才会出现。") }
                items(rows, key = { it.id }) { spec ->
                    val decision = decisions.firstOrNull { it.id == spec.id }
                    val proposal = proposals.firstOrNull { it.spec == spec }
                    val reviewed = decision?.takeIf { it.status != ExpressionPreferenceStatus.Pending.name }
                    val sourceIds = reviewed?.reviewedSourceIds() ?: proposal?.sourceIds.orEmpty().toSet()
                    val sources = records.filter { it.entity.messageId in sourceIds }
                    ExpressionPreferenceCard(
                        spec, decision, proposal, sources, busy,
                        onSource = { editor = it.entity.turn() },
                        onEditScene = { editPreference = it },
                    ) { status ->
                        perform("审批未保存，请检查该偏好是否还有足够的依据。") {
                            store.reviewPreference(spec.id, status)
                            "已更新偏好审批。"
                        }
                    }
                }
            }
            ExpressionLibraryTab.Retrieval -> {
                item {
                    OutlinedTextField(
                        value = retrievalQuery, onValueChange = { retrievalQuery = it.take(200); submittedQuery = null },
                        label = { Text("输入普通聊天语句") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(enabled = !busy && retrievalQuery.isNotBlank(), onClick = {
                        submittedQuery = retrievalQuery
                    }) { Text("试查样本") }
                    diagnostics?.let { result ->
                        Text("可用 ${result.eligibleRecords} 条 · 命中 ${result.matchedRecords} 条")
                        Text("候选 ${result.candidateCount} 个 · 选出 ${result.results.size} 个 · ${result.usedCharacters} 字符")
                    }
                }
                items(diagnostics?.results.orEmpty()) { result ->
                    Text("${result.kind.label} · ${result.text}", maxLines = 5, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpressionSampleCard(
    record: ExpressionLibraryRecord,
    busy: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onWeight: (Double) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(record.entity.userMessage, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val details = listOfNotNull(
                record.feedback.rating?.let { "$it 星" },
                record.entity.model ?: record.entity.provider,
                if (record.entity.enabled) "已启用" else "已停用",
            ).joinToString(" · ")
            Text(details, style = MaterialTheme.typography.labelMedium)
            if (record.samples.positive.isNotEmpty()) {
                Text("正面 · ${record.samples.positive.joinToString(" / ")}", maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (record.samples.negative.isNotEmpty()) {
                Text("负面 · ${record.samples.negative.joinToString(" / ")}", maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            record.samples.correction?.let {
                Text("改写 · ${it.rewrite}", maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (record.feedback.note.isNotBlank()) {
                Text(record.feedback.note, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.Center) {
                TextButton(enabled = !busy && record.entity.weight > 0.0, onClick = {
                    onWeight((record.entity.weight - 0.25).coerceAtLeast(0.0))
                }) { Text("降低权重") }
                TextButton(enabled = !busy && record.entity.weight < ExpressionMaxWeight, onClick = {
                    onWeight((record.entity.weight + 0.25).coerceAtMost(ExpressionMaxWeight))
                }) { Text("提高权重") }
                Text("权重 ${String.format(Locale.ROOT, "%.2f", record.entity.weight)}",
                    modifier = Modifier.padding(top = 12.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = !busy, onClick = onEdit) { Text("编辑") }
                TextButton(enabled = !busy, onClick = { onSetEnabled(!record.entity.enabled) }) {
                    Text(if (record.entity.enabled) "停用" else "启用")
                }
                TextButton(enabled = !busy, onClick = onDelete) { Text("删除") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpressionPreferenceCard(
    spec: ExpressionPreferenceSpec,
    decision: ExpressionPreferenceEntity?,
    proposal: ExpressionPreferenceProposal?,
    sources: List<ExpressionLibraryRecord>,
    busy: Boolean,
    onSource: (ExpressionLibraryRecord) -> Unit,
    onEditScene: (ExpressionPreferenceEntity) -> Unit,
    onDecide: (ExpressionPreferenceStatus) -> Unit,
) {
    val status = decision?.let { ExpressionPreferenceStatus.valueOf(it.status) } ?: ExpressionPreferenceStatus.Pending
    var showSources by rememberSaveable(spec.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(spec.wording, style = MaterialTheme.typography.titleSmall)
            val revision = if (decision == null) "" else " · 第 ${decision.revision} 版"
            val scene = DialogueScene.entries.find { it.name == decision?.dialogueScene }
            Text("${status.label}$revision · ${scene?.label ?: "全部适用的闲聊场景"}")
            if (proposal != null) {
                Text("「${spec.tag}」· ${proposal.sourceIds.size} 条依据 · ${proposal.supportPercent}% 支持")
            } else {
                Text("当前启用的评价不足三条。")
            }
            if (status == ExpressionPreferenceStatus.Approved && decision != null &&
                proposal?.sourceIds.orEmpty().intersect(decision.reviewedSourceIds()).size < 3
            ) {
                Text("已确认的依据不足三条，当前不会使用这条偏好。")
            }
            if (sources.isNotEmpty()) {
                TextButton(onClick = { showSources = !showSources }) {
                    Text(if (showSources) "收起依据" else "查看依据")
                }
                if (showSources) {
                    sources.take(5).forEach { source ->
                        TextButton(enabled = !busy, onClick = { onSource(source) }) {
                            Text(source.entity.userMessage, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (sources.size > 5) Text("显示最近 5 条，共 ${sources.size} 条现存依据。")
                }
            }
            FlowRow {
                if (status == ExpressionPreferenceStatus.Pending && proposal != null) {
                    TextButton(enabled = !busy, onClick = { onDecide(ExpressionPreferenceStatus.Approved) }) { Text("确认偏好") }
                    TextButton(enabled = !busy, onClick = { onDecide(ExpressionPreferenceStatus.Rejected) }) { Text("忽略") }
                } else if (status != ExpressionPreferenceStatus.Pending) {
                    if (status == ExpressionPreferenceStatus.Approved && decision != null) {
                        TextButton(enabled = !busy, onClick = { onEditScene(decision) }) { Text("编辑适用场景") }
                    }
                    TextButton(enabled = !busy, onClick = { onDecide(ExpressionPreferenceStatus.Pending) }) { Text("撤销决定") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpressionPreferenceSceneDialog(
    preference: ExpressionPreferenceEntity,
    onDismiss: () -> Unit,
    onSave: (DialogueScene?) -> Unit,
) {
    var sceneName by rememberSaveable(preference.id, preference.revision) { mutableStateOf(preference.dialogueScene) }
    val eligible = DialogueScene.entries.filter { it.supportsExpressionReference }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑适用场景") },
        text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = sceneName == null, onClick = { sceneName = null }, label = { Text("全部适用") })
                eligible.forEach { scene ->
                    FilterChip(
                        selected = sceneName == scene.name, onClick = { sceneName = scene.name },
                        label = { Text(scene.label) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = sceneName != preference.dialogueScene,
                onClick = { onSave(eligible.find { it.name == sceneName }) },
            ) { Text("保存场景") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun ExpressionLabelDialog(
    tone: ExpressionTone,
    store: ExpressionFeedbackStore,
    onClose: () -> Unit,
    onSaved: (String) -> Unit,
) {
    var name by rememberSaveable(tone) { mutableStateOf("") }
    var error by remember(tone) { mutableStateOf<String?>(null) }
    var busy by remember(tone) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("新增${tone.label}标签") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= ExpressionLabelLimit) { name = it; error = null } },
                    label = { Text("标签名称") },
                    singleLine = true,
                    enabled = !busy,
                    isError = error != null,
                    supportingText = { error?.let { Text(it) } },
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && name.isNotBlank(), onClick = {
                busy = true
                val trimmed = name.trim()
                scope.launch {
                    try {
                        store.addLabel(tone, trimmed)
                        onSaved(trimmed)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: IllegalStateException) {
                        error = failure.message
                    } catch (_: Exception) {
                        error = "标签保存失败，请重试。"
                    } finally {
                        busy = false
                    }
                }
            }) { Text("保存标签") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("取消") } },
    )
}

@Composable
private fun ExpressionConfirmation(
    title: String,
    body: String,
    action: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
