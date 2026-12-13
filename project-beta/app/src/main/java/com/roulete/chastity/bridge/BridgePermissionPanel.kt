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
            val effective = access.configuration(capability, System.currentTimeMillis())
            val grant = effective.row
            TextButton(onClick = {
                selection = if (selection == capability) null else capability
            }) { Text("${capability.label} · 当前 ${effective.label}") }
            if (selection == capability) {
                val initial = effective.draft()
                var draft by remember(pair, capability, grant) { mutableStateOf(initial) }
                val last = dao.lastBusinessCall(pair, capability.name)
                last?.let { Text("上次请求 · ${localTime(it.issued)} · ${businessResult(it.result)}") }
                if (capability == BusinessScope.Complete) {
                    Text("自动模式下，指定版本的完成请求即为完成申报。按已审核的奖励逐项结算，不需每天核实。未指定任务仍须本人选择。")
                    Text("仅在普通任务读取也持续允许自动执行时附带名称。")
                }
                TextButton(onClick = {
                    dao.saveBusinessRow(accessGrant(pair, capability, AccessMode.Deny, GrantTerm.Once, System.currentTimeMillis()))
                    selection = null
                    refresh()
                }) { Text("禁止并撤销本项") }
                Text(if (effective.available && draft == initial) "编辑授权" else "草稿 · 尚未保存")
                TextButton(enabled = editable, onClick = {
                    draft = draft.copy(mode = if (draft.mode == AccessMode.Ask) AccessMode.Auto else AccessMode.Ask)
                }) { Text("执行方式 · ${draft.mode.label}  ›") }
                TextButton(enabled = editable, onClick = {
                    draft = draft.copy(term = GrantTerm.entries[(draft.term.ordinal + 1) % GrantTerm.entries.size])
                }) { Text("有效期 · ${draft.term.label}  ›") }
                TextButton(enabled = editable && (!effective.available || draft != initial), onClick = {
                    if (access.grant(capability) == grant) {
                        dao.saveBusinessRow(accessGrant(pair, capability, draft.mode, draft.term, System.currentTimeMillis()))
                    }
                    selection = null
                    refresh()
                }) { Text("保存授权") }
                if (effective.available && grant?.mode == AccessMode.Auto.name && capability == BusinessScope.Review) {
                    val day = LocalDate.now()
                    Text("仅用于草稿审核，今天核准的版本及奖励如下。完成已审核任务无需此步骤。")
                    dao.getOriginalCustomMissions().map { it.toDailyTask() }.filter {
                        it.isOriginalSoftwareTask() && !it.completed && !it.bridgeArchived &&
                            it.validationStatus == MissionValidationStatus.Draft && it.rewardTokens == 0
                    }.forEach { task ->
                        val id = task.evidenceId(device, grant.nonce, day)
                        val allowed = dao.businessRow(id) != null
                        val action = "已审核 · 同意 ${(task.difficulty ?: MissionDifficulty.Easy).tokens} 点"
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
    if (history) Text("旧请求按领取时的授权处理。待确认项不会因升级或新授权自动批准。记录与流水不能相互核实时，请勿重复提交。")
    if (history) calls.forEach { item ->
        val scope = BusinessScope.entries.find { it.name == item.scope }?.label ?: "未知操作"
        val op = item.id.removePrefix("call:")
        Text("${localTime(item.issued)} · $scope · ${businessResult(item.result)}\n$op")
        val receipt = dao.businessReceipt(op)
        receipt?.let {
            val delivery = when {
                it.deliveredAt != null -> "已回执"
                item.result == "NeedsCheck" -> "证据不完整 · 暂停回执"
                else -> "回执待传"
            }
            Text(if (item.scope == BusinessScope.Complete.name) delivery else (it.reason ?: it.outcome.orEmpty()) + " · " + delivery)
            if (item.scope == BusinessScope.Complete.name) {
                access.withPermittedTitles(it).completionReport()?.items()?.forEach { entry ->
                    val name = entry.optString("title").ifBlank { entry.optString("task_ref").take(10) }
                    val result = if (entry.optBoolean("completed", entry.optString("status") == "applied"))
                        "已结算 +${entry.optInt("earned_points", it.earnedPoints ?: 0)} 点"
                    else completionReason(entry.optString("reason"))
                    Text("$name · $result" + if (entry.isNull("revision")) "" else " · v${entry.getInt("revision")}")
                }
            }
        }
    }
}

internal data class PermissionDraft(val mode: AccessMode, val term: GrantTerm)
internal data class PermissionConfiguration(val row: BridgeAccessRow?, val available: Boolean, val label: String) {
    fun draft(): PermissionDraft {
        if (!available || row == null) return PermissionDraft(AccessMode.Ask, GrantTerm.Once)
        val term = when {
            row.singleUse -> GrantTerm.Once
            row.expiry == Long.MAX_VALUE -> GrantTerm.Permanent
            else -> GrantTerm.entries.firstOrNull { it.days * 86_400_000L == row.expiry - row.issued } ?: GrantTerm.Once
        }
        return PermissionDraft(AccessMode.valueOf(row.mode), term)
    }
}

internal fun BridgeAccess.configuration(scope: BusinessScope, now: Long): PermissionConfiguration {
    val row = grant(scope)
    val paused = paused()
    val valid = row?.permits(pair, scope, now, false, paused) == true
    val label = when {
        row == null || row.mode == AccessMode.Deny.name -> "禁止"
        !valid -> if (row.singleUse && row.result.isNotEmpty()) "已用完" else "已失效"
        else -> AccessMode.valueOf(row.mode).label + " · " + when {
            row.singleUse -> "仅本次"
            row.expiry == Long.MAX_VALUE -> "直到撤销"
            else -> "至 ${localTime(row.expiry)}"
        } + if (paused && row.mode == AccessMode.Auto.name) " · 已暂停" else ""
    }
    return PermissionConfiguration(row, valid, label)
}

internal fun completionReason(code: String) = when (code) {
    "review_required" -> "未通过当前周期的原生审核"
    "already_completed" -> "本周期已完成或已发奖"
    "reward_invalid" -> "难度与核准奖励不符"
    "stale_revision" -> "版本或本机状态已变化"
    "cycle_changed" -> "业务日期已变化"
    else -> "未执行 · 任务不可用"
}
