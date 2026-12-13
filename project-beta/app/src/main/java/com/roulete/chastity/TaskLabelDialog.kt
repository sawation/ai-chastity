package com.roulete.chastity

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.roulete.chastity.bridge.ordinaryTaskSchedule

@Composable
internal fun TaskLabelDialog(
    tasks: List<DailyTask>, day: String, initial: Set<String>, value: TaskLabels,
    save: (TaskLabels) -> Unit, dismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf(initial) }
    var choose by remember { mutableStateOf(initial.isEmpty()) }
    var template by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val targets = tasks.filter { it.seriesKey in selected }
    val recurring = targets.isNotEmpty() && targets.all { it.ordinaryTaskSchedule() == "daily" }
    LaunchedEffect(recurring) { if (!recurring) template = false }
    fun commit(next: () -> TaskLabels): Boolean {
        return try {
            save(next())
            message = "已保存到本机"
            true
        } catch (_: IllegalArgumentException) {
            message = "名称须为 1–24 个可见字符，且不能重复。"
            false
        } catch (_: Exception) {
            message = "未保存。请关闭编辑框后重新核对任务与存储空间。"
            false
        }
    }
    val deleting = remove
    if (deleting != null) {
        val source = value.custom.singleOrNull { it.id == deleting }
        val options = value.deletionTargets(deleting)
        var destination by remember(deleting) { mutableStateOf("") }
        val valid = source != null && options.any { it.id == destination }
        val cancel = { remove = null; message = "" }
        AlertDialog(onDismissRequest = cancel, title = { Text("删除分类") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("“${source?.name.orEmpty()}”关联的当前、历史任务和模板将一起更改。所有任务都会保留。")
                if (!valid) Text("分类已变化，请取消后重新选择。", color = MaterialTheme.colorScheme.error)
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                options.forEach { option ->
                    Row(Modifier.fillMaxWidth().clickable { destination = option.id }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = destination == option.id, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (option.id.isEmpty()) option.name else "迁移到 · ${option.name}")
                    }
                }
            }
        }, confirmButton = {
            TextButton(enabled = valid, onClick = {
                if (commit { value.delete(deleting, destination) }) {
                    remove = null
                    edit = null
                    input = ""
                }
            }) { Text(if (destination.isEmpty()) "设为未分类并删除" else "迁移并删除") }
        }, dismissButton = { TextButton(onClick = cancel) { Text("取消") } })
        return
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("本机分类") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("不更改任务内容、审核、奖励或 Bridge 共享范围。")
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
            TextButton(onClick = { choose = !choose }) {
                Text("选择任务 · 已选 ${targets.size} 项" + (if (choose) "  ▴" else "  ▾"))
            }
            if (choose) {
                TextButton(onClick = { selected = if (targets.size == tasks.size) emptySet() else tasks.map { it.seriesKey }.toSet() }) {
                    Text(if (targets.size == tasks.size) "取消全选" else "全选（含已完成及归档）")
                }
                tasks.forEach { task ->
                    val key = task.seriesKey
                    Row(Modifier.fillMaxWidth().clickable {
                        selected = if (key in selected) selected - key else selected + key
                    },verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(key in selected, null)
                        Text("${task.title} · ${value.label(task,day)}" +
                            if (task.bridgeArchived) " · 已归档" else if (task.completed) " · 已完成" else "")
                    }
                }
            }
            if (recurring) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(template, onCheckedChange = { template = it })
                    Text(if (template) " 模板默认 · 含今后周期" else " 仅当前周期 · $day")
                }
                if (template) Text("已有的当前实例设置优先。恢复继承后可见模板默认。")
            } else if (targets.isNotEmpty()) Text("修改当前实例。仅选周期任务可编辑模板。")
            val valid = targets.isNotEmpty() && (!template || recurring)
            fun applyLabel(key: String?) {
                if (commit { value.assign(targets,day,key,template) }) dismiss()
            }
            TextButton(enabled = valid, onClick = { applyLabel(null) }) {
                Text(if (template) "移除模板设置，恢复默认" else "恢复自动 / 继承")
            }
            TextButton(enabled = valid, onClick = { applyLabel("") }) { Text("设为未分类") }
            value.choices.forEach { item ->
                val index = value.custom.indexOf(item)
                TextButton(enabled = valid, onClick = { applyLabel(item.id) }) { Text(item.name) }
                if (index >= 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = index > 0, onClick = { commit { value.move(index,-1) } }) { Text("↑") }
                        TextButton(enabled = index < value.custom.lastIndex, onClick = { commit { value.move(index,1) } }) { Text("↓") }
                        TextButton(onClick = { edit = item.id; input = item.name; remove = null }) { Text("编辑") }
                    }
                }
            }
            OutlinedTextField(input, { input = it }, singleLine = true,
                label = { Text(if (edit == null) "新建分类" else "修改名称") })
            Row {
                TextButton(onClick = {
                    if (commit { value.name(edit,input) }) { input = ""; edit = null; remove = null }
                }) { Text(if (edit == null) "添加" else "保存") }
                edit?.let { id ->
                    TextButton(onClick = { edit = null; input = ""; remove = null }) { Text("取消") }
                    TextButton(onClick = { message = ""; remove = id }) { Text("删除") }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } })
}
