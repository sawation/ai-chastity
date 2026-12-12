package com.roulete.chastity.bridge

import com.roulete.chastity.AppMetaEntity
import com.roulete.chastity.AppState
import java.security.MessageDigest
import java.time.Instant
import kotlin.math.absoluteValue

private const val MaxTimerSeconds = 86_400
private const val MaxChangeSeconds = 3_600
private const val DefaultBridgeSessionSeconds = 14_400
private const val JsonSafeInteger = 9_007_199_254_740_991L

internal data class BridgeTimerLimits(
    val perChangeSeconds: Int = MaxChangeSeconds, val perSessionSeconds: Int = DefaultBridgeSessionSeconds,
) {
    fun valid() = perChangeSeconds in 60..MaxChangeSeconds &&
        perSessionSeconds in perChangeSeconds..MaxTimerSeconds
}

internal object BridgeTimerLimitStore {
    private const val FileName = "bridge_software_timer_settings"
    fun read(context: android.content.Context): BridgeTimerLimits {
        val prefs = context.getSharedPreferences(FileName, android.content.Context.MODE_PRIVATE)
        return runCatching {
            BridgeTimerLimits(prefs.getInt("single", MaxChangeSeconds), prefs.getInt("session", DefaultBridgeSessionSeconds))
        }.getOrNull()?.takeIf { it.valid() } ?: BridgeTimerLimits()
    }

    fun save(context: android.content.Context, limits: BridgeTimerLimits): Boolean =
        BridgeSoftwareRuntime.status(context) == BridgeSoftwareStatus.Available && limits.valid() &&
            context.getSharedPreferences(FileName, android.content.Context.MODE_PRIVATE).edit()
                .putInt("single", limits.perChangeSeconds).putInt("session", limits.perSessionSeconds).commit()
}

internal data class BridgeSoftwareTimerChange(
    val deltaSeconds: Int, val expectedVersion: Long, val expectedEndMillis: Long,
) {
    fun valid() = deltaSeconds in -MaxChangeSeconds..MaxChangeSeconds && deltaSeconds != 0 &&
        expectedVersion in 0 until JsonSafeInteger && expectedEndMillis in 0..JsonSafeInteger
}

internal data class BridgeSoftwareTimerProjection(
    val endMillis: Long, val revision: Long, val epoch: Long, val usedSeconds: Int, val startedAtMillis: Long?,
) {
    fun publish(state: AppState): AppState = if (epoch <= state.bridgeSettlementEpoch) state else state.copy(
        lockedUntilMillis = endMillis, bridgeSettlementEpoch = epoch, bridgeTimerRevision = revision, bridgeTimerOwned = true,
        bridgeTimerAdjustmentSeconds = usedSeconds, bridgeTimerStartedAtMillis = startedAtMillis,
    )
}

internal interface BridgeSoftwareTimerRows {
    fun <T> transaction(block: () -> T): T
    fun meta(): AppMetaEntity?
    fun receipts(operation: String, key: String): List<BridgeDraftReceipt>
    fun insertReceipt(receipt: BridgeDraftReceipt)
    fun changeTimer(before: AppMetaEntity, change: BridgeSoftwareTimerProjection)
}

internal sealed interface LocalSoftwareTimerAction {
    data class Start(val minutes: Int) : LocalSoftwareTimerAction
    data object Adopt : LocalSoftwareTimerAction
    data object Stop : LocalSoftwareTimerAction
}

internal class BridgeSoftwareTimerWriter(
    private val rows: BridgeSoftwareTimerRows,
    private val limits: () -> BridgeTimerLimits = { BridgeTimerLimits() },
    private val clock: () -> Instant = Instant::now,
) {
    /** Only the local, attested UI can establish ownership or stop a timer without the network. */
    fun local(action: LocalSoftwareTimerAction, state: AppState, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        val before = rows.meta() ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Stale)
        if (!before.matches(state)) return@transaction BridgeDraftResult(BridgeDraftStatus.Stale)
        val now = clock().toEpochMilli()
        val remaining = before.lockedUntilMillis.takeIf { it > now }?.minus(now) ?: 0L
        val end = when (action) {
            LocalSoftwareTimerAction.Stop -> {
                if (!before.bridgeTimerOwned || remaining <= 0) return@transaction BridgeDraftResult(BridgeDraftStatus.Unavailable)
                now
            }
            LocalSoftwareTimerAction.Adopt -> {
                if (before.proofCheckJson != null || before.strictMode || before.bridgeTimerOwned ||
                    remaining !in 1..MaxTimerSeconds * 1_000L) return@transaction BridgeDraftResult(BridgeDraftStatus.Unavailable)
                before.lockedUntilMillis
            }
            is LocalSoftwareTimerAction.Start -> {
                if (before.proofCheckJson != null || before.strictMode || remaining > 0 ||
                    action.minutes !in 1..MaxTimerSeconds / 60) return@transaction BridgeDraftResult(BridgeDraftStatus.Unavailable)
                now + action.minutes * 60_000L
            }
        }
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        val projection = before.updated(end, if (action == LocalSoftwareTimerAction.Stop) before.bridgeTimerAdjustmentSeconds else 0)
            .let { if (action is LocalSoftwareTimerAction.Start) it.copy(startedAtMillis = now) else it }
        rows.changeTimer(before, projection)
        BridgeDraftResult(BridgeDraftStatus.Saved, timer = projection)
    }

    fun adjust(request: BridgeDraftRequest, state: AppState, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        val change = request.timerChange ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        if (!request.validPayload()) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)

        val device = checkNotNull(request.sandbox).device.toString()
        val operation = request.operationId.toString()
        val key = request.idempotencyKey.toString()
        val canonical = "adjust_timer:$device:${request.issuedAt}:${request.expiresAt}:${change.expectedVersion}:${change.expectedEndMillis}:${change.deltaSeconds}"
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val earlier = rows.receipts(operation, key)
        if (earlier.isNotEmpty()) {
            val first = earlier.singleOrNull() ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            if (first.operationId != operation || first.idempotencyKey != key || first.sandboxDevice != device ||
                first.requestDigest != digest) return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            return@transaction BridgeDraftResult(status(first.reason), first)
        }

        val time = clock()
        if (time < request.issuedAt) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val now = time.toEpochMilli()
        val before = rows.meta()
        val remaining = before?.lockedUntilMillis?.takeIf { it > now }?.minus(now) ?: 0L
        val newRemaining = (remaining + change.deltaSeconds * 1_000L).coerceAtLeast(0L)
        val activeLimits = limits()
        val appliedSeconds = (newRemaining - remaining).absoluteValue.secondsCeil()
        val newUsed = (before?.bridgeTimerAdjustmentSeconds ?: 0).toLong() + appliedSeconds
        val reason = when {
            time >= request.expiresAt -> "expired"
            request.decline -> "declined_on_device"
            before == null || !before.matches(state) || before.bridgeTimerRevision != change.expectedVersion ||
                before.lockedUntilMillis != change.expectedEndMillis -> "stale_revision"
            remaining <= 0 -> "no_active_timer"
            before.strictMode || before.proofCheckJson != null || !before.bridgeTimerOwned -> "timer_unavailable"
            !activeLimits.valid() || change.deltaSeconds.absoluteValue > activeLimits.perChangeSeconds ||
                newRemaining > MaxTimerSeconds * 1_000L || newUsed !in 0L..activeLimits.perSessionSeconds.toLong() -> "timer_limit"
            else -> null
        }
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        val projection = if (reason == null) {
            val meta = checkNotNull(before)
            meta.updated(now + newRemaining, newUsed.toInt()).also { rows.changeTimer(meta, it) }
        } else null
        val outcome = when (reason) {
            null -> "applied"
            "declined_on_device" -> "rejected"
            else -> "failed"
        }
        val receipt = BridgeDraftReceipt(operation, key, "", "", request.issuedAt.toString(), request.expiresAt.toString(),
            now, sandboxDevice = device, requestDigest = digest, outcome = outcome, reason = reason,
            timerVersion = projection?.revision, timerBeforeEndMillis = before?.lockedUntilMillis?.takeIf { projection != null },
            timerAfterEndMillis = projection?.endMillis, timerBeforeRemainingSeconds = remaining.secondsCeil().takeIf { projection != null },
            timerAfterRemainingSeconds = newRemaining.secondsCeil().takeIf { projection != null })
        rows.insertReceipt(receipt)
        BridgeDraftResult(status(reason), receipt, timer = projection)
    }

    private fun AppMetaEntity.matches(state: AppState) = lockedUntilMillis == state.lockedUntilMillis &&
        bridgeSettlementEpoch == state.bridgeSettlementEpoch && bridgeTimerRevision == state.bridgeTimerRevision &&
        bridgeTimerOwned == state.bridgeTimerOwned

    private fun AppMetaEntity.updated(end: Long, usedSeconds: Int) =
        BridgeSoftwareTimerProjection(end, bridgeTimerRevision + 1, bridgeSettlementEpoch + 1, usedSeconds, bridgeTimerStartedAtMillis)

    private fun Long.secondsCeil() = if (this <= 0L) 0L else (this - 1) / 1_000L + 1

    private fun status(reason: String?): BridgeDraftStatus = when (reason) {
        null -> BridgeDraftStatus.Saved
        "expired" -> BridgeDraftStatus.Expired
        "declined_on_device" -> BridgeDraftStatus.Declined
        "stale_revision" -> BridgeDraftStatus.Stale
        else -> BridgeDraftStatus.Unavailable
    }
}
