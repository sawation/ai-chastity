package com.roulete.chastity.bridge

import android.content.Context
import com.roulete.chastity.AppState
import com.roulete.chastity.AppStore
import com.roulete.chastity.BetalockerDatabase
import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.toDailyTask
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Callable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal interface BridgeBusiness {
    suspend fun exchange(device: UUID, generation: String, auto: Boolean, claim: Boolean, gate: () -> Boolean,
        claimNext: suspend (Set<BusinessScope>, List<String>) -> BridgeDraftRequest?,
        send: suspend (BridgeDraftReceipt, () -> Boolean) -> Unit): BridgeDraftRequest?
}

// Main-thread publication only. When the UI is absent, the existing Room tables remain authoritative.
internal object BridgeDisplay {
    var current: (() -> AppState)? = null
    var publish: ((BridgeDraftResult) -> Unit)? = null
}

internal fun BridgeDraftResult.publishBusiness(before: AppState): AppState {
    var next = settlement?.publish(before) ?: before
    settlements.forEach { next = it.publish(next) }
    next = timer?.publish(next) ?: next
    next = originalTask?.publish(next) ?: next
    val tasks = next.tasks.publishBridgeDraft(this)
    return if (tasks === next.tasks) next else next.copy(tasks = tasks)
}

internal fun DailyTask.evidenceId(device: UUID, nonce: String, day: LocalDate) =
    "evidence:$nonce:${bridgeTaskReference(device)}:$bridgeRevision:$day"

internal fun automaticEvidence(request: BridgeDraftRequest, tasks: List<DailyTask>, hasEvidence: (DailyTask) -> Boolean): Boolean {
    val device = request.sandbox?.device ?: return false
    if (request.softwareCompletion) {
        // The explicit, versioned command declares completion. It cannot approve a draft,
        // set a reward or supply a proof. The native writer checks each row independently.
        return request.batch.isNotEmpty() || request.completionTarget != null
    }
    val change = request.taskManagement
    if (change?.action == BridgeOrdinaryTaskAction.Review) {
        val task = tasks.singleOrNull { it.bridgeTaskReference(device) == change.reference &&
            it.bridgeRevision == change.expectedRevision } ?: return true
        val proposed = task.difficulty ?: MissionDifficulty.Easy
        return task.validationStatus == MissionValidationStatus.Draft && hasEvidence(task) &&
            (change.difficulty == null || change.difficulty == proposed)
    }
    return true
}

internal fun BridgeDraftRequest.selectOrdinaryTarget(tasks: List<DailyTask>, device: UUID) =
    copy(selectedTask = completionTarget?.let { target ->
        tasks.singleOrNull { it.isOriginalSoftwareTask() && it.bridgeTaskReference(device) == target.reference }?.id
    })

internal abstract class BusinessQueue : BridgeBusiness {
    protected abstract val dao: com.roulete.chastity.BetalockerDao
    protected abstract fun available(): Boolean
    protected abstract fun <T> atomic(block: () -> T): T
    protected abstract suspend fun automatic(ready: BridgeDraftRequest, gate: () -> Boolean): BridgeDraftResult
    var lastResult: BridgeDraftResult? = null
    protected open fun onInbox(count: Int) = Unit
    protected open fun time() = System.currentTimeMillis()

    override suspend fun exchange(device: UUID, generation: String, auto: Boolean, claim: Boolean, gate: () -> Boolean,
        claimNext: suspend (Set<BusinessScope>, List<String>) -> BridgeDraftRequest?,
        send: suspend (BridgeDraftReceipt, () -> Boolean) -> Unit): BridgeDraftRequest? {
        if (!gate() || !available()) {
            if (!auto) throw BridgeException(BridgeIssue.Disabled)
            return null
        }
        val access = BridgeAccess(dao, generation)
        atomic { access.expireInbox(time()) }
        val held = dao.businessInbox(generation).map { it.id.removePrefix("inbox:") }.toMutableSet()
        val waiting = access.pending(time())
        onInbox(waiting.size)
        suspend fun flush(background: Boolean) {
            for (receipt in dao.pendingBridgeDraftReceipts(device.toString())) {
                if (!access.ledgerMatches(receipt)) {
                    dao.businessRow("call:${receipt.operationId}")?.takeIf { it.pairing == generation && it.result != "NeedsCheck" }
                        ?.let { dao.saveBusinessRow(it.copy(result = "NeedsCheck")) }
                    held += receipt.operationId
                    continue
                }
                val outgoing = if (access.deliverable(receipt, background)) access.withPermittedTitles(receipt) else receipt
                val canSend = { access.deliverable(receipt, background) &&
                    (outgoing === receipt || access.withPermittedTitles(receipt) == outgoing) }
                if (!canSend()) {
                    // A previous pairing's outbox must never be disclosed in this pairing.
                    val origin = dao.businessRow("call:${receipt.operationId}")?.pairing
                    if (origin != null && origin != generation || origin == null && !generation.endsWith(":legacy")) continue
                    if (background) {
                        held += receipt.operationId
                        continue
                    }
                    throw BridgeException(if (receipt.stateReportType != null) BridgeIssue.StateConsent else BridgeIssue.TaskConsent)
                }
                send(outgoing, canSend)
                dao.acknowledgeBridgeDraftReceipt(receipt.operationId, device.toString(), System.currentTimeMillis())
            }
        }
        flush(auto)
        if (!claim) return null
        val scopes = access.active(false).filter { (_, grant) ->
            !(auto && grant.mode == AccessMode.Auto.name && access.paused()) &&
                !(grant.singleUse && waiting.any { it.nonce == grant.nonce })
        }
        if (scopes.isEmpty()) return null
        val request = claimNext(scopes.keys, held.toList().takeLast(64)) ?: return null
        if (request.operationId.toString() in held) return null
        if (request.issuedAt.toEpochMilli() > time() || request.expiresAt.toEpochMilli() <= time())
            throw BridgeException(BridgeIssue.ExpiredOperation)
        if (!gate()) return null
        if (request.sandbox?.device != device || !request.validPayload()) throw BridgeException(BridgeIssue.Protocol)
        val row = scopes[request.scope()] ?: throw BridgeException(BridgeIssue.TaskConsent)
        val ticket = BusinessTicket(generation, row.nonce, false, scopes[BusinessScope.PointsRead]?.nonce)
        val pending = request.copy(ticket = ticket)
        val original = atomic {
            val old = dao.businessRow("call:${request.operationId}")
            if (gate()) {
                if (request.softwareCompletion && (request.recoveredClaim || old != null)) {
                    // A valid saved inbox was already excluded via held. Without its exact
                    // body, never reconstruct approval from an old processing marker.
                    if (old == null || old.pairing == generation && old.result in setOf("Waiting", "Executing"))
                        dao.saveBusinessRow(row.copy(id = "call:${request.operationId}", issued = time(), result = "NeedsCheck"))
                    dao.saveBusinessRow(row.copy(id = "inbox:${request.operationId}", issued = time(),
                        expiry = request.expiresAt.toEpochMilli(), result = ""))
                } else if (access.accepts(pending, ticket, time())) {
                    if (old == null || row.mode == AccessMode.Ask.name) {
                        if (row.mode == AccessMode.Auto.name && request.softwareCompletion)
                            dao.saveBusinessRow(row.copy(id = "call:${request.operationId}", issued = time(), result = "Executing"))
                        else access.record(if (row.mode == AccessMode.Auto.name) pending.copy(wire = null) else pending, ticket, "Waiting")
                    }
                } else {
                    // Never turn a response crossing a grant change into a fresh authorization.
                    // A scrubbed marker also keeps stale processing rows from blocking others.
                    if (old == null) dao.saveBusinessRow(row.copy(id = "call:${request.operationId}",
                        issued = time(), result = "Revoked"))
                    dao.saveBusinessRow(row.copy(id = "inbox:${request.operationId}",
                        issued = time(), expiry = request.expiresAt.toEpochMilli(), result = ""))
                }
            }
            old
        }
        if (request.softwareCompletion && (request.recoveredClaim || original != null)) return null
        if (original != null && (original.result != "Waiting" || original.pairing != generation || original.nonce != row.nonce)) return null
        if (!gate() || !access.accepts(pending,ticket,time())) return null
        if (row.mode == AccessMode.Auto.name && !access.paused()) {
            val ready = request.copy(ticket = ticket.copy(automatic = true))
            val result = if (gate() && access.accepts(ready, checkNotNull(ready.ticket), time()))
                automatic(ready, gate) else BridgeDraftResult(BridgeDraftStatus.Denied)
            if (result.receipt != null) {
                lastResult = result
                flush(auto)
                return null
            }
        }
        // Auto with missing review evidence or a request predating the grant still needs
        // explicit review. Never re-run this branch after the operation is parked.
        if (row.mode == AccessMode.Auto.name) atomic {
            if (gate() && access.accepts(pending, ticket, time())) access.record(pending, ticket, "Waiting")
        }
        onInbox(access.pending(time()).size)
        return pending.takeIf { gate() && access.accepts(it, ticket, time()) }
    }

}

internal class AndroidBridgeBusiness(private val context: Context) : BusinessQueue() {
    private val db get() = BetalockerDatabase.get(context)
    override val dao get() = db.dao()
    override fun onInbox(count: Int) = BridgeInboxAlerts.update(context, count)
    override fun available() = BridgeSoftwareRuntime.status(context) == BridgeSoftwareStatus.Available
    override fun <T> atomic(block: () -> T) = db.runInTransaction(Callable(block))
    override suspend fun automatic(ready: BridgeDraftRequest, gate: () -> Boolean) =
        withContext(Dispatchers.Main.immediate) {
            execute(ready, gate, BridgeDisplay.current?.invoke()).also { BridgeDisplay.publish?.invoke(it) }
        }

    fun execute(input: BridgeDraftRequest, gate: () -> Boolean, visible: AppState?): BridgeDraftResult {
        val denied = BridgeDraftResult(BridgeDraftStatus.Denied)
        val ticket = input.ticket ?: return denied
        val device = input.sandbox?.device ?: return denied
        if (!input.validPayload() || !gate() || !available()) return denied
        val access = BridgeAccess(dao, ticket.pair)
        val permitted = { gate() && access.accepts(input, ticket, System.currentTimeMillis()) }
        return db.runInTransaction(Callable {
            if (!permitted() || input.issuedAt.toEpochMilli() > System.currentTimeMillis() ||
                input.expiresAt.toEpochMilli() <= System.currentTimeMillis()) return@Callable denied
            val meta = dao.getMeta() ?: return@Callable denied
            val tasks = dao.getOriginalCustomMissions().map { it.toDailyTask() }
            val state = visible ?: AppState(tasks = tasks, betaTokens = meta.betaTokens,
                lastResetDay = meta.lastResetDay, strictMode = meta.strictMode,
                bridgeSettlementEpoch = meta.bridgeSettlementEpoch, bridgeTimerOwned = meta.bridgeTimerOwned,
                bridgeTimerAdjustmentSeconds = meta.bridgeTimerAdjustmentSeconds,
                bridgeTimerRevision = meta.bridgeTimerRevision, bridgeTimerStartedAtMillis = meta.bridgeTimerStartedAtMillis,
                lockedUntilMillis = meta.lockedUntilMillis)
            val day = LocalDate.now()
            val request = if (!ticket.automatic) input else {
                if (!automaticEvidence(input, tasks) { task ->
                    dao.businessRow(task.evidenceId(device, ticket.grant, day))?.pairing == ticket.pair
                }) return@Callable denied
                input.selectOrdinaryTarget(tasks,device).copy(
                    approvedTaskRead = input.taskManagement?.takeIf { it.action.readsText }?.let {
                        softwareTaskReadStamp(softwareTaskReadPreview(tasks.ordinaryForDay(meta.lastResetDay,day.toString()), it, device), device)
                    },
                    approvedStateRead = input.stateRead?.let {
                        BridgeSoftwareStateReader(RoomBridgeSoftwareSettlementRows(db)).preview(it, device, input.pointReceiptCursor)?.toString()
                    })
            }
            val legacy = request.scope() in setOf(BusinessScope.NewDraft, BusinessScope.EditDraft, BusinessScope.ArchiveDraft)
            val result = if (legacy) AppStore.createBridgeDraft(context, request) {
                permitted() && (request.decline || !meta.strictMode && !state.strictMode && meta.proofCheckJson == null)
            } else AppStore.applyBridgeSoftwareWrite(context, request, state, permitted)
            if (result.receipt != null) {
                // Abort the entire outer transaction if the grant, clock, lease or pairing changed.
                if (!permitted() || !available() || result.status == BridgeDraftStatus.Saved &&
                    (System.currentTimeMillis() >= request.expiresAt.toEpochMilli() || day != LocalDate.now()))
                    throw BridgeException(BridgeIssue.TaskConsent)
                access.record(input, ticket, result.callStatus())
                if (!gate()) throw BridgeException(BridgeIssue.Disabled)
            }
            result
        })
    }
}
