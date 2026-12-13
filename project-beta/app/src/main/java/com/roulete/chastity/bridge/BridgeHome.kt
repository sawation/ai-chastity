package com.roulete.chastity.bridge

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class BridgeSection(val title: String) {
    Points("Beta 点数"), Timer("虚拟倒计时"), Tasks("普通任务"), History("操作记录"), Tools("手动领取与回执");
    fun includes(scope: BusinessScope) = when (this) {
        Points -> scope == BusinessScope.PointsRead || scope == BusinessScope.PointsWrite
        Timer -> scope == BusinessScope.TimerRead || scope == BusinessScope.TimerWrite
        Tasks -> scope.ordinal in BusinessScope.TasksRead.ordinal..BusinessScope.Archive.ordinal
        History -> false
        Tools -> scope.ordinal >= BusinessScope.NewDraft.ordinal
    }
}

internal enum class BridgePage { Home, Advanced, Pair, Interval }
internal data class BridgeSummary(val count: Int, val recent: String?, val paused: Boolean, val outbox: Int)
internal fun Instant.localLabel(): String =
    atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))

internal fun businessResult(value: String) = when (value) {
    "Waiting" -> "待确认"
    "Saved" -> "已处理"
    "Partial" -> "部分成功 · 查看逐项结果"
    "NoAwards" -> "未结算 · 查看逐项原因"
    "Declined" -> "已拒绝"
    "Revoked" -> "该请求的原授权已失效"
    "Executing" -> "执行中或中断 · 待核对"
    "NeedsCheck" -> "待核对本机流水 · 未重跑"
    "Expired" -> "已过期"
    "Stale" -> "版本已变"
    "Unavailable" -> "不可用"
    else -> "未完成"
}

private val violet = Color(0xffbba0ee)
private val muted = Color(0xffb6b5bc)
private val panel = Color(0xff28252f)
private val green = Color(0xff48cc8b)

@Composable
private fun BridgeLine(icon: ImageVector, name: String, detail: String = "", open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).heightIn(min = 46.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = violet, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(name, modifier = Modifier.weight(1f), fontSize = 16.sp)
        if (detail.isNotBlank()) Text(detail, color = muted, fontSize = 13.sp)
        Icon(Icons.Outlined.ChevronRight, null, tint = muted, modifier = Modifier.size(22.dp))
    }
}

@Composable
internal fun BridgeHome(
    snapshot: BridgeView?, now: Instant, live: Boolean, worker: String?, summary: BridgeSummary?,
    pageSeconds: Long, issue: BridgeIssue?, note: String?, enabled: Boolean, open: (BridgePage) -> Unit,
    section: (BridgeSection) -> Unit, select: (BridgeMode) -> Unit, manual: () -> Unit, close: () -> Unit,
) {
    val settings = snapshot?.settings ?: BridgeSyncSettings()
    val scheduled = settings.mode == BridgeMode.Saving && snapshot?.background?.lease != null
    val workerOn = scheduled && worker in setOf("ENQUEUED","RUNNING","BLOCKED")
    val running = live || workerOn && worker == "RUNNING"
    val background = live || scheduled
    val pageOnly = !background && snapshot?.enabled == true && !scheduled
    val status = when {
        running -> "运行中"
        workerOn -> "等待调度"
        scheduled && worker == null -> "调度待核实"
        scheduled -> "调度中断"
        pageOnly -> "仅页内"
        else -> "已停止"
    }
    val run = snapshot?.run ?: BridgeRun()
    val seconds = when {
        live -> run.seconds ?: settings.seconds.toLong()
        workerOn -> settings.seconds.toLong()
        pageOnly -> pageSeconds
        else -> 0L
    }
    val paired = snapshot?.paired == true && snapshot.expires?.isAfter(now) == true
    val offline = BridgeLiveSession.isOffline(snapshot?.background?.lease)
    val good = paired && !offline && run.success?.let { (run.failure == null || it > run.failure) &&
        now >= it && now.epochSecond - it.epochSecond <= maxOf(60L, seconds * 2) } == true &&
        issue == null
    val connection = when {
        snapshot == null -> "正在读取"
        !snapshot.paired -> "未配对"
        !paired -> "授权失效"
        offline -> "离线 · 等待重连"
        good -> "已连接"
        run.failure != null && (run.success == null || run.failure >= run.success) -> "连接异常"
        else -> "已配对 · 待同步"
    }
    var details by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = Color(0xff1d1d1e), contentColor = Color.White, shape = RoundedCornerShape(22.dp),
            modifier = Modifier.widthIn(max = 500.dp).fillMaxWidth(.94f).padding(vertical = 12.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 17.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("ProjectBeta Bridge", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 23.sp)
                    IconButton(onClick = { open(BridgePage.Advanced) }) { Icon(Icons.Outlined.Settings, "高级设置与诊断") }
                }
                Spacer(Modifier.height(8.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(panel)
                    .clickable { details = !details }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(if (good) green else muted, CircleShape))
                        Spacer(Modifier.width(9.dp))
                        Text(connection, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text(status, color = if (running) green else muted, fontSize = 12.sp,
                            modifier = Modifier.background(if (running) Color(0xff213831) else Color(0xff393641), CircleShape)
                                .padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                    Text(when {
                        !paired -> "请在高级设置中检查设备配对和有效期"
                        else -> "设备已授权 · ${run.businessStatus}"
                    }, color = muted, fontSize = 13.sp)
                    Text("最近成功 ${run.success?.localLabel() ?: "暂无"} · 本机待确认 ${summary?.count ?: "未知"}",
                        fontSize = 12.sp, color = muted)
                    snapshot?.retryAt?.takeIf { it.isAfter(now) }?.let {
                        Text("站点限流 · 最早于 ${it.localLabel()} 重试", color = muted, fontSize = 12.sp)
                    }
                    summary?.recent?.let { Text(it, color = violet, fontSize = 12.sp) }
                    if (summary?.paused == true) Text("自动执行业务已暂停", color = violet, fontSize = 13.sp)
                    if (details) {
                        Text("业务检查 ${run.checked?.localLabel() ?: "暂无"} · 本机待回执 ${summary?.outbox ?: "未知"} · 远端待处理数未知", color = muted, fontSize = 12.sp)
                        Text("最近失败 ${run.failure?.localLabel() ?: "暂无"} ${run.lastError?.label.orEmpty()}", color = muted, fontSize = 12.sp)
                        snapshot?.stats?.let { Text("同步 ${it.attempts} 次 · 成功 ${it.successes} 次 · 平均 ${it.meanMillis} ms", color = muted, fontSize = 12.sp) }
                    }
                }
                (issue?.label ?: note)?.let { Text(it, color = violet, fontSize = 13.sp) }
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("后台自动同步", Modifier.weight(1f), fontSize = 17.sp)
                    Switch(checked = background, enabled = enabled, onCheckedChange = { on ->
                        if (!on) select(BridgeMode.Manual)
                        else if (!paired) open(BridgePage.Pair)
                        else select(settings.mode.takeUnless { it == BridgeMode.Manual } ?: BridgeMode.Live)
                    }, colors = SwitchDefaults.colors(checkedTrackColor = Color(0xff9862db), checkedThumbColor = Color.White))
                }
                Text("同步模式" + if (!background) if (pageOnly) " · 仅在 App 内自动" else " · 手动" else "",
                    color = muted, fontSize = 14.sp)
                Spacer(Modifier.height(9.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(BridgeMode.Live, BridgeMode.Balanced, BridgeMode.Saving).forEach { mode ->
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                            .background(if (background && settings.mode == mode) Color(0xff7650a4) else panel)
                            .clickable(enabled) { if (paired) select(mode) else open(BridgePage.Pair) }.heightIn(min = 44.dp),
                            contentAlignment = Alignment.Center) { Text(mode.label, fontSize = 16.sp) }
                    }
                }
                Row(Modifier.fillMaxWidth().clickable(enabled) { open(BridgePage.Interval) }.heightIn(min = 46.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val interval = when {
                        live -> "${seconds}秒" + if (settings.adaptive) " · 空闲自动降频" else ""
                        scheduled -> "${settings.seconds / 60}分钟 · 系统调度"
                        pageOnly -> "页内 ${seconds} 秒 · 失败退避"
                        else -> "手动 · 设置间隔"
                    }
                    Text("同步间隔：$interval", Modifier.weight(1f), color = muted, fontSize = 13.sp)
                    if (!background) TextButton(enabled = enabled && paired, onClick = manual) { Text("同步一次", color = violet) }
                    else Icon(Icons.Outlined.ChevronRight, null, tint = muted)
                }
                HorizontalDivider(color = Color(0xff373639))
                Text("业务授权", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                listOf(BridgeSection.Points, BridgeSection.Timer, BridgeSection.Tasks).forEach {
                    BridgeLine(Icons.Outlined.VerifiedUser,it.title,"授权设置") { section(it) }
                }
                HorizontalDivider(color = Color(0xff373639), modifier = Modifier.padding(vertical = 8.dp))
                BridgeLine(Icons.Outlined.History, "操作记录", summary?.count?.takeIf { it > 0 }?.let { "$it 项待确认" } ?: "") { section(BridgeSection.History) }
                BridgeLine(Icons.Outlined.Tune,"高级设置与诊断") { open(BridgePage.Advanced) }
            }
        }
    }
}
