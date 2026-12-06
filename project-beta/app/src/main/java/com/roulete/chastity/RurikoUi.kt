package com.roulete.chastity

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun RurikoStudioScreen(onBack: () -> Unit) {
    var showSafeSkills by remember { mutableStateOf(false) }
    if (showSafeSkills) {
        SafeRoleWorkspaceEntry { showSafeSkills = false }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Pair<String, String>?>(null) }
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf(RurikoStore.token(context)) }
    var appearance by remember { mutableStateOf(JSONObject(RurikoStore.body(context, "visual:appearance").ifBlank { "{}" }).optString("prompt")) }
    var style by remember { mutableStateOf(JSONObject(RurikoStore.body(context, "visual:style").ifBlank { "{}" }).optString("prompt")) }
    var negative by remember { mutableStateOf(JSONObject(RurikoStore.body(context, "visual:style").ifBlank { "{}" }).optString("negative_prompt")) }
    var outfits by remember { mutableStateOf(RurikoStore.body(context, "visual:outfits")) }
    var ruleName by remember { mutableStateOf("") }
    var ruleApplies by remember { mutableStateOf("") }
    val quota = remember(tick) { RurikoStore.quota(context) }
    var limit by remember(tick) { mutableStateOf(quota.limit.toString()) }
    var preview by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val punishment = remember(tick) { JSONObject(RurikoStore.body(context, "config:punishment")) }
    val rewards = remember(tick) { JSONObject(RurikoStore.body(context, "config:reward")) }
    val management = remember(tick) { JSONObject(RurikoStore.body(context, "config:management").ifBlank { "{}" }) }
    val active = remember(tick) { RurikoStore.activePunishmentLabel(context) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        context.contentResolver.openOutputStream(uri)?.use { it.write(RurikoStore.exportJson(context).toByteArray()) }
        note = "已经导出。令牌不在文件里。"
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
        runCatching { RurikoStore.importJson(context, text) }
            .onSuccess {
                tick += 1
                note = "已经导入。"
            }
            .onFailure { note = it.message ?: "导入失败。" }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            TextButton(onClick = onBack) { Text("返回设置") }
            Text("琉璃子", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black)
            Text("核心人格每次都在。其他技能只在相关的话里加载。这里改的内容存在这部手机上。", color = Color(0xFFB7BDC6), fontSize = 13.sp)
            note?.let { Text(it, color = Color(0xFF78F5FF), fontSize = 13.sp) }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { export.launch("ruriko-v4.json") }) { Text("导出") }
                TextButton(onClick = { import.launch(arrayOf("application/json", "text/plain")) }) { Text("导入") }
                TextButton(onClick = {
                    RurikoStore.restoreDocuments(context)
                    tick += 1
                    note = "提示词、技能和库已恢复默认。记忆还在。"
                }) { Text("恢复默认") }
            }
        }
        item {
            Text("提示词和技能", color = Color.White, fontWeight = FontWeight.Bold)
            TextButton(onClick = { showSafeSkills = true }) { Text("安全聊天 Skill 与版本") }
        }
        items(RurikoStore.documents.size) { index ->
            val (key, title) = RurikoStore.documents[index]
            TextButton(onClick = {
                editing = key to title
                draft = RurikoStore.body(context, key)
            }, modifier = Modifier.fillMaxWidth()) { Text(title) }
        }
        item {
            Text("处罚库", color = Color.White, fontWeight = FontWeight.Bold)
            Text("身体项目默认关着。打开后仍可马上停止，并且一天有时长和次数上限。", color = Color(0xFFB7BDC6), fontSize = 13.sp)
            active?.let {
                Text("进行中：$it", color = Color.White)
                Button(onClick = {
                    RurikoStore.stopActivePunishments(context)
                    tick += 1
                    note = "已停止。这不算犯规。"
                }, modifier = Modifier.fillMaxWidth()) { Text("停止当前处罚") }
            }
            val items = punishment.optJSONArray("items") ?: JSONArray()
            Column {
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${item.optString("name")} ${item.optInt("min")}-${item.optInt("max")}${item.optString("unit")}", color = Color.White, modifier = Modifier.weight(1f))
                        Switch(
                            checked = item.optBoolean("enabled"),
                            onCheckedChange = { enabled ->
                                RurikoStore.setPunishmentEnabled(context, item.optString("id"), enabled)
                                tick += 1
                            },
                        )
                    }
                }
            }
        }
        item {
            Text("奖励库", color = Color.White, fontWeight = FontWeight.Bold)
            val items = rewards.optJSONArray("items") ?: JSONArray()
            Column {
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(item.optString("name"), color = Color.White)
                        Switch(
                            checked = item.optBoolean("enabled"),
                            onCheckedChange = { enabled ->
                                RurikoStore.setRewardEnabled(context, item.optString("id"), enabled)
                                tick += 1
                            },
                        )
                    }
                }
            }
        }
        item {
            Text("生活管理", color = Color.White, fontWeight = FontWeight.Bold)
            Text("当前等级 ${management.optInt("default_level", 0)}。0 自行安排，1 汇报，2 计划与评价，3 虚拟奖励申请。", color = Color(0xFFB7BDC6), fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (0..3).forEach { level ->
                    TextButton(onClick = {
                        RurikoStore.setManagementLevel(context, level)
                        tick += 1
                    }) { Text(level.toString()) }
                }
            }
            OutlinedTextField(ruleName, { ruleName = it }, label = { Text("规矩名称") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(ruleApplies, { ruleApplies = it }, label = { Text("适用事项") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                if (!RurikoLogic.ruleAllowed(ruleName, ruleApplies)) {
                    note = "基本生理需求和医疗不能写成规矩。"
                } else if (ruleName.isNotBlank()) {
                    RurikoStore.upsertRule(context, JSONObject().put("name", ruleName.trim()).put("applies", ruleApplies.trim()).put("condition", "").put("check", "").put("reward", "").put("breach", "").put("until", ""))
                    ruleName = ""
                    ruleApplies = ""
                    note = "规矩已记下。"
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("添加规矩") }
            Text(RurikoStore.body(context, "memory:rules"), color = Color(0xFFB7BDC6), fontSize = 12.sp)
        }
        item {
            Text("长期记忆", color = Color.White, fontWeight = FontWeight.Bold)
            Text("关系：${RurikoStore.body(context, "memory:relationship")}", color = Color(0xFFB7BDC6), fontSize = 12.sp)
            Text("待办：${RurikoStore.body(context, "memory:tasks")}", color = Color(0xFFB7BDC6), fontSize = 12.sp)
            TextButton(onClick = {
                RurikoStore.clearMemory(context)
                tick += 1
                note = "记忆已清空。"
            }) { Text("清空记忆") }
        }
        item {
            Text("固定外貌和画风", color = Color.White, fontWeight = FontWeight.Bold)
            Text("这些由你填写。她只负责当次的服装、动作和场景。", color = Color(0xFFB7BDC6), fontSize = 13.sp)
            OutlinedTextField(appearance, { appearance = it }, label = { Text("外貌标签") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(style, { style = it }, label = { Text("画风标签") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(negative, { negative = it }, label = { Text("负面词") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(outfits, { outfits = it }, label = { Text("服装预设 JSON") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                RurikoStore.save(context, "visual:appearance", JSONObject().put("prompt", appearance.trim()).toString())
                RurikoStore.save(context, "visual:style", JSONObject().put("prompt", style.trim()).put("negative_prompt", negative.trim()).toString())
                RurikoStore.save(context, "visual:outfits", outfits.ifBlank { "[]" })
                note = "外貌和画风已保存。"
            }, modifier = Modifier.fillMaxWidth()) { Text("保存外貌") }
        }
        item {
            Text("NovelAI", color = Color.White, fontWeight = FontWeight.Bold)
            Text("令牌只存在这部手机的加密存储里，不会写进导出文件。", color = Color(0xFFB7BDC6), fontSize = 13.sp)
            OutlinedTextField(token, { token = it }, label = { Text("持久令牌") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(limit, { limit = it.filter { ch -> ch.isDigit() }.take(2) }, label = { Text("每天最多张数") }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (quota.allowSpend) "已确认会消耗额度" else "还没确认额度", color = Color.White)
                Switch(
                    checked = quota.allowSpend,
                    onCheckedChange = { allowed ->
                        RurikoStore.saveToken(context, token)
                        RurikoStore.saveQuota(context, quota.copy(allowSpend = allowed, limit = limit.toIntOrNull()?.coerceIn(1, 50) ?: quota.limit))
                        tick += 1
                    },
                )
            }
            Button(onClick = {
                RurikoStore.saveToken(context, token)
                RurikoStore.saveQuota(context, quota.copy(limit = limit.toIntOrNull()?.coerceIn(1, 50) ?: 5))
                note = "令牌已保存。"
            }, modifier = Modifier.fillMaxWidth()) { Text("保存令牌") }
            Button(
                onClick = {
                    RurikoStore.saveToken(context, token)
                    scope.launch {
                        note = "正在画测试图。"
                        val result = runCatching {
                            withContext(Dispatchers.IO) {
                                val bytes = NovelAi.generate(context, ScenePrompt("new_scene", "", "smile", "standing", "", "looking at viewer", "front view", "simple room", "upper body", "centered", "soft light", "calm", "", "测试"))
                                NovelAi.saveImage(context, bytes)
                            }
                        }
                        result.onSuccess { path ->
                            preview = BitmapFactory.decodeFile(path)
                            tick += 1
                            note = "测试图已生成。"
                        }.onFailure {
                            note = it.message ?: "没有画成。"
                        }
                    }
                },
                enabled = quota.allowSpend && token.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("画一张测试图") }
            preview?.let {
                Image(it.asImageBitmap(), contentDescription = "测试图", modifier = Modifier.fillMaxWidth().height(280.dp), contentScale = ContentScale.Fit)
            }
        }
    }
    editing?.let { (key, title) ->
        Dialog(onDismissRequest = { editing = null }) {
            Card {
                Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, color = Color.White, fontWeight = FontWeight.Bold)
                    OutlinedTextField(draft, { draft = it }, modifier = Modifier.fillMaxWidth().height(280.dp))
                    Button(onClick = {
                        RurikoStore.save(context, key, draft)
                        editing = null
                        note = "$title 已保存。"
                    }, modifier = Modifier.fillMaxWidth()) { Text("保存") }
                    TextButton(onClick = {
                        RurikoStore.restore(context, key)
                        draft = RurikoStore.body(context, key)
                        note = "$title 已恢复默认。"
                    }, modifier = Modifier.fillMaxWidth()) { Text("恢复这项默认") }
                }
            }
        }
    }
}
