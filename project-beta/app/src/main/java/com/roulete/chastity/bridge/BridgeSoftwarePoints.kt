package com.roulete.chastity.bridge

import com.roulete.chastity.AppState
import com.roulete.chastity.HistoryEntry
import java.security.MessageDigest
import java.time.Instant

internal data class BridgeSoftwarePointsChange(val delta: Int, val expectedVersion: Long, val reason: String) {
    fun valid() = delta in -5..5 && delta != 0 &&
        expectedVersion in 0 until 9_007_199_254_740_991L && safeDraftText(reason, 1, 120)
}

internal class BridgeSoftwarePointsWriter(
    private val rows: BridgeSoftwareSettlementRows,
    private val clock: () -> Instant = Instant::now,
) {
    fun adjust(request: BridgeDraftRequest, state: AppState, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        val change = request.pointsChange ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        if (!request.validPayload()) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val device = checkNotNull(request.sandbox).device.toString()
        val operation = request.operationId.toString()
        val key = request.idempotencyKey.toString()
        val canonical = "adjust_points:$device:${request.issuedAt}:${request.expiresAt}:${change.expectedVersion}:${change.delta}:${change.reason}"
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        val earlier = rows.receipts(operation, key)
        if (earlier.isNotEmpty()) {
            val original = earlier.singleOrNull() ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            if (original.operationId != operation || original.idempotencyKey != key || original.sandboxDevice != device ||
                original.requestDigest != digest) return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            return@transaction BridgeDraftResult(pointsStatus(original.reason), original)
        }

        val now = clock()
        if (now < request.issuedAt) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val before = rows.meta()
        val nextBalance = (before?.betaTokens?.toLong() ?: 0L) + change.delta
        val rejection = when {
            now >= request.expiresAt -> "expired"
            request.decline -> "declined_on_device"
            before == null || before.strictMode || before.proofCheckJson != null ||
                before.bridgeBalanceRevision != change.expectedVersion || before.bridgeSettlementEpoch != state.bridgeSettlementEpoch ||
                before.betaTokens != state.betaTokens -> "stale_revision"
            nextBalance !in 0L..Int.MAX_VALUE.toLong() -> "points_out_of_range"
            else -> null
        }
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)

        val settlement = if (rejection == null) {
            val meta = checkNotNull(before)
            val entry = HistoryEntry(id = operation, title = "Bridge 积分调整", detail = change.reason, minutesDelta = 0,
                kind = "bridge_points", timestampMillis = now.toEpochMilli(), pointsDelta = change.delta)
            BridgeSoftwareSettlement(null, nextBalance.toInt(), entry, meta.bridgeSettlementEpoch + 1)
                .also { rows.adjustBalance(meta, it) }
        } else null
        val outcome = when (rejection) {
            null -> "applied"
            "declined_on_device" -> "rejected"
            else -> "failed"
        }
        val receipt = BridgeDraftReceipt(operation, key, "", "", request.issuedAt.toString(), request.expiresAt.toString(),
            now.toEpochMilli(), sandboxDevice = device, requestDigest = digest, outcome = outcome, reason = rejection,
            pointsDelta = change.delta.takeIf { settlement != null },
            balanceVersion = before?.bridgeBalanceRevision?.let { it + 1 }?.takeIf { settlement != null },
            balanceBefore = before?.betaTokens?.takeIf { settlement != null }, balanceAfter = settlement?.balance, softwareEntryReason = change.reason.takeIf { settlement != null })
        rows.insertReceipt(receipt)
        BridgeDraftResult(pointsStatus(rejection), receipt, settlement = settlement)
    }

    private fun pointsStatus(reason: String?): BridgeDraftStatus = when (reason) {
        null -> BridgeDraftStatus.Saved
        "expired" -> BridgeDraftStatus.Expired
        "declined_on_device" -> BridgeDraftStatus.Declined
        "stale_revision" -> BridgeDraftStatus.Stale
        else -> BridgeDraftStatus.Unavailable
    }
}
