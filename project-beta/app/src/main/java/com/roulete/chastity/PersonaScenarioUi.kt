package com.roulete.chastity

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.UUID
import org.json.JSONArray

@Composable
internal fun LabScenarioLibraryDialog(
    collections: List<LabScenarioCollection>, seed: List<LabScene>, busy: Boolean, notice: String?,
    save: (UUID?, String, LabCollectionKind, List<LabScene>) -> Unit,
    use: (LabScenarioCollection) -> Unit, close: () -> Unit,
) {
    var parent by remember { mutableStateOf<LabScenarioCollection?>(null) }
    var edit by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(LabCollectionKind.Development) }
    var body by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    fun open(source: LabScenarioCollection?) {
        parent = source
        label = source?.label.orEmpty()
        kind = source?.kind ?: LabCollectionKind.Development
        body = JSONArray((source?.scenes ?: seed).map(LabScene::json)).toString(2)
        error = null
        edit = true
    }
    AlertDialog(onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (edit) "保存独立集合版本" else "场景集合版本库") },
        text = {
            Column(Modifier.heightIn(max = 470.dp).verticalScroll(rememberScrollState())) {
                (error ?: notice)?.let { Text(it) }
                if (edit) {
                    OutlinedTextField(label, { if (it.length <= 80) label = it }, label = { Text("集合名称") })
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        LabCollectionKind.entries.forEach { value ->
                            FilterChip(kind == value, { kind = value }, { Text(value.label) }, enabled = !busy && parent == null)
                        }
                    }
                    OutlinedTextField(body, { if (it.length <= PersonaLabImportLimit) body = it },
                        label = { Text("场景 JSON／JSONL") }, maxLines = 12, minLines = 4, enabled = !busy)
                    if (kind == LabCollectionKind.Holdout) Text("留出输入与开发、回归以及已使用材料分开。显式开封后只保留历史结果。")
                    TextButton(enabled = !busy && label.isNotBlank(), onClick = {
                        try {
                            save(parent?.id, label, kind, parseLabScenes(body))
                            edit = false
                        } catch (failure: Exception) { error = failure.message ?: "无法读取场景 JSON。" }
                    }) { Text("保存为新版本") }
                } else {
                    TextButton(enabled = !busy, onClick = { open(null) }) { Text("从所选草稿场景创建集合") }
                    collections.asReversed().forEach { edition ->
                        Text("${edition.kind.label} · ${edition.label} · ${edition.scenes.size} 场 · ${edition.id.toString().take(8)}")
                        Text("父版 ${edition.parent?.toString()?.take(8) ?: "首次保存"} · SHA-256 ${edition.revisionHash.take(12)}")
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(enabled = !busy, onClick = { use(edition) }) {
                                Text(if (edition.kind == LabCollectionKind.Holdout) "准备独立留出评估" else "选入草稿")
                            }
                            TextButton(enabled = !busy, onClick = { open(edition) }) { Text("查看／编辑为新版本") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { if (edit) edit = false else close() }) { Text(if (edit) "返回" else "关闭") } },
    )
}
