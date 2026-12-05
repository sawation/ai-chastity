package com.roulete.chastity

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DialogueV2Screen(
    provider: String,
    chatGptLinked: Boolean,
    chatGptModel: String,
    chatGptEffort: String,
    chatGptConfirmed: Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val unavailable = dialogueV2Unavailable(provider, chatGptLinked, chatGptModel, chatGptConfirmed)
    val endpoint = remember(context, unavailable, chatGptModel, chatGptEffort) {
        if (unavailable != null) null else DialogueTextEndpoint { prompt ->
            withContext(Dispatchers.IO) {
                ChatGptSubscription.completeText(context, prompt, chatGptModel, chatGptEffort)
            }
        }
    }
    val localRole = remember(context) {
        DialogueRoleSession(DialogueRoleRepository(File(context.noBackupFilesDir, "dialogue-v2-role.json")))
    }
    val historyStore = remember(context, provider, chatGptModel) {
        DialogueV2History.forModel(File(context.noBackupFilesDir, "dialogue-v2-history"), provider, chatGptModel)
    }
    val session = remember(context, localRole, historyStore) {
        val feedbackStore = ExpressionFeedbackStore(context)
        DialogueV2Session(localRole, historyStore, feedbackStore::dialogueReference)
    }
    val state by session.state.collectAsState()
    val roleState by localRole.state.collectAsState()
    val scope = rememberCoroutineScope()
    val scrolling = rememberLazyListState()
    var draft by remember(session) { mutableStateOf("") }
    var useRecentContext by remember(session, endpoint) { mutableStateOf(false) }
    var useExpressionReference by remember(session, endpoint) { mutableStateOf(false) }
    var contextOptionsOpen by remember(session) { mutableStateOf(false) }
    var diagnosticsOpen by remember(session) { mutableStateOf(false) }
    var confirmClear by remember(session) { mutableStateOf(false) }
    var roleSettingsOpen by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reminderEnabled = roleState.local?.reminder?.enabled == true
    val conversationIdle by rememberUpdatedState(!state.busy && !confirmClear && draft.isBlank())

    LaunchedEffect(session) { session.loadHistory() }
    LaunchedEffect(localRole, roleSettingsOpen) { localRole.load() }
    LaunchedEffect(localRole, lifecycle, reminderEnabled, roleSettingsOpen) {
        if (reminderEnabled && !roleSettingsOpen) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                localRole.noteActivity()
                while (isActive) {
                    localRole.tick(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), conversationIdle)
                    delay(15_000L)
                }
            }
        }
    }

    if (roleSettingsOpen) {
        DialogueRoleScreen(localRole, onBack = { roleSettingsOpen = false })
        return
    }

    BackHandler(onBack = onBack)
    val latest = state.turns.lastOrNull()
    LaunchedEffect(session, state.turns.size, latest?.user, latest?.versions?.size) {
        if (state.turns.isNotEmpty()) scrolling.scrollToItem(state.turns.lastIndex)
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清理当前模型的对话？") },
            text = { Text("将删除当前模型在本机保存的 V2 对话、候选和选中版本。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        if (session.clearHistory()) {
                            useRecentContext = false
                            diagnosticsOpen = false
                        }
                    }
                }) { Text("清理对话") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("纯文字对话 V2", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(enabled = !state.busy, onClick = {
                localRole.noteActivity()
                roleSettingsOpen = true
            }) { Text("角色设置") }
            TextButton(onClick = onBack) { Text("返回 V1") }
        }
        if (historyStore != null) {
            Text("本机对话 · $chatGptModel", style = MaterialTheme.typography.bodySmall, maxLines = 1)
            Text("前文默认不随请求发送。", style = MaterialTheme.typography.bodySmall)
            if (!state.historyReady && state.historyError == null) {
                Text("正在读取本机对话…", style = MaterialTheme.typography.bodySmall)
            }
        }
        unavailable?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        roleState.notice?.let { notice ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(notice.wording, modifier = Modifier.weight(1f))
                    TextButton(onClick = localRole::dismissReminder) { Text("关闭提醒") }
                }
            }
        }
        LazyColumn(
            state = scrolling,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(state.turns) { index, turn ->
                val isLatest = index == state.turns.lastIndex
                var showVersions by remember(session, turn.user, isLatest, turn.versions.size) { mutableStateOf(isLatest) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("我：${turn.user}")
                        if (showVersions && turn.versions.size > 1) {
                            turn.versions.forEachIndexed { version, reply ->
                                val title = if (version == 0) "原回复" else "候选 $version"
                                Text(title, style = MaterialTheme.typography.titleSmall)
                                Text(reply)
                                if (version == turn.selectedVersion) {
                                    Text("当前采用", style = MaterialTheme.typography.bodySmall)
                                } else {
                                    TextButton(enabled = !state.busy, onClick = {
                                        scope.launch { session.chooseVersion(index, version) }
                                    }) {
                                        Text("采用$title")
                                    }
                                }
                            }
                        } else {
                            Text("琉璃子：${turn.reply}")
                        }
                        if (turn.versions.size > 1 && !isLatest) {
                            TextButton(onClick = { showVersions = !showVersions }) {
                                Text(if (showVersions) "收起版本" else "查看并选择版本")
                            }
                        }
                        if (isLatest && turn.versions.size < DialogueV2VersionLimit) {
                            TextButton(enabled = !state.busy && endpoint != null, onClick = {
                                val options = DialogueV2Options(useRecentContext, useExpressionReference)
                                scope.launch { session.regenerateLatest(options, endpoint) }
                            }) { Text("生成另一版") }
                        }
                    }
                }
            }
        }
        TextButton(onClick = { contextOptionsOpen = !contextOptionsOpen }) {
            Text(if (contextOptionsOpen) "收起上下文选项" else "上下文选项")
        }
        if (contextOptionsOpen) {
            DialogueV2Option(
                label = "随请求附上当前模型最近两轮摘录",
                checked = useRecentContext,
                enabled = !state.busy,
                onChange = { useRecentContext = it },
            )
            DialogueV2Option(
                label = "参考本地归纳的表达风格",
                checked = useExpressionReference,
                enabled = !state.busy,
                onChange = { useExpressionReference = it },
            )
            if (historyStore != null && (state.turns.isNotEmpty() || state.historyError != null)) {
                TextButton(enabled = !state.busy, onClick = { confirmClear = true }) { Text("清理本机对话") }
            }
        }
        state.diagnostics?.let { diagnostics ->
            TextButton(onClick = { diagnosticsOpen = !diagnosticsOpen }) {
                Text(if (diagnosticsOpen) "收起本地诊断" else "查看最近请求诊断")
            }
            if (diagnosticsOpen) {
                Text(
                    (if (diagnostics.candidate) "候选 · " else "") +
                        "${diagnostics.scene.label} · ${diagnostics.characters}/${diagnostics.characterLimit} 字符" +
                        " · 约 ${diagnostics.estimatedTokens} tokens · 前文 ${diagnostics.recentTurns} 轮",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (diagnostics.hints.isNotEmpty()) {
                    Text("风格参考：${diagnostics.hints.joinToString("、") { it.label }}", style = MaterialTheme.typography.bodySmall)
                }
                diagnostics.roleTone?.let {
                    Text("模拟语气：${it.label}", style = MaterialTheme.typography.bodySmall)
                }
                if (diagnostics.growthHints.isNotEmpty()) {
                    Text("成长风格：${diagnostics.growthHints.joinToString("、") { it.label }}", style = MaterialTheme.typography.bodySmall)
                }
                roleState.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                diagnostics.reference?.let { reference ->
                    Text(
                        "本地评价 ${reference.relatedRecords}/${reference.eligibleRecords} 条相关 · " +
                            "候选正面 ${reference.positiveMatches}、负面 ${reference.negativeMatches}、改写 ${reference.correctionMatches}" +
                            " · 有效偏好 ${reference.approvedRules} 条",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                diagnostics.referenceUses.forEach { use ->
                    val from = when (val source = use.source) {
                        is DialogueReferenceSource.Rule -> "审批规则 ${source.rule.key} · 第 ${source.revision} 版"
                        is DialogueReferenceSource.Sample -> "${source.kind.label}样本 ${source.localCode}"
                    }
                    Text("实际采用「${use.hint.label}」· $from", style = MaterialTheme.typography.bodySmall)
                }
                if (state.referenceUnavailable) {
                    Text("本次跳过了无法读取的本地表达参考。", style = MaterialTheme.typography.bodySmall)
                }
                if (state.styleFlags.isNotEmpty()) {
                    Text("当前版本检查：${state.styleFlags.joinToString("、") { it.label }}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        state.status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.historyError?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            if (!state.historyReady) {
                TextButton(onClick = { scope.launch { session.loadHistory() } }) { Text("重试读取") }
            }
        }
        OutlinedTextField(
            value = draft,
            onValueChange = {
                if (it.length <= DialogueV2InputLimit) {
                    draft = it
                    localRole.noteActivity()
                }
            },
            label = { Text("文字消息") },
            supportingText = { Text("${draft.length}/$DialogueV2InputLimit") },
            maxLines = 3,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            enabled = !state.busy && state.historyReady && endpoint != null && draft.isNotBlank(),
            onClick = {
                val submitted = draft
                val options = DialogueV2Options(useRecentContext, useExpressionReference)
                scope.launch {
                    if (session.submit(submitted, options, endpoint) && draft == submitted) draft = ""
                }
            },
        ) { Text(if (state.busy) "正在回复…" else "发送文字") }
    }
}

@Composable
private fun DialogueV2Option(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}
