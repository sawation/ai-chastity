package com.roulete.chastity

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val privateLibraryDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
private enum class VersionScreen { List, View, Edit, Metadata, Confirmation }

@Composable
internal fun PersonaVersionLibraryDialog(
    repo: PersonaLabRepository,
    base: PersonaLibraryBase,
    template: () -> SafeRolePack,
    resolveLegacy: (LabVersion) -> SafeRolePack,
    checkBudget: (PersonaSelection) -> Int?,
    stillScoped: () -> Boolean,
    onChange: (LabWorkspace) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var workspace by remember(repo) { mutableStateOf<LabWorkspace?>(null) }
    var error by remember(repo) { mutableStateOf<String?>(null) }
    var busy by remember(repo) { mutableStateOf(false) }
    var showArchived by remember(repo) { mutableStateOf(false) }
    var screen by remember(repo) { mutableStateOf(VersionScreen.List) }
    var selected by remember(repo) { mutableStateOf<UUID?>(null) }
    var edit by remember(repo) { mutableStateOf<LabVersion?>(null) }
    var review by remember(repo) { mutableStateOf<Pair<PersonaReview, Int?>?>(null) }
    var simpleConfirm by remember(repo) { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var module by remember(repo) { mutableStateOf(RurikoV4TextModule.System) }
    val current = workspace?.let { runCatching { it.personaSelection(base.initial) }.getOrNull() }
    val item = workspace?.versions?.firstOrNull { it.id == selected }

    fun operation(action: () -> LabWorkspace, then: (LabWorkspace) -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val state = withContext(Dispatchers.IO) {
                    check(stillScoped()) { "账户已改变，请重新打开角色版本库。" }
                    action()
                }
                if (!stillScoped()) { onClose(); return@launch }
                workspace = state
                onChange(state)
                then(state)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "操作失败，原有数据仍保留。"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(repo) { operation({ repo.installCatalog(base.seeds) }) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) operation({
            val role = checkNotNull(context.contentResolver.openInputStream(uri)).use { importPersona(it.readLabText(), "导入角色") }
            repo.applyImport(LabImport(libraryVersions = listOf(role)))
        }, { state -> selected = state.versions.last().id; screen = VersionScreen.View })
    }
    val export = rememberReviewedDocumentExport(context) { saved -> if (!saved) error = "角色文件未导出。" }

    fun back() {
        if (busy) return
        error = null
        simpleConfirm = null
        screen = when (screen) {
            VersionScreen.List -> { onClose(); VersionScreen.List }
            VersionScreen.View -> VersionScreen.List
            else -> if (item == null) VersionScreen.List else VersionScreen.View
        }
    }

    fun reviewChange(version: LabVersion, rollback: Boolean) {
        var checked: Pair<PersonaReview, Int?>? = null
        operation({
            repo.read().also { state ->
                val decision = state.reviewPersona(version.id, base.initial, rollback)
                checked = decision to checkBudget(decision.target)
            }
        }, {
            review = checkNotNull(checked)
            screen = VersionScreen.Confirmation
        })
    }

    fun exportVersion(version: LabVersion) {
        try {
            val payload = version.exportPersona().toString(2)
            export(ReviewedDocument(ReviewedDocumentType.Json, "persona-version-${version.id.toString().take(8)}.json", payload))
        } catch (failure: Exception) { error = failure.message ?: "不能导出这个版本。" }
    }

    val confirmation = simpleConfirm
    AlertDialog(
        onDismissRequest = { if (confirmation != null) simpleConfirm = null else back() },
        properties = privateLibraryDialog,
        title = { Text(when {
            confirmation != null -> "确认版本操作"
            screen == VersionScreen.List -> "角色版本库"
            screen == VersionScreen.Confirmation -> "审核正式角色变更"
            else -> item?.label ?: "新角色"
        }) },
        text = {
            val scroll = key(screen, confirmation, selected) { rememberScrollState() }
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) Text("正在检查本机版本…")
                if (confirmation != null) Text(confirmation.first)
                else when (screen) {
                    VersionScreen.List -> {
                        current?.let { Text("当前正式聊天 · ${it.version.label}\n${it.version.id}", style = MaterialTheme.typography.titleSmall) }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(enabled = !busy && workspace != null, onClick = { import.launch(arrayOf("*/*")) }) { Text("导入 JSON") }
                            TextButton(enabled = !busy && workspace != null, onClick = {
                                try {
                                    selected = null
                                    edit = LabVersion(UUID.randomUUID(), "新角色", template())
                                    screen = VersionScreen.Edit
                                } catch (failure: Exception) { error = failure.message ?: "无法读取模板。" }
                            }) { Text("从模板创建") }
                            FilterChip(showArchived, { showArchived = !showArchived }, { Text("显示归档") }, enabled = !busy)
                        }
                        workspace?.versions.orEmpty().filter { showArchived || !it.archived }.asReversed().forEach { row ->
                            TextButton(enabled = !busy, onClick = {
                                selected = row.id; module = RurikoV4TextModule.System; error = null; screen = VersionScreen.View
                            }) {
                                val published = workspace?.publications.orEmpty().any { it.version == row.id }
                                Text("${row.label} · ${when {
                                    current?.version?.id == row.id -> "正式使用中"
                                    row.archived -> "已归档"
                                    published -> "发布历史"
                                    else -> row.origin.label
                                }}")
                            }
                        }
                    }
                    VersionScreen.View -> if (item != null) {
                        val checked = remember(item) { runCatching { item.checkedManifest() } }
                        val related = workspace?.runs.orEmpty().filter { run -> run.roles.any { it.id == item.id } }
                        val parent = workspace?.versions?.firstOrNull { it.id == item.parent }
                        Text("${item.origin.label} · ${item.id}")
                        Text("创建时间 ${if (item.at == 0L) "旧记录未提供" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.at))}")
                        Text("父版 ${parent?.label ?: item.parent ?: "无"} · 来源 ID ${item.importedFrom ?: "无"}")
                        item.importedSource?.let { source ->
                            Text("导入来源 · ${source.origin?.label ?: "未提供"} · 父版 ${source.parent ?: "无"}" +
                                if (source.at == 0L) "" else " · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(source.at))}")
                        }
                        Text("相关实验 ${related.size} · 真人评审 ${related.sumOf { it.reviews.size }}")
                        related.forEach { Text(it.id.toString()) }
                        if (item.notes.isNotBlank()) Text(item.notes)
                        val content = checked.getOrNull()
                        if (content != null) {
                            Text("内容 SHA-256 ${content.content}")
                            item.preflight(content).forEach { Text(it, color = MaterialTheme.colorScheme.error) }
                            PersonaModules(module, { module = it }, editable = true)
                            Text(content.modules[module.file] ?: "旧记录未保存这个模块的独立正文")
                            item.pack.markdown?.get(module)?.let { Text(it) }
                            item.pack.additions(module).forEach { Text("旧式审核句式 · ${it.wording}") }
                            if (module == RurikoV4TextModule.Core) item.pack.styleGuidance().forEach { Text("旧式语言设置 · $it") }
                            if (parent != null) {
                                Text("自父版更改 · " + item.pack.diffFrom(parent.pack).keys.joinToString { it.file }.ifEmpty { "正文一致" })
                                item.pack.diffFrom(parent.pack)[module]?.let { diff -> Text("父版\n" + diff.before.joinToString("\n")) }
                            }
                        } else Text(checked.exceptionOrNull()?.message ?: "校验失败", color = MaterialTheme.colorScheme.error)
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(enabled = !busy && content != null && item.pack.markdown != null && item.pack.lines.isEmpty() && item.pack.styles.isEmpty(), onClick = { edit = item; screen = VersionScreen.Edit }) { Text("编辑为新修订") }
                            if (content != null && item.preflight(content).any { !it.startsWith("模块正文重复") }) {
                                TextButton(enabled = !busy, onClick = {
                                    simpleConfirm = "展开当前安全投影和适用于七份常驻模块的旧语气设置，生成独立草稿？旧版本与可选模块保持原样。" to {
                                        try {
                                            edit = item.copy(pack = resolveLegacy(item))
                                            screen = VersionScreen.Edit
                                        } catch (failure: Exception) { error = failure.message ?: "无法解析旧角色正文。" }
                                    }
                                }) { Text("展开旧版为新草稿") }
                            }
                            TextButton(enabled = !busy, onClick = { edit = item; screen = VersionScreen.Metadata }) { Text("名称与备注") }
                            TextButton(enabled = !busy && content != null, onClick = {
                                operation({ repo.saveVersion(item.id, (item.label.take(60) + " 副本"), item.pack, item.notes, copy = true) },
                                    { state -> selected = state.versions.last().id })
                            }) { Text("复制") }
                            TextButton(enabled = !busy && content != null, onClick = {
                                simpleConfirm = "将此角色的原文和版本元数据保存到所选位置？" to { exportVersion(item) }
                            }) { Text("导出") }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(enabled = !busy && current?.version?.id != item.id, onClick = {
                                operation({ repo.archiveVersion(item.id, !item.archived, base.initial) })
                            }) { Text(if (item.archived) "取消归档" else "归档") }
                            TextButton(enabled = !busy && current?.version?.id != item.id, onClick = {
                                simpleConfirm = "永久删除这个未被引用的版本？" to {
                                    operation({ repo.deleteVersion(item.id, base.initial) }, { selected = null; screen = VersionScreen.List })
                                }
                            }) { Text("删除") }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            val official = workspace?.publications.orEmpty().any { it.version == item.id } || item.origin == PersonaOrigin.PreviousOfficial
                            TextButton(enabled = !busy && content != null && !item.archived && current?.version?.id != item.id && item.origin != PersonaOrigin.PreviousOfficial,
                                onClick = { reviewChange(item, false) }) { Text("审核后发布") }
                            if (official) TextButton(enabled = !busy && current?.version?.id != item.id, onClick = { reviewChange(item, true) }) { Text("审核后恢复") }
                        }
                    }
                    VersionScreen.Edit, VersionScreen.Metadata -> edit?.let { draft ->
                        var name by remember(draft.id, screen) { mutableStateOf(draft.label) }
                        var notes by remember(draft.id, screen) { mutableStateOf(draft.notes) }
                        OutlinedTextField(name, { if (it.length <= 64) name = it }, label = { Text("版本名称") })
                        OutlinedTextField(notes, { if (it.length <= 800) notes = it }, label = { Text("版本备注") })
                        if (screen == VersionScreen.Edit) {
                            PersonaModules(module, { module = it }, editable = !busy)
                            var texts by remember(draft.id, screen) { mutableStateOf(draft.pack.markdown.orEmpty()) }
                            OutlinedTextField(texts[module].orEmpty(), { value ->
                                if (value.length <= RoleMarkdownModuleLimit) texts = texts + (module to value)
                                else error = "该模块超过本机长度限制，正文没有改动。"
                            }, label = { Text(roleMarkdownPath(module)) }, minLines = 7, maxLines = 14, modifier = Modifier.fillMaxWidth())
                            var showReviewed by remember(draft.id) { mutableStateOf(false) }
                            TextButton(enabled = !busy, onClick = { showReviewed = !showReviewed }) {
                                Text(if (showReviewed) "收起审核语言选项" else "审核语言选项")
                            }
                            if (showReviewed) {
                                Text("点选现有审核句式可加入当前草稿；你可以直接修改或移除。")
                                fun addLine(target: RurikoV4TextModule, wording: String) {
                                    val body = texts[target].orEmpty()
                                    if (wording in body.lineSequence()) return
                                    val updated = body + (if (body.endsWith('\n')) "" else "\n") + wording
                                    if (updated.length <= RoleMarkdownModuleLimit) { texts = texts + (target to updated); module = target }
                                    else error = "加入后会超过模块长度，正文没有改动。"
                                }
                                SafeRoleLine.entries.filter { it.module == module }.forEach { line ->
                                    TextButton(enabled = !busy, onClick = { addLine(module, line.wording) }) { Text(line.wording) }
                                }
                                ReviewedStyle.entries.forEach { style ->
                                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                                        TextButton(enabled = !busy, onClick = { addLine(RurikoV4TextModule.Core, style.lighter) }) { Text("${style.label} · 弱") }
                                        TextButton(enabled = !busy, onClick = { addLine(RurikoV4TextModule.Core, style.stronger) }) { Text("${style.label} · 强") }
                                    }
                                }
                            }
                            TextButton(enabled = !busy, onClick = {
                                operation({
                                    val pack = SafeRolePack(markdown = texts)
                                    repo.saveVersion(item?.id, name, pack, notes)
                                }, { state -> selected = state.versions.last().id; screen = VersionScreen.View })
                            }) { Text("另存独立修订") }
                            TextButton(enabled = !busy, onClick = {
                                operation({ repo.saveVersion(item?.id, name, SafeRolePack(markdown = texts), notes, ablation = true) },
                                    { state -> selected = state.versions.last().id; screen = VersionScreen.View })
                            }) { Text("另存实验消融版") }
                        } else if (item != null) {
                            TextButton(enabled = !busy, onClick = {
                                operation({ repo.renameVersion(item.id, name, notes) }, { screen = VersionScreen.View })
                            }) { Text("保存名称与备注") }
                        }
                    }
                    VersionScreen.Confirmation -> review?.let { (decision, estimate) ->
                        Text("当前 · ${decision.current.version.label}\n目标 · ${decision.target.version.label}")
                        Text("目标正文完整性已核对 · ${decision.intent.targetHash}")
                        Text("固定样本的应用侧输入估算 · ${estimate?.let { "$it tokens" } ?: "未提供"}")
                        Text("相关实验 ${decision.experiments} · 真人评审 ${if (decision.reviewed == 0) "无" else decision.reviewed}")
                        Text("只变更这个本机范围的正式角色。")
                        if (decision.changed.isEmpty()) Text("已保存正文与风格设置一致。")
                        decision.changed.forEach { (changed, diff) ->
                            Text(roleMarkdownPath(changed), style = MaterialTheme.typography.titleSmall)
                            Text("当前\n${diff.before.joinToString("\n")}")
                            Text("目标\n${diff.after.joinToString("\n")}")
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (confirmation != null) TextButton(enabled = !busy, onClick = { simpleConfirm = null; confirmation.second() }) { Text("明确确认") }
            else if (screen == VersionScreen.Confirmation && review != null) TextButton(enabled = !busy, onClick = {
                val decision = checkNotNull(review).first
                operation({
                    checkBudget(decision.target)
                    repo.confirmPublication(decision.intent, base.initial)
                }, { screen = VersionScreen.View })
            }) { Text(if (review?.first?.rollback == true) "确认恢复这个角色" else "确认发布为正式角色") }
            else TextButton(enabled = !busy, onClick = ::back) { Text(if (screen == VersionScreen.List) "关闭" else "返回") }
        },
        dismissButton = {
            if (confirmation != null || screen == VersionScreen.Confirmation) TextButton(enabled = !busy, onClick = {
                if (confirmation != null) simpleConfirm = null else back()
            }) { Text("取消") }
        },
    )
}

@Composable
private fun PersonaModules(module: RurikoV4TextModule, onPick: (RurikoV4TextModule) -> Unit, editable: Boolean) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        RurikoSkillRouter.requiredModules.forEach { choice ->
            FilterChip(choice == module, { onPick(choice) }, { Text(choice.file) }, enabled = editable)
        }
    }
}
