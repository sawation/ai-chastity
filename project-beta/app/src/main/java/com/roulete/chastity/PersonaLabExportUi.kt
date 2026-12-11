package com.roulete.chastity

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.UUID

@Composable
internal fun LabExportDialog(run: LabExperiment, initialMode: LabExportMode, baseline: LabExperiment?, close: () -> Unit,
    export: (LabExportPacket) -> Unit,
) {
    var mode by remember(run.id) { mutableStateOf(initialMode) }
    var role by remember(run.id) { mutableStateOf<UUID?>(null) }
    var scene by remember(run.id) { mutableStateOf<String?>(null) }
    var privacy by remember(run.id) { mutableStateOf(emptyMap<LabContent, LabDisclosure>()) }
    var confirmedPreview by remember(run.id) { mutableStateOf<LabExportPacket?>(null) }
    val scenes = run.allSlots.map(LabSlot::scene).distinct()
    val spec = LabExportSpec(mode, role, scene, privacy)
    val packet = remember(run, spec, baseline) { runCatching { LabExportPacket(run, spec, baseline) }.getOrNull() }
    val confirmed = confirmedPreview
    AlertDialog(
        onDismissRequest = { if (confirmed != null) confirmedPreview = null else close() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (confirmed == null) "预览实验 ZIP" else "确认写入所选位置") },
        text = {
            Column(Modifier.heightIn(max = 455.dp).verticalScroll(rememberScrollState())) {
                if (confirmed == null) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        LabExportMode.entries.forEach { item -> FilterChip(item == mode, { mode = item }, { Text(item.label) }) }
                    }
                    Text("角色范围")
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        FilterChip(role == null, { role = null }, { Text("全部") }, enabled = mode != LabExportMode.Persona)
                        run.roles.forEach { item -> FilterChip(role == item.id, { role = item.id }, { Text(item.label) }) }
                    }
                    Text("场景范围")
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        FilterChip(scene == null, { scene = null }, { Text("全部") }, enabled = mode != LabExportMode.Scenario)
                        scenes.forEach { item -> FilterChip(scene == item, { scene = item }, { Text(item) }) }
                    }
                    LabContent.entries.forEach { category ->
                        Text(category.label)
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            LabDisclosure.entries.forEach { value -> FilterChip(value == spec.visibility(category),
                                { privacy = privacy + (category to value) }, { Text(value.label) }) }
                        }
                    }
                    Text("评审跨多个角色时，单角色导出只留下省略记录。独立例句受消息与其他资料的共同限制。")
                    Text("只导出受控字段。凭据、图片字节和传输错误原文始终排除。")
                } else Text("ZIP 将按以下范围写入你手动选择的位置。")
                val preview = confirmed?.preview() ?: packet?.preview()
                if (preview == null) Text("先选一个角色或场景。") else Text(preview.toString(2))
            }
        },
        confirmButton = {
            TextButton(enabled = packet != null, onClick = {
                if (confirmed != null) export(confirmed) else confirmedPreview = packet
            }) { Text(if (confirmed == null) "审阅范围" else "选择保存位置") }
        },
        dismissButton = { TextButton(onClick = { if (confirmed != null) confirmedPreview = null else close() }) { Text("取消") } },
    )
}
