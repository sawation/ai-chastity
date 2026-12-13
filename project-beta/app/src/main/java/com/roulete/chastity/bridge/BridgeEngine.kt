package com.roulete.chastity.bridge

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class BridgeView(
    val local: BridgeDeviceState, val paired: Boolean, val expires: Instant?, val enabled: Boolean,
    val pending: Int, val last: BridgeLocalRecord?, val observed: BridgeRemoteState? = null,
    val receipt: BridgeAck? = null, val remoteOperation: BridgeOperationStatus? = null,
    val issue: BridgeIssue? = null, val background: BridgeBackgroundState,
    val settings: BridgeSyncSettings, val stats: BridgeSyncStats, val retryAt: Instant?,
    val run: BridgeRun = BridgeRun(), val generation: String = "",
)

internal enum class BridgeBackgroundResult { Completed, Retry, Stopped }

/** The coordinator has no dependency on the main app, role, model, or permissions code. */
internal class BridgeEngine(
    private val ledger: BridgeLedger, private val vault: BridgeVault, private val peer: BridgePeer,
    private val foreground: () -> Boolean, private val now: () -> Instant = Instant::now,
    private val serial: Mutex = Mutex(),
    private val meter: BridgeTrafficMeter? = null,
    private val business: BridgeBusiness? = null,
) {
    private var observed: BridgeRemoteState? = null
    private var receipt: BridgeAck? = null
    private var remoteOperation: BridgeOperationStatus? = null

    suspend fun view(): BridgeView = serial.withLock { viewCurrent() }

    fun scheduledJob(): BridgeScheduledJob? = ledger.scheduledJob()

    fun stopAutomation(lease: UUID? = null) = ledger.disableBackground(lease)

    suspend fun configure(settings: BridgeSyncSettings): BridgeView {
        stopAutomation()
        return serial.withLock {
            runAction {
                if (settings.mode == BridgeMode.Saving) grant()
                ledger.configure(settings)
            }
        }
    }

    suspend fun authorizeLive(): BridgeView = serial.withLock {
        runAction {
            if (!ledger.settings().mode.usesService) return@runAction
            grant()
            ledger.enableBackground(replaceExisting = true)
        }
    }

    suspend fun close(resource: AutoCloseable) = serial.withLock { resource.close() }

    suspend fun pair(origin: BridgeOrigin, siteToken: String, code: String): BridgeView {
        ledger.pauseAll()
        return serial.withLock {
            runAction {
                requireForeground()
                val old = vault.read()
                if (old != null && old.origin != origin) throw BridgeException(BridgeIssue.OriginPinned)
                ledger.ensureOrigin(origin)
                val id = ledger.state().id
                val grant = outbound { peer.pair(origin, siteToken, id, code) }
                requireForeground()
                checkGrant(grant, id)
                ledger.bind(origin)
                vault.save(grant.credentials(origin, siteToken))
                forgetRemote()
            }
        }
    }

    suspend fun allowConnection(agree: Boolean): BridgeView {
        if (!agree) ledger.setEnabled(false)
        return serial.withLock {
            runAction {
                if (agree) {
                    grant()
                    ledger.setEnabled(true)
                } else {
                    forgetRemote()
                }
            }
        }
    }

    suspend fun syncOnce(
        explicit: Boolean = false,
        pageResumed: () -> Boolean = foreground,
        serviceRunning: (UUID?) -> Boolean = { false },
    ): BridgeView = serial.withLock {
        runAction {
            if (explicit) {
                trackSync()
            } else {
                val permitted = { ledger.pageAutomationAllowed(serviceRunning) && pageResumed() }
                if (ledger.pageAutomationAllowed(serviceRunning)) trackSync(permitted = permitted)
            }
        }
    }

    suspend fun allowBackground(agree: Boolean): BridgeView {
        // This write must not wait for an in-flight network call holding the mutex.
        if (!agree) ledger.disableBackground()
        return serial.withLock {
            runAction {
                if (agree) {
                    grant()
                    val settings = ledger.settings()
                    if (settings.mode == BridgeMode.Saving) ledger.enableBackground()
                    else ledger.configure(BridgeSyncSettings(BridgeMode.Saving))
                }
            }
        }
    }

    suspend fun syncInBackground(lease: UUID): BridgeBackgroundResult = serial.withLock {
        if (ledger.background().lease != lease) return@withLock BridgeBackgroundResult.Stopped
        val issue = try {
            trackSync(lease)
            null
        } catch (blocked: BridgeException) {
            blocked.retryAt?.let(ledger::deferNetworkUntil)
            blocked.issue
        }
        if (ledger.background().lease != lease) return@withLock BridgeBackgroundResult.Stopped
        val retry = issue == BridgeIssue.Temporary || issue == BridgeIssue.RateLimited
        val stop = issue != null && !retry
        ledger.recordBackground(lease, now(), issue, stop)
        stopOnIssue(issue)
        when {
            stop -> BridgeBackgroundResult.Stopped
            retry -> BridgeBackgroundResult.Retry
            else -> BridgeBackgroundResult.Completed
        }
    }

    private suspend fun trackSync(lease: UUID? = null, permitted: () -> Boolean = foreground) {
        checkCooldown()
        meter?.drain()
        val start = System.nanoTime()
        var issue: BridgeIssue? = null
        try {
            // The simulator page preference controls only the optional page poll. A validated
            // service lease, scheduled worker or explicit sync is already an intake trigger.
            val software = business?.takeIf { ledger.state().origin?.value == BridgeSandboxOrigin }
            val simulatorIssue = try {
                synchronize(lease, permitted)
                null
            } catch (problem: BridgeException) {
                if (software == null || problem.issue !in setOf(BridgeIssue.Temporary, BridgeIssue.Conflict)) throw problem
                problem.issue
            }
            if (software != null) {
                val job = currentCoroutineContext()[kotlinx.coroutines.Job]
                val valid = { job?.isActive != false && permitted() && (lease == null || ledger.background().lease == lease) }
                if (valid()) businessExchangeLocked(software, true, true, valid)
            }
            if (simulatorIssue != null) {
                ledger.businessStatus(ledger.runStatus().businessStatus.substringBefore(" · 模拟") + " · 模拟队列异常")
                throw BridgeException(BridgeIssue.Temporary)
            }
        } catch (failure: BridgeException) {
            issue = failure.issue
            throw failure
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            issue = BridgeIssue.Interrupted
            throw cancelled
        } catch (failure: Exception) {
            issue = BridgeIssue.Storage
            throw failure
        } finally {
            ledger.finished(now(), issue)
            ledger.recordSync(issue, (System.nanoTime() - start) / 1_000_000, meter?.drain() ?: BridgeTraffic())
        }
    }

    private suspend fun synchronize(lease: UUID?, permitted: () -> Boolean) {
        val auth = grant()
        replay(auth, permitted)
        val local = ledger.state()
        val remote = outbound(permitted) { peer.state(auth) }
        observed = when {
            remote == null -> outbound(permitted) { peer.publish(auth, local) }.also { sameState(local, it) }
            else -> remote.also { sameState(local, it) }
        }
        val operation = outbound(permitted) { peer.claim(auth) } ?: return
        val request = currentCoroutineContext()
        request.ensureActive()
        if (auth.expires <= now()) throw BridgeException(BridgeIssue.Expired)
        val recorded = ledger.apply(auth.origin, operation, now(), lease) {
            request.ensureActive()
            permitted()
        }
        acknowledge(auth, recorded, permitted)
    }

    fun localPair() = ledger.businessPair()

    suspend fun businessExchange(client: BridgeBusiness, claim: Boolean, allowed: () -> Boolean) =
        serial.withLock { businessExchangeLocked(client, false, claim, allowed) }

    private suspend fun businessExchangeLocked(client: BridgeBusiness, auto: Boolean, claim: Boolean,
        allowed: () -> Boolean): BridgeDraftRequest? = sandboxAction(allowed, false) { auth, device ->
        val generation = ledger.businessPair()
        val gate = { allowed() && foreground() && !ledger.repairRequired() &&
            auth.expires > now() && ledger.businessPair() == generation }
        val transport = peer as? BridgeSandboxDraftPeer ?: throw BridgeException(BridgeIssue.Protocol)
        var contacted = false
        val pending = client.exchange(device, generation, auto, claim, gate, claimNext = { grants, held ->
            outbound(gate) {
                transport.claimSandboxDraft(auth, device, true, BusinessScope.Complete in grants,
                    BusinessScope.PointsWrite in grants, BusinessScope.TimerWrite in grants, BusinessScope.TasksRead in grants,
                    BridgeOrdinaryTaskAction.entries.filter { !it.readsText && it.scope() in grants }.toSet(),
                    BusinessScope.PointsRead in grants, BusinessScope.TimerRead in grants, buildList {
                        if (BusinessScope.NewDraft in grants) add("create_task_draft")
                        if (BusinessScope.EditDraft in grants) add("update_task_draft")
                        if (BusinessScope.ArchiveDraft in grants) add("archive_task_draft")
                    }, held).also { operation ->
                        contacted = true
                        ledger.checkedBusiness(now(), operation != null, if (operation == null) "业务队列已检查" else "已领取业务")
                    }
            }
        }, send = { receipt, maySend ->
            outbound({ gate() && maySend() }) { transport.acknowledgeSandboxDraft(auth, receipt) }
            contacted = true
            ledger.checkedBusiness(now(), true, "业务回执已送达")
        })
        if (pending != null) ledger.businessStatus("业务等待本人确认")
        else if (!contacted && claim) ledger.businessStatus("业务未领取 · 请检查授权、暂停或单次占用")
        pending
    }

    suspend fun claimSandboxDraft(
        permitted: () -> Boolean,
        pending: (UUID) -> List<BridgeDraftReceipt>,
        delivered: (UUID, BridgeDraftReceipt, Long) -> Unit,
        claim: Boolean = true,
        revisions: Boolean = false,
        softwareCompletion: Boolean = false,
        pointsAdjustment: Boolean = false,
        timerAdjustment: Boolean = false,
        taskRead: Boolean = false,
        taskWrites: Set<BridgeOrdinaryTaskAction> = emptySet(),
        walletRead: Boolean = false,
        timerRead: Boolean = false,
    ): BridgeDraftRequest? = serial.withLock {
        sandboxAction(permitted) { auth, device ->
            val networkAllowed = { permitted() && ledger.enabled() && auth.expires > now() }
            val draftPeer = peer as? BridgeSandboxDraftPeer ?: throw BridgeException(BridgeIssue.Protocol)
            pending(device).forEach { local ->
                check(local.sandboxDevice == device.toString())
                if (local.taskReportSharesText && !taskRead) throw BridgeException(BridgeIssue.TaskConsent)
                val mayShareState = when (local.stateReportType) {
                    null -> true
                    BridgeSoftwareStateKind.Timer.wire -> timerRead
                    BridgeSoftwareStateKind.Points.wire, BridgeSoftwareStateKind.PointTransactions.wire -> walletRead
                    else -> false
                }
                if (!mayShareState) throw BridgeException(BridgeIssue.StateConsent)
                outbound(networkAllowed) { draftPeer.acknowledgeSandboxDraft(auth, local) }
                delivered(device, local, now().toEpochMilli())
            }
            if (claim) outbound(networkAllowed) { draftPeer.claimSandboxDraft(auth, device, revisions, softwareCompletion, pointsAdjustment, timerAdjustment, taskRead, taskWrites, walletRead, timerRead) } else null
        }
    }

    suspend fun confirmSandboxDraft(
        draft: BridgeDraftRequest,
        permitted: () -> Boolean,
        commit: suspend (BridgeDraftRequest, () -> Boolean) -> BridgeDraftResult,
    ): BridgeDraftResult = serial.withLock {
        sandboxAction(permitted, draft.ticket == null) { auth, device ->
            if (draft.sandbox?.device != device || !draft.validPayload()) throw BridgeException(BridgeIssue.Protocol)
            commit(draft) { permitted() && foreground() && (draft.ticket != null || ledger.enabled()) && auth.expires > now() &&
                !ledger.repairRequired() && (draft.ticket == null || draft.ticket.pair == ledger.businessPair()) }
        }
    }

    private suspend fun <T> sandboxAction(
        permitted: () -> Boolean,
        requirePageOptIn: Boolean = true,
        action: suspend (BridgePairing, UUID) -> T,
    ): T {
        val auth = grant()
        if (!permitted()) throw BridgeException(BridgeIssue.Foreground)
        if (requirePageOptIn && !ledger.enabled()) throw BridgeException(BridgeIssue.Disabled)
        if (auth.origin.value != BridgeSandboxOrigin) throw BridgeException(BridgeIssue.OriginPinned)
        return try {
            action(auth, ledger.state().id)
        } catch (blocked: BridgeException) {
            blocked.retryAt?.let(ledger::deferNetworkUntil)
            if (blocked.issue == BridgeIssue.Authorization || blocked.issue == BridgeIssue.Expired) stopOnIssue(blocked.issue)
            throw blocked
        }
    }

    suspend fun lookup(id: UUID): BridgeView = serial.withLock {
        runAction {
            val auth = grant()
            remoteOperation = outbound { peer.operation(auth, id) }
        }
    }

    suspend fun rotate(): BridgeView = serial.withLock {
        runAction {
            val auth = grant()
            replay(auth)
            val replacement = outbound { peer.rotate(auth) }
            checkGrant(replacement, ledger.state().id)
            vault.save(replacement.credentials(auth.origin, auth.siteToken))
        }
    }

    suspend fun revoke(): BridgeView {
        ledger.pauseAll()
        return serial.withLock {
            runAction {
                val auth = grant()
                replay(auth)
                outbound { peer.revoke(auth) }
                ledger.setEnabled(false)
                vault.clear()
                forgetRemote()
            }
        }
    }

    suspend fun forgetLocal(): BridgeView {
        ledger.pauseAll()
        return serial.withLock {
            runAction {
                ledger.setEnabled(false)
                vault.clear()
                forgetRemote()
            }
        }
    }

    private suspend fun replay(auth: BridgePairing, permitted: () -> Boolean = foreground) {
        while (true) {
            val pending = ledger.pending(auth.origin)
            if (pending.isEmpty()) break
            pending.forEach { acknowledge(auth, it, permitted) }
        }
        if (ledger.pendingCount() != 0) throw BridgeException(BridgeIssue.OriginPinned)
    }

    private suspend fun acknowledge(auth: BridgePairing, expected: BridgeReceipt, permitted: () -> Boolean) {
        val ack = outbound(permitted) { peer.receipt(auth, expected) }
        ledger.acknowledge(auth.origin, expected, ack, now())
        receipt = ack
    }

    private fun sameState(local: BridgeDeviceState, remote: BridgeRemoteState) {
        if (local.id != remote.device || local.points != remote.points || local.version != remote.version) {
            throw BridgeException(BridgeIssue.Conflict)
        }
    }

    private fun checkGrant(grant: BridgeDeviceGrant, expected: UUID) {
        if (grant.device != expected || grant.expires <= now()) throw BridgeException(BridgeIssue.Protocol)
    }

    private fun grant(): BridgePairing {
        requireForeground()
        val pair = vault.read() ?: throw BridgeException(BridgeIssue.Authorization)
        if (ledger.repairRequired()) throw BridgeException(BridgeIssue.Authorization)
        if (pair.expires <= now()) throw BridgeException(BridgeIssue.Expired)
        if (ledger.state().origin != pair.origin) throw BridgeException(BridgeIssue.OriginPinned)
        return pair
    }

    private suspend fun <T> outbound(permitted: () -> Boolean = foreground, action: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        requireForeground()
        if (!permitted()) throw BridgeException(BridgeIssue.Foreground)
        checkCooldown()
        val result = action()
        currentCoroutineContext().ensureActive()
        requireForeground()
        if (!permitted()) throw BridgeException(BridgeIssue.Foreground)
        return result
    }

    private fun requireForeground() {
        if (!foreground()) throw BridgeException(BridgeIssue.Foreground)
    }

    private fun checkCooldown() {
        val retry = ledger.retryAt()
        if (retry != null && retry > now()) throw BridgeException(BridgeIssue.RateLimited, retry)
    }

    private fun forgetRemote() {
        observed = null
        receipt = null
        remoteOperation = null
    }

    private fun viewCurrent(issue: BridgeIssue? = null): BridgeView {
        val pairing = try { vault.read() } catch (failure: BridgeException) {
            return BridgeView(ledger.state(), false, null, false, ledger.pendingCount(), ledger.last(), issue = failure.issue,
                background = ledger.background(), settings = ledger.settings(), stats = ledger.stats(), retryAt = ledger.retryAt(), run = ledger.runStatus(), generation = ledger.businessPair())
        }
        val repair = pairing != null && ledger.repairRequired()
        return BridgeView(ledger.state(), pairing != null, pairing?.expires, ledger.enabled() && !repair, ledger.pendingCount(),
            ledger.last(), observed, receipt, remoteOperation, issue ?: if (repair) BridgeIssue.Authorization else null,
            ledger.background(), ledger.settings(), ledger.stats(), ledger.retryAt(), ledger.runStatus(), ledger.businessPair())
    }

    private suspend inline fun runAction(action: () -> Unit): BridgeView {
        var issue: BridgeIssue? = null
        try {
            action()
        } catch (blocked: BridgeException) {
            issue = blocked.issue
            blocked.retryAt?.let(ledger::deferNetworkUntil)
            stopOnIssue(issue)
        }
        return viewCurrent(issue)
    }

    private fun stopOnIssue(issue: BridgeIssue?) {
        if (issue !in StopIssues) return
        ledger.background().lease?.let { ledger.recordBackground(it, now(), issue, stop = true) }
        if (issue == BridgeIssue.Authorization || issue == BridgeIssue.Expired) ledger.requireRepair()
        else ledger.setEnabled(false)
    }

    private companion object {
        val StopIssues = setOf(BridgeIssue.Authorization, BridgeIssue.Expired, BridgeIssue.Conflict,
            BridgeIssue.Protocol, BridgeIssue.Origin, BridgeIssue.CredentialStore, BridgeIssue.OriginPinned)
    }
}
