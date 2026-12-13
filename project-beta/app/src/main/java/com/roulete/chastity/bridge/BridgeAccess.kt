package com.roulete.chastity.bridge

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.roulete.chastity.BetalockerDao
import com.roulete.chastity.toDailyTask
import org.json.JSONObject
import java.util.UUID

// Grant and call rows never include task text. A short-lived inbox row contains only the
// strict operation schema, in the same private Room DB as the ordinary tasks.
@Entity(tableName = "bridge_access")
data class BridgeAccessRow(
    @PrimaryKey val id: String, val pairing: String, val scope: String, val mode: String,
    val issued: Long, val expiry: Long, val singleUse: Boolean, val nonce: String, val result: String = "",
)

internal enum class BusinessScope(val label: String) {
    PointsRead("积分和流水读取"), PointsWrite("积分调整"), TimerRead("计时读取"), TimerWrite("计时调整"),
    TasksRead("普通任务读取"), Create("新建普通任务"), Update("修改普通任务"), Review("审核普通任务"),
    Complete("完成并结算（含批量）"), Archive("归档普通任务"),
    NewDraft("新建旧式草稿"), EditDraft("修改旧式草稿"), ArchiveDraft("归档旧式草稿"),
}

internal enum class AccessMode(val label: String) { Deny("禁止"), Ask("每次确认"), Auto("范围内自动") }
internal enum class GrantTerm(val label: String, val days: Long) {
    Once("仅本次", 0), Day("24小时", 1), Week("7天", 7), Month("30天", 30), Permanent("直到撤销", 0)
}

internal fun BridgeOrdinaryTaskAction.scope() = when (this) {
    BridgeOrdinaryTaskAction.ListTasks, BridgeOrdinaryTaskAction.Get -> BusinessScope.TasksRead
    BridgeOrdinaryTaskAction.Create -> BusinessScope.Create
    BridgeOrdinaryTaskAction.Update -> BusinessScope.Update
    BridgeOrdinaryTaskAction.Review -> BusinessScope.Review
    BridgeOrdinaryTaskAction.Archive -> BusinessScope.Archive
}

internal fun BridgeDraftRequest.scope() = when {
    softwareCompletion -> BusinessScope.Complete
    pointsChange != null -> BusinessScope.PointsWrite
    timerChange != null -> BusinessScope.TimerWrite
    stateRead == BridgeSoftwareStateKind.Timer -> BusinessScope.TimerRead
    stateRead != null -> BusinessScope.PointsRead
    taskManagement != null -> taskManagement.action.scope()
    change?.action == BridgeDraftAction.Update -> BusinessScope.EditDraft
    change?.action == BridgeDraftAction.Archive -> BusinessScope.ArchiveDraft
    else -> BusinessScope.NewDraft
}

internal fun accessGrant(pair: String, scope: BusinessScope, mode: AccessMode, term: GrantTerm, now: Long) =
    BridgeAccessRow("grant:$pair:$scope", pair, scope.name, mode.name, now,
        if (term.days == 0L) Long.MAX_VALUE else now + term.days * 86_400_000L,
        term == GrantTerm.Once, UUID.randomUUID().toString())

internal fun BridgeAccessRow.permits(pair: String, capability: BusinessScope, now: Long,
    automated: Boolean, paused: Boolean, replayId: String? = null): Boolean =
    pairing == pair && scope == capability.name && id == "grant:$pair:$capability" &&
        now >= issued && now < expiry && (!singleUse || result.isEmpty() || result == replayId) &&
        (mode == AccessMode.Ask.name && !automated || mode == AccessMode.Auto.name && (!paused || !automated))

internal data class BusinessTicket(val pair: String, val grant: String, val automatic: Boolean, val balanceGrant: String? = null)

internal class BridgeAccess(private val dao: BetalockerDao, val pair: String) {
    fun grant(scope: BusinessScope) = dao.businessRow("grant:$pair:$scope")
    fun paused() = dao.businessRow("pause:$pair")?.result == "paused"
    fun pause(value: Boolean) = dao.saveBusinessRow(BridgeAccessRow("pause:$pair",pair,"","",System.currentTimeMillis(),
        0,false,UUID.randomUUID().toString(), if (value) "paused" else "running"))
    fun active(auto: Boolean): Map<BusinessScope, BridgeAccessRow> {
        val now = System.currentTimeMillis()
        val paused = paused()
        return BusinessScope.entries.mapNotNull { scope ->
            grant(scope)?.takeIf { it.permits(pair, scope, now, auto, paused) }?.let { scope to it }
        }.toMap()
    }

    fun accepts(request: BridgeDraftRequest, ticket: BusinessTicket, now: Long): Boolean {
        val scope = request.scope()
        val id = request.operationId.toString()
        if (ticket.pair != pair || !pair.startsWith("${request.sandbox?.device}:")) return false
        val active = grant(scope) ?: return false
        if (active.nonce != ticket.grant || !active.permits(pair, scope, now, ticket.automatic, paused())) return false
        val previous = dao.businessRow("call:$id")
        if (previous != null) {
            if (previous.pairing != pair || previous.scope != scope.name || previous.nonce != ticket.grant) return false
            when (previous.result) {
                "Waiting" -> if (ticket.automatic && request.softwareCompletion) return false
                "Executing" -> if (!request.softwareCompletion) return false
                else -> return false
            }
        }
        if (ticket.automatic && (request.decline || request.issuedAt.toEpochMilli() < active.issued)) return false
        if (request.shareCompletionBalances) {
            val read = grant(BusinessScope.PointsRead) ?: return false
            if (ticket.balanceGrant != read.nonce || !read.permits(pair, BusinessScope.PointsRead, now, ticket.automatic, paused())) return false
        }
        return true
    }

    fun record(request: BridgeDraftRequest, ticket: BusinessTicket, status: String) {
        val scope = request.scope()
        val id = request.operationId.toString()
        val now = System.currentTimeMillis()
        val row = checkNotNull(grant(scope))
        dao.saveBusinessRow(row.copy(id = "call:$id", issued = now, nonce = ticket.grant, result = status))
        if (status == "Waiting" && request.wire != null) {
            dao.saveBusinessRow(row.copy(id = "inbox:$id", issued = now, expiry = request.expiresAt.toEpochMilli(),
                nonce = ticket.grant, result = request.wire))
        }
        if (status != "Waiting") {
            dao.removeInbox("inbox:$id")
            if (request.softwareCompletion && !request.decline) {
                titleGrant(now)?.takeIf { it.issued <= request.issuedAt.toEpochMilli() }?.let {
                    dao.saveBusinessRow(it.copy(id = "titles:$id"))
                }
            }
            if (row.singleUse) dao.saveBusinessRow(row.copy(result = id))
            if (request.shareCompletionBalances) grant(BusinessScope.PointsRead)?.takeIf { it.singleUse }?.let {
                dao.saveBusinessRow(it.copy(result = id))
            }
        }
    }

    fun pending(now: Long = System.currentTimeMillis()): List<BridgeAccessRow> =
        dao.businessInbox(pair).filter { entry ->
            val scope = BusinessScope.entries.find { it.name == entry.scope } ?: return@filter false
            val grant = grant(scope) ?: return@filter false
            entry.expiry > now && entry.result.isNotEmpty() && entry.nonce == grant.nonce && grant.permits(pair, scope, now, false, false) &&
                dao.businessRow("call:" + entry.id.removePrefix("inbox:"))?.result == "Waiting"
        }

    fun restore(entry: BridgeAccessRow): BridgeDraftRequest? {
        if (entry.pairing != pair || entry !in pending()) return null
        return runCatching {
            val device = UUID.fromString(pair.substringBefore(':'))
            val decoded = org.json.JSONObject(entry.result).decodeSandboxDraft(device, true, true, true, true, true,
                BridgeOrdinaryTaskAction.entries.toSet(), true, true)
            check("inbox:${decoded.operationId}" == entry.id && decoded.scope().name == entry.scope &&
                decoded.expiresAt.toEpochMilli() == entry.expiry)
            val ticket = BusinessTicket(pair, entry.nonce, false, grant(BusinessScope.PointsRead)?.nonce)
            decoded.copy(ticket = ticket).takeIf { accepts(it, ticket, System.currentTimeMillis()) }
        }.getOrNull()
    }

    fun expireInbox(now: Long) {
        val entries = dao.businessInbox(pair)
        if (entries.isEmpty()) return
        val valid = pending(now).map { it.id }.toSet()
        entries.filter { it.id !in valid && it.result.isNotEmpty() }.forEach { entry ->
            val call = dao.businessRow("call:" + entry.id.removePrefix("inbox:"))
            if (call?.result == "Waiting") dao.saveBusinessRow(call.copy(result =
                if (entry.expiry <= now) "Expired" else "Revoked"))
            // Hold a revoked ID without retaining its body until the server TTL has elapsed.
            if (entry.expiry > now) dao.saveBusinessRow(entry.copy(result = ""))
        }
        entries.filter { it.expiry <= now }.forEach { dao.removeInbox(it.id) }
    }

    // Completion receipts stay title-free at rest. A read grant must already exist when
    // the operation was issued and still match at dispatch, including outbox retries.
    private fun titleGrant(now: Long) = grant(BusinessScope.TasksRead)?.takeIf {
        !it.singleUse && it.permits(pair, BusinessScope.TasksRead, now, true, paused())
    }

    fun withPermittedTitles(receipt: BridgeDraftReceipt): BridgeDraftReceipt {
        val report = receipt.completionReport() ?: return receipt
        val row = dao.businessRow("titles:${receipt.operationId}") ?: return receipt
        if (row.pairing != pair || row.nonce != titleGrant(System.currentTimeMillis())?.nonce) return receipt
        val device = UUID.fromString(pair.substringBefore(':'))
        val tasks = dao.getOriginalCustomMissions().map { it.toDailyTask() }.filter { it.isOriginalSoftwareTask() }
        var added = false
        for (item in report.items()) {
            if (item.isNull("revision") || item.optString("reason") == "task_unavailable") continue
            val task = tasks.singleOrNull { it.bridgeTaskReference(device) == item.optString("task_ref") &&
                it.bridgeRevision == item.getInt("revision") } ?: continue
            item.put("title", task.title)
            added = true
        }
        return if (added) receipt.copy(taskReportJson = report.toString()) else receipt
    }

    fun ledgerMatches(receipt: BridgeDraftReceipt): Boolean {
        val device = receipt.sandboxDevice ?: return false
        receipt.earnedPoints?.let { return dao.verifiedBridgeAward(receipt.operationId, device, it) }
        if (receipt.requestDigest?.startsWith("batch:") != true || receipt.outcome != "applied") return true
        return runCatching {
            val items = checkNotNull(receipt.completionReport()).items()
            val seen = mutableSetOf<String>()
            items.size in 1..8 && items.all { item ->
                if (item.getString("status") == "failed") return@all true
                val id = item.getString("ledger_id")
                val child = dao.businessReceipt(id) ?: return@all false
                val evidence = child.completionReport() ?: return@all false
                item.getString("status") == "applied" && seen.add(id) &&
                    child.recordedAt == receipt.recordedAt && child.issuedAt == receipt.issuedAt &&
                    child.expiresAt == receipt.expiresAt && evidence.getString("ledger_id") == id &&
                    evidence.getString("task_ref") == item.getString("task_ref") &&
                    evidence.getInt("revision") == item.getInt("revision") && evidence.getBoolean("completed") &&
                    dao.verifiedBridgeAward(id, device, item.getInt("earned_points"))
            }
        }.getOrDefault(false)
    }

    // A one-shot decision permits re-sending the same stored response, never the next request.
    fun deliverable(receipt: BridgeDraftReceipt, automatic: Boolean): Boolean {
        val call = dao.businessRow("call:${receipt.operationId}")
        if (call?.pairing != pair && !(call == null && pair.endsWith(":legacy") && !automatic)) return false
        val disclosure = when {
            receipt.taskReportSharesText -> BusinessScope.TasksRead
            receipt.stateReportType == BridgeSoftwareStateKind.Timer.wire -> BusinessScope.TimerRead
            receipt.stateReportType != null -> BusinessScope.PointsRead
            else -> return true
        }
        val row = grant(disclosure) ?: return false
        val sameApproval = call != null && call.scope == disclosure.name && call.nonce == row.nonce &&
            call.result == BridgeDraftStatus.Saved.name
        if (automatic && (paused() || !sameApproval)) return false
        return row.permits(pair, disclosure, System.currentTimeMillis(), false, paused(), receipt.operationId)
    }
}

internal fun BridgeDraftReceipt.completionReport(): JSONObject? =
    taskReportJson?.let { JSONObject(it) }?.takeIf { it.has("batch") || it.has("task_ref") }

internal fun JSONObject.items(): List<JSONObject> = optJSONArray("batch")?.let { array ->
    List(array.length()) { array.getJSONObject(it) }
} ?: listOf(this)
