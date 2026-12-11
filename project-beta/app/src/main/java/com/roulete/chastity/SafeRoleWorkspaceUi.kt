package com.roulete.chastity

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val SafeRoleWorkspaceFile = "ruriko-safe-workspace.json"

private data class RoleVersionIntent(val title: String, val pack: SafeRolePack)

@Composable
internal fun SafeRoleWorkspaceDialog(
    workspace: SafeRoleWorkspace,
    packaged: RurikoSkillRouter,
    continuity: ChatContinuity = ChatContinuity(),
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var history by remember(workspace) { mutableStateOf<List<SafeRoleVersion>?>(null) }
    var module by remember { mutableStateOf(RurikoV4TextModule.Speech) }
    var pending by remember { mutableStateOf<RoleVersionIntent?>(null) }
    var compared by remember { mutableStateOf<SafeRoleVersion?>(null) }
    var editStyles by remember { mutableStateOf(false) }
    var markdownDraft by remember { mutableStateOf<Map<RurikoV4TextModule, String>?>(null) }
    var offerExport by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val head = history?.firstOrNull()
    val current = head?.pack ?: SafeRolePack()
    var styleDraft by remember(head?.id) { mutableStateOf(current.styles) }
    var draft by remember(module, head?.id) { mutableStateOf(current.additions(module).joinToString("\n") { it.wording }) }
    val eligible = SafeRoleLine.entries.filter { it.module == module }
    val original = remember(packaged, module) { runCatching { packaged.labModule(module) }.getOrNull() }
    val export = rememberReviewedDocumentExport(context) { ok ->
        notice = if (ok) "已导出安全角色包。" else "角色包未写入。"
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val candidate = withContext(Dispatchers.IO) { readSafeRoleDocument(context, uri) }
                    pending = RoleVersionIntent("导入并启用安全工作副本？", candidate)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (invalid: RoleMarkdownException) {
                    notice = "未导入。${invalid.detail}。"
                } catch (_: Exception) {
                    notice = "未导入。请检查角色包格式、字段和文件大小。"
                } finally {
                    busy = false
                }
            }
        }
    }
    LaunchedEffect(workspace) {
        try {
            history = withContext(Dispatchers.IO) { workspace.history() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (invalid: RoleMarkdownException) {
            notice = "无法读取角色工作副本。${invalid.detail}。"
        } catch (_: Exception) {
            notice = "无法读取角色工作副本。"
        }
    }

    fun enable(intent: RoleVersionIntent) {
        val expected = head?.id
        pending = null
        busy = true
        scope.launch {
            try {
                history = withContext(Dispatchers.IO) {
                    if (intent.pack.markdown != null) {
                        RoleMarkdown.requireCompatible(continuity.condensedRole, continuity.legacyRoleProjection)
                        DialoguePromptBuilder.build("你好", emptyList(), false, null,
                            persona = packaged.withWorkingCopy(SafeRoleVersion(UUID(0, 0), 0, intent.pack)), continuity = continuity)
                    }
                    workspace.save(intent.pack, expected)
                    workspace.history()
                }
                markdownDraft = null
                notice = "已保存并启用新版本。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: RoleMarkdownException) {
                notice = "未启用。${invalid.detail}。"
            } catch (invalid: PersonaConfigurationException) {
                notice = "未启用。${invalid.asset}。"
            } catch (_: Exception) {
                history = withContext(Dispatchers.IO) { runCatching { workspace.history() }.getOrNull() }
                notice = "未保存。请检查当前版本和存储空间。"
            } finally {
                busy = false
            }
        }
    }

    val action = pending
    val previous = compared
    if (action != null || previous != null || offerExport) {
        val target = action?.pack ?: previous?.pack
        val diff = target?.diffFrom(current).orEmpty()
        fun dismiss() { pending = null; compared = null; offerExport = false }
        AlertDialog(
            onDismissRequest = ::dismiss,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(action?.title ?: if (offerExport) "导出安全角色包？" else "版本差异 · 当前 → 所选") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (offerExport) Text(if (current.markdown != null) "此文件含七份自定义原文。请确认要把原文保存到你选择的位置。" else "文件包含审核句式编号和已选风格参数。")
                    else if (diff.isEmpty()) Text("工作副本内容相同。")
                    else diff.forEach { (field, value) ->
                        Text(roleMarkdownPath(field), style = MaterialTheme.typography.labelLarge)
                        val builtin = runCatching { packaged.labModule(field) }.getOrNull()
                        val before = if (current.markdown?.containsKey(field) == true) value.before else listOfNotNull(builtin) + value.before
                        val after = if (target?.markdown?.containsKey(field) == true) value.after else listOfNotNull(builtin) + value.after
                        Text("当前\n" + before.joinToString("\n").ifEmpty { "内置正文不可用" })
                        Text("目标\n" + after.joinToString("\n").ifEmpty { "内置正文不可用" })
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    when {
                        action != null -> enable(action)
                        offerExport -> {
                            offerExport = false
                            export(ReviewedDocument(ReviewedDocumentType.Json, "ruriko-safe-role.json", current.packageJson().toString(2)))
                        }
                        previous != null -> {
                            compared = null
                            pending = RoleVersionIntent("从所选历史创建并启用新版本？", previous.pack)
                        }
                    }
                }) { Text(if (action != null || offerExport) "确认" else "回滚到所选") }
            },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("取消") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("安全聊天 Skill") },
        text = {
            Column(
                Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(head?.label ?: "内置版本", style = MaterialTheme.typography.labelMedium)
                notice?.let { Text(it) }
                val documents = markdownDraft
                TextButton(enabled = !busy && history != null, onClick = {
                    if (documents != null) markdownDraft = null
                    else try {
                        markdownDraft = current.markdown ?: packaged.required().toMap()
                        if (module !in RurikoSkillRouter.requiredModules) module = RurikoV4TextModule.System
                    } catch (invalid: PersonaConfigurationException) {
                        notice = "无法创建正文工作副本。${invalid.asset} 无法读取。"
                    }
                }) { Text(if (documents == null) "编辑七份完整 Markdown" else "退出正文草稿") }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    (if (documents == null) RurikoV4TextModule.entries else RurikoSkillRouter.requiredModules).forEach { field ->
                        FilterChip(selected = field == module, enabled = !busy, onClick = { module = field }, label = { Text(field.label) })
                    }
                }
                if (documents != null) {
                    val body = documents[module].orEmpty()
                    Text("启用后，正式普通对话使用这七份正文。既有风格参数与审核补充句式仍会附加。")
                    OutlinedTextField(
                        value = body,
                        onValueChange = { updated ->
                            if (updated.length <= RoleMarkdownModuleLimit * 4) markdownDraft = documents + (module to updated)
                            else notice = "文本未粘贴。${roleMarkdownPath(module)} 超过可编辑上限。"
                        },
                        enabled = !busy,
                        label = { Text(roleMarkdownPath(module)) },
                        minLines = 7, maxLines = 14,
                        supportingText = { Text("${body.length} / $RoleMarkdownModuleLimit 字符") },
                    )
                    TextButton(enabled = !busy, onClick = {
                        try {
                            pending = RoleVersionIntent("预览并启用七份完整正文？", current.copy(markdown = documents))
                        } catch (invalid: RoleMarkdownException) {
                            notice = invalid.detail
                        }
                    }) { Text("预览正文差异") }
                } else {
                    Text("内置 · ${module.label}", style = MaterialTheme.typography.labelLarge)
                    Text(packaged.provenance(module), style = MaterialTheme.typography.labelSmall)
                    Text(original ?: "无法读取该内置模块。")
                    packaged.sourceDifferences().filter { it.name == module.reviewedSource }.forEach { Text(it.reason) }
                }
                if (documents == null && eligible.isNotEmpty()) {
                    OutlinedTextField(
                        value = draft, onValueChange = { draft = it.take(180) }, enabled = !busy && history != null,
                        label = { Text("工作副本补充句式") }, maxLines = 4,
                        supportingText = { Text("逐行编辑已审核句式。保存后用于后续普通聊天。") },
                    )
                    eligible.forEach { line ->
                        TextButton(enabled = !busy && line.wording !in draft.lineSequence(), onClick = {
                            draft = (draft.trimEnd() + "\n" + line.wording).trim().take(180)
                        }) { Text(line.wording) }
                    }
                    TextButton(enabled = !busy && history != null && original != null, onClick = {
                        val pack = runCatching { current.withText(module, draft) }.getOrNull()
                        if (pack == null) notice = "仅可保存本模块的审核句式，每行一条。"
                        else pending = RoleVersionIntent("保存并启用新版本？", pack)
                    }) { Text("保存版本") }
                }
                if (documents == null) TextButton(onClick = { editStyles = !editStyles }) {
                    Text(if (editStyles) "收起风格参数" else "编辑风格参数")
                }
                if (documents == null && editStyles) {
                    ReviewedStyle.entries.forEach { style ->
                        Text(style.label, style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(-1 to "淡化", 0 to "沿用内置", 1 to "突出").forEach { (value, label) ->
                                FilterChip(selected = (styleDraft[style] ?: 0) == value, enabled = !busy,
                                    onClick = { styleDraft = if (value == 0) styleDraft - style else styleDraft + (style to value) },
                                    label = { Text(label) })
                            }
                        }
                    }
                    TextButton(enabled = !busy && history != null && styleDraft != current.styles, onClick = {
                        pending = RoleVersionIntent("保存并启用风格参数？", current.copy(styles = styleDraft))
                    }) { Text("保存风格版本") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(enabled = !busy && history != null, onClick = {
                        import.launch(arrayOf("application/json", "text/plain"))
                    }) { Text("导入角色包") }
                    TextButton(enabled = !busy && history != null, onClick = { offerExport = true }) { Text("导出角色包") }
                    TextButton(enabled = !busy && history != null, onClick = {
                        pending = RoleVersionIntent("恢复内置版本？", SafeRolePack())
                    }) { Text("恢复默认") }
                }
                if (!history.isNullOrEmpty()) Text("版本历史 · 最近 16 份", style = MaterialTheme.typography.labelLarge)
                history.orEmpty().forEach { version ->
                    TextButton(enabled = !busy, onClick = { compared = version }) {
                        Text("${DateFormat.getDateTimeInstance().format(Date(version.at))} · ${version.id.toString().take(8)}" +
                            if (version.id == head?.id) " · 当前" else "")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

@Composable
internal fun SafeRoleWorkspaceEntry(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val workspace = remember(context) { SafeRoleWorkspace(File(context.noBackupFilesDir, SafeRoleWorkspaceFile)) }
    val packaged = remember(context) {
        RurikoSkillRouter { path -> context.assets.open(path).bufferedReader().use { it.readText() } }
    }
    val settings = context.getSharedPreferences("dialogue-continuity", android.content.Context.MODE_PRIVATE)
    val continuity = ChatContinuity(
        inputTokens = settings.getInt("tokens", 6000).coerceIn(2000, 32000),
        condensedRole = settings.getBoolean("condensedRole", false),
        legacyRoleProjection = settings.getBoolean("legacyRoleProjection", false),
    )
    SafeRoleWorkspaceDialog(workspace, packaged.withReviewedOriginal(!continuity.legacyRoleProjection), continuity, onClose)
}
