package com.roulete.chastity.bridge

import com.roulete.chastity.AppMetaEntity
import java.time.Instant
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class BridgeSoftwareStateKind(val wire: String) {
    Timer("timer"), Points("points"), PointTransactions("point_transactions"),
}

internal interface BridgeSoftwareStateRows {
    fun <T> transaction(block: () -> T): T
    fun meta(): AppMetaEntity?
    fun receipts(operation: String, key: String): List<BridgeDraftReceipt>
    fun insertReceipt(receipt: BridgeDraftReceipt)
    fun pointReceipts(device: UUID, cursor: UUID?): List<BridgeDraftReceipt>
}

internal class BridgeSoftwareStateReader(
    private val rows: BridgeSoftwareStateRows,
    private val clock: () -> Instant = Instant::now,
) {
    fun preview(kind: BridgeSoftwareStateKind, device: UUID, cursor: UUID? = null): JSONObject? = when (kind) {
        BridgeSoftwareStateKind.Timer -> rows.meta()?.let {
            JSONObject().put("timer_version", it.bridgeTimerRevision)
                .put("end_millis", it.lockedUntilMillis.takeIf { _ -> it.bridgeTimerOwned } ?: JSONObject.NULL)
                .put("started_at_millis", it.bridgeTimerStartedAtMillis.takeIf { _ -> it.bridgeTimerOwned } ?: JSONObject.NULL)
        }
        BridgeSoftwareStateKind.Points -> rows.meta()?.let {
            JSONObject().put("balance", it.betaTokens).put("balance_version", it.bridgeBalanceRevision)
        }
        BridgeSoftwareStateKind.PointTransactions -> {
            val receipts = rows.pointReceipts(device, cursor)
            JSONObject().put("transactions", JSONArray().apply {
                receipts.take(12).forEach {
                    val amount = it.pointsDelta ?: it.earnedPoints ?: return@forEach
                    put(JSONObject().put("operation_id", it.operationId).put("points_delta", amount)
                        .put("source", if (it.earnedPoints != null) "ordinary_task" else "bridge_adjustment")
                        .put("reason", it.softwareEntryReason?.takeIf { reason -> safeDraftText(reason, 1, 120) } ?: JSONObject.NULL)
                        .put("before_balance", it.balanceBefore ?: JSONObject.NULL)
                        .put("after_balance", it.balanceAfter ?: JSONObject.NULL).put("recorded_at_millis", it.recordedAt))
                }
            }).apply { if (receipts.size > 12) put("next_cursor", receipts[11].operationId) }
        }
    }

    fun run(request: BridgeDraftRequest, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        val kind = request.stateRead ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        if (!request.validPayload()) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val device = checkNotNull(request.sandbox).device
        val operation = request.operationId.toString()
        val key = request.idempotencyKey.toString()
        val identity = "software_read:${kind.wire}:$device:${request.issuedAt}:${request.expiresAt}" +
            (request.pointReceiptCursor?.let { ":$it" } ?: "")
        val earlier = rows.receipts(operation, key)
        if (earlier.isNotEmpty()) {
            val stored = earlier.singleOrNull() ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            if (stored.operationId != operation || stored.idempotencyKey != key || stored.sandboxDevice != device.toString() ||
                stored.requestDigest != identity) return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            return@transaction BridgeDraftResult(status(stored.reason), stored)
        }
        val now = clock()
        if (now < request.issuedAt) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val report = if (!request.decline && now < request.expiresAt) preview(kind, device, request.pointReceiptCursor) else null
        val reason = when {
            now >= request.expiresAt -> "expired"
            request.decline -> "declined_on_device"
            report == null || report.toString() != request.approvedStateRead -> "stale_revision"
            else -> null
        }
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        if (reason == null && kind == BridgeSoftwareStateKind.Timer) {
            val end = checkNotNull(report).optLong("end_millis", 0)
            val remaining = if (end > now.toEpochMilli()) (end - now.toEpochMilli() - 1L) / 1000L + 1L else 0L
            report.put("active", remaining != 0L).put("remaining_seconds", remaining)
        }
        val receipt = BridgeDraftReceipt(operation, key, "", "", request.issuedAt.toString(), request.expiresAt.toString(),
            now.toEpochMilli(), sandboxDevice = device.toString(), requestDigest = identity,
            outcome = when (reason) { null -> "applied"; "declined_on_device" -> "rejected"; else -> "failed" },
            reason = reason, stateReportJson = report?.toString()?.takeIf { reason == null },
            stateReportType = kind.wire.takeIf { reason == null })
        rows.insertReceipt(receipt)
        BridgeDraftResult(status(reason), receipt)
    }

    private fun status(reason: String?) = when (reason) {
        null -> BridgeDraftStatus.Saved
        "expired" -> BridgeDraftStatus.Expired
        "declined_on_device" -> BridgeDraftStatus.Declined
        else -> BridgeDraftStatus.Stale
    }
}
