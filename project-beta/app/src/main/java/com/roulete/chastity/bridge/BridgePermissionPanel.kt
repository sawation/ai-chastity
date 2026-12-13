package com.roulete.chastity.bridge

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import com.roulete.chastity.BetalockerDao
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.toDailyTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private fun localTime(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

@Composable
internal fun PermissionPanel(dao: BetalockerDao, access: BridgeAccess, section: BridgeSection, editable: Boolean, refresh: () -> Unit) {
    val pair = access.pair
    val device = UUID.fromString(pair.substringBefore(':'))
    var selection by remember(pair) { mutableStateOf<BusinessScope?>(null) }
    var mode by remember(pair) { mutableStateOf(AccessMode.Ask) }
    var term by remember(pair) { mutableStateOf(GrantTerm.Once) }
    var history by remember(pair) { mutableStateOf(section == BridgeSection.History) }
    val calls = dao.recentBusinessCalls(pair)
    val paused = access.paused()
    if (section != BridgeSection.History) {
        if (section == BridgeSection.Tasks) {
            Text("普通任务包括学习、运动、生活。可在高级设置查看本机分类和排除原因。分类不会代替本人审核。")
        }
        Text("仅本设备 · 配对 ${pair.takeLast(8)}。仅本次在一次决定（含整批或拒绝）后用完。重新配对须重新授权。")
        Text("自动授权在已启用的同步中生效，可能在后台共享所选数据或更改本机记录。每次确认将进入操作记录，需本人核对。")
        TextButton(onClick = { access.pause(!paused); refresh() }) { Text(if (paused) "恢复自动执行" else "暂停全部自动执行") }
        TextButton(onClick = { dao.revokeBusiness(pair); selection = null; refresh() }) { Text("撤销全部业务授权") }
        BusinessScope.entries.filter(section::includes).forEach { capability ->
            val grant = access.grant(capability)
            val available = grant?.permits(pair, capability, System.currentTimeMillis(), false, paused) == true
            val label = when {
                grant == null || grant.mode == AccessMode.Deny.name -> "禁止"
                !available -> if (grant.result.isNotEmpty()) "已用完" else "已失效"
                else -> AccessMode.valueOf(grant.mode).label + " · " + when {
                    grant.singleUse -> "仅本次"
                    grant.expiry == Long.MAX_VALUE -> "直到撤销"
                    else -> "至 ${localTime(grant.expiry)}"
                }
            }
            val last = dao.lastBusinessCall(pair, capability.name)
            TextButton(onClick = {
                selection = if (selection == capability) null else capability
                mode = AccessMode.Ask
                term = GrantTerm.Once
            }) { Text("${capability.label}  $label" + (last?.let { "\n最近 ${localTime(it.issued)} · ${businessResult(it.result)}" } ?: "")) }
            if (selection == capability) {
                TextButton(onClick = {
                    dao.saveBusinessRow(accessGrant(pair, capability, AccessMode.Deny, GrantTerm.Once, System.currentTimeMillis()))
                    selection = null
                    refresh()
                }) { Text("禁止并撤销本项") }
                TextButton(enabled = editable, onClick = {
                    mode = if (mode == AccessMode.Ask) AccessMode.Auto else AccessMode.Ask
                }) { Text("执行方式 · ${mode.label}（点按切换）") }
                TextButton(enabled = editable, onClick = {
                    term = GrantTerm.entries[(term.ordinal + 1) % GrantTerm.entries.size]
                }) { Text("有效期 · ${term.label}（点按切换）") }
                TextButton(enabled = editable, onClick = {
                    dao.saveBusinessRow(accessGrant(pair, capability, mode, term, System.currentTimeMillis()))
                    refresh()
                }) { Text("保存 · ${capability.label} · ${mode.label} · ${term.label}") }
                if (available && grant?.mode == AccessMode.Auto.name &&
                    capability in setOf(BusinessScope.Review, BusinessScope.Complete)) {
                    val day = LocalDate.now()
                    Text("还需本人核实下列任务。仅限今天、当前版本和本次授权，改动后须重新核实。")
                    dao.getOriginalCustomMissions().map { it.toDailyTask() }.filter {
                        it.isOriginalSoftwareTask() && !it.completed && !it.bridgeArchived &&
                            if (capability == BusinessScope.Review) it.validationStatus == MissionValidationStatus.Draft && it.rewardTokens == 0
                            else it.isOrdinarySoftwareRewardCandidate()
                    }.forEach { task ->
                        val id = task.evidenceId(device, grant.nonce, day)
                        val allowed = dao.businessRow(id) != null
                        val action = if (capability == BusinessScope.Review)
                            "已审核 · 同意 ${(task.difficulty ?: MissionDifficulty.Easy).tokens} 点" else "本人已按标准完成 · +${task.rewardTokens}"
                        Text("${task.title} · v${task.bridgeRevision}")
                        task.bridgeDetails?.let { Text(it) }
                        task.bridgeAcceptance?.let { Text("标准 · $it") }
                        TextButton(enabled = editable, onClick = {
                            if (allowed) dao.removeBusinessEvidence(id)
                            else dao.saveBusinessRow(grant.copy(id = id))
                            refresh()
                        }) { Text(if (allowed) "撤回本次核实" else action) }
                    }
                }
            }
        }
    }
    if (section != BridgeSection.History) return
    TextButton(onClick = { history = !history }) { Text("执行历史 · 最近 50 项") }
    if (history) calls.forEach { item ->
        val scope = BusinessScope.entries.find { it.name == item.scope }?.label ?: "未知操作"
        val op = item.id.removePrefix("call:")
        Text("${localTime(item.issued)} · $scope · ${businessResult(item.result)}\n$op")
        val receipt = dao.businessReceipt(op)
        receipt?.let {
            Text((it.reason ?: it.outcome.orEmpty()) + if (it.deliveredAt == null) " · 待回执" else " · 已回执")
            if (it.requestDigest?.startsWith("batch:") == true) it.taskReportJson?.let { report -> Text(report) }
        }
    }
}
