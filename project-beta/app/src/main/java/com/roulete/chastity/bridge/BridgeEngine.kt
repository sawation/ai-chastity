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
)

internal enum class BridgeBackgroundResult { Completed, Retry, Stopped }

/** The coordinator has no dependency on the main app, role, model, or permissions code. */
internal class BridgeEngine(
    private val ledger: BridgeLedger, private val vault: BridgeVault, private val peer: BridgePeer,
    private val foreground: () -> Boolean, private val now: () -> Instant = Instant::now,
    private val serial: Mutex = Mutex(),
) {
    private var observed: BridgeRemoteState? = null
    private var receipt: BridgeAck? = null
    private var remoteOperation: BridgeOperationStatus? = null

    suspend fun view(): BridgeView = serial.withLock { viewCurrent() }

    fun backgroundLease(): UUID? = ledger.background().lease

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
                val grant = peer.pair(origin, siteToken, id, code)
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

    suspend fun syncOnce(): BridgeView = serial.withLock {
        runAction {
            if (ledger.enabled()) synchronize()
        }
    }

    suspend fun allowBackground(agree: Boolean): BridgeView {
        // This write must not wait for an in-flight network call holding the mutex.
        if (!agree) ledger.disableBackground()
        return serial.withLock {
            runAction {
                if (agree) {
                    grant()
                    ledger.enableBackground()
                }
            }
        }
    }

    suspend fun syncInBackground(lease: UUID): BridgeBackgroundResult = serial.withLock {
        if (ledger.background().lease != lease) return@withLock BridgeBackgroundResult.Stopped
        val issue = try {
            synchronize(lease)
            null
        } catch (blocked: BridgeException) {
            blocked.issue
        }
        if (ledger.background().lease != lease) return@withLock BridgeBackgroundResult.Stopped
        val stop = issue != null && issue != BridgeIssue.Temporary
        ledger.recordBackground(lease, now(), issue, stop)
        stopOnIssue(issue)
        when {
            stop -> BridgeBackgroundResult.Stopped
            issue == BridgeIssue.Temporary -> BridgeBackgroundResult.Retry
            else -> BridgeBackgroundResult.Completed
        }
    }

    private suspend fun synchronize(lease: UUID? = null) {
        val auth = grant()
        replay(auth)
        val local = ledger.state()
        val remote = outbound { peer.state(auth) }
        observed = when {
            remote == null -> outbound { peer.publish(auth, local) }.also { sameState(local, it) }
            else -> remote.also { sameState(local, it) }
        }
        val operation = outbound { peer.claim(auth) } ?: return
        currentCoroutineContext().ensureActive()
        requireForeground()
        if (auth.expires <= now()) throw BridgeException(BridgeIssue.Expired)
        val recorded = ledger.apply(auth.origin, operation, now(), lease, requireForegroundConsent = lease == null)
        acknowledge(auth, recorded)
    }

    suspend fun lookup(id: UUID): BridgeView = serial.withLock {
        runAction {
            val auth = grant()
            if (ledger.enabled()) remoteOperation = outbound { peer.operation(auth, id) }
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

    private suspend fun replay(auth: BridgePairing) {
        while (true) {
            val pending = ledger.pending(auth.origin)
            if (pending.isEmpty()) break
            pending.forEach { acknowledge(auth, it) }
        }
        if (ledger.pendingCount() != 0) throw BridgeException(BridgeIssue.OriginPinned)
    }

    private suspend fun acknowledge(auth: BridgePairing, expected: BridgeReceipt) {
        val ack = outbound { peer.receipt(auth, expected) }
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

    private inline suspend fun <T> outbound(action: () -> T): T {
        requireForeground()
        val result = action()
        requireForeground()
        return result
    }

    private fun requireForeground() {
        if (!foreground()) throw BridgeException(BridgeIssue.Foreground)
    }

    private fun forgetRemote() {
        observed = null
        receipt = null
        remoteOperation = null
    }

    private fun viewCurrent(issue: BridgeIssue? = null): BridgeView {
        val pairing = try { vault.read() } catch (failure: BridgeException) {
            return BridgeView(ledger.state(), false, null, false, ledger.pendingCount(), ledger.last(), issue = failure.issue,
                background = ledger.background())
        }
        val repair = pairing != null && ledger.repairRequired()
        return BridgeView(ledger.state(), pairing != null, pairing?.expires, ledger.enabled() && !repair, ledger.pendingCount(),
            ledger.last(), observed, receipt, remoteOperation, issue ?: if (repair) BridgeIssue.Authorization else null,
            ledger.background())
    }

    private suspend inline fun runAction(action: () -> Unit): BridgeView {
        var issue: BridgeIssue? = null
        try {
            action()
        } catch (blocked: BridgeException) {
            issue = blocked.issue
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

internal fun bridgePollDelay(failures: Int) = (8_000L shl failures.coerceIn(0, 4)).coerceAtMost(90_000)
