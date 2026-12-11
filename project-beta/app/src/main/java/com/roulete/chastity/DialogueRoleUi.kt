package com.roulete.chastity

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DialogueRoleScreen(
    session: DialogueRoleSession,
    onBack: () -> Unit,
    showReminders: Boolean = true,
    onSafeSkills: (() -> Unit)? = null,
) {
    val state by session.state.collectAsState()
    val local = state.local
    val scope = rememberCoroutineScope()
    var writing by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<String?>(null) }

    fun save(message: String, operation: suspend () -> Boolean) {
        if (writing) return
        writing = true
        saved = null
        scope.launch {
            try {
                if (operation()) saved = message
            } finally {
                writing = false
            }
        }
    }

    BackHandler(onBack = onBack)
    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            TextButton(onClick = onBack) { Text("返回聊天") }
            Text("本地角色设置", style = MaterialTheme.typography.headlineSmall)
            if (onSafeSkills != null) {
                Text("当前发送使用七项已审核的安全角色投影。原 V4 包保留在本机，缺少独立的 social-intent 文件，原 SYSTEM 含与普通聊天隔离的内容。")
                TextButton(onClick = onSafeSkills) { Text("安全聊天 Skill 与版本") }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            saved?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        }
        if (local != null) {
            item {
                Text("情绪连续性", style = MaterialTheme.typography.titleMedium)
                    RoleCheckbox("聊天时使用模拟语气", local.moodEnabled, !writing) { enabled ->
                    save("已保存模拟语气设置。") { session.setMoodEnabled(enabled) }
                }
                Text("这些是本机模拟参数，闲置时会逐渐恢复到基线。", style = MaterialTheme.typography.bodySmall)
                val mood = local.mood.at(System.currentTimeMillis())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DialogueMoodDimension.entries.forEach { axis ->
                        Text("${axis.label} ${mood[axis].roundToInt()}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                GrowthSettings(
                    local.growth,
                    enabled = !writing,
                    onConfirm = { hints -> save("已确认成长人格。") { session.confirmGrowth(hints) } },
                    onFreeze = { freeze ->
                        save(if (freeze) "已冻结成长人格。" else "已解除冻结。") { session.setFrozen(freeze) }
                    },
                    onRestore = { id -> save("已创建恢复版本。") { session.restoreGrowth(id) } },
                )
            }
            if (showReminders) item {
                ReminderSettings(local.reminder, enabled = !writing) { settings ->
                    save("已保存提醒设置。") { session.configureReminder(settings) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GrowthSettings(
    growth: DialogueGrowth,
    enabled: Boolean,
    onConfirm: (Set<DialogueStyleHint>) -> Unit,
    onFreeze: (Boolean) -> Unit,
    onRestore: (Long) -> Unit,
) {
    var selected by remember(growth.current) { mutableStateOf(growth.current.hints.toSet()) }
    var showHistory by remember { mutableStateOf(false) }
    Text("成长人格", style = MaterialTheme.typography.titleMedium)
    Text("当前为第 ${growth.current.id} 版。可确认最多 $GrowthHintLimit 项闲聊风格。")
    RoleCheckbox("冻结成长版本", growth.frozen, enabled, onFreeze)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DialogueStyleHint.entries.forEach { hint ->
            FilterChip(
                selected = hint in selected,
                enabled = enabled && !growth.frozen && (hint in selected || selected.size < GrowthHintLimit),
                onClick = { selected = if (hint in selected) selected - hint else selected + hint },
                label = { Text(hint.label) },
            )
        }
    }
    Button(
        enabled = enabled && !growth.frozen && selected != growth.current.hints.toSet(),
        onClick = { onConfirm(selected) },
    ) { Text("确认新版") }
    TextButton(onClick = { showHistory = !showHistory }) { Text(if (showHistory) "收起版本记录" else "查看版本记录") }
    if (showHistory) {
        growth.versions.asReversed().forEach { version ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val labels = version.hints.joinToString("、") { it.label }.ifBlank { "基础风格" }
                val restored = version.restoredFrom?.let { " · 恢复自第 $it 版" }.orEmpty()
                Text("第 ${version.id} 版 · $labels$restored", modifier = Modifier.weight(1f))
                if (version != growth.current) {
                    TextButton(enabled = enabled && !growth.frozen, onClick = { onRestore(version.id) }) {
                        Text("恢复此版")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderSettings(
    saved: DialogueReminderSettings,
    enabled: Boolean,
    onSave: (DialogueReminderSettings) -> Unit,
) {
    var active by remember(saved) { mutableStateOf(saved.enabled) }
    var topic by remember(saved) { mutableStateOf(saved.topic) }
    var scheduled by remember(saved) { mutableStateOf(formatMinute(saved.scheduledMinute)) }
    var quietStart by remember(saved) { mutableStateOf(formatMinute(saved.quietStart)) }
    var quietEnd by remember(saved) { mutableStateOf(formatMinute(saved.quietEnd)) }
    val minutes = listOf(scheduled, quietStart, quietEnd).map(::parseMinute)
    val settings = if (minutes.any { it == null }) null else DialogueReminderSettings(
        active, topic, checkNotNull(minutes[0]), checkNotNull(minutes[1]), checkNotNull(minutes[2]),
    )

    Text("主动对话提醒", style = MaterialTheme.typography.titleMedium)
    Text("仅在纯文字 V2 前台闲置时显示，至少间隔 24 小时。", style = MaterialTheme.typography.bodySmall)
    RoleCheckbox("允许可选提醒", active, enabled) { active = it }
    if (active) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DialogueReminderTopic.entries.forEach { option ->
                FilterChip(
                    selected = topic == option,
                    enabled = enabled,
                    onClick = { topic = option },
                    label = { Text(option.label) },
                )
            }
        }
        ReminderTimeField("允许提醒的时间", scheduled, enabled) { scheduled = it }
        ReminderTimeField("免打扰开始", quietStart, enabled) { quietStart = it }
        ReminderTimeField("免打扰结束", quietEnd, enabled) { quietEnd = it }
        Text("免打扰可跨午夜，起止相同表示全天静默。", style = MaterialTheme.typography.bodySmall)
    }
    val changed = if (active) settings != null && settings != saved else saved.enabled
    Button(enabled = enabled && changed, onClick = {
        if (active) settings?.let(onSave) else onSave(saved.copy(enabled = false))
    }) { Text("保存提醒设置") }
}

@Composable
private fun ReminderTimeField(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 5) onChange(it) },
        label = { Text(label) },
        placeholder = { Text("HH:mm") },
        isError = value.length == 5 && parseMinute(value) == null,
        enabled = enabled,
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun RoleCheckbox(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = onChange)
        Text(label)
    }
}

private fun formatMinute(minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60)

private val timePattern = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

private fun parseMinute(text: String): Int? =
    if (timePattern.matches(text)) text.take(2).toInt() * 60 + text.takeLast(2).toInt() else null
