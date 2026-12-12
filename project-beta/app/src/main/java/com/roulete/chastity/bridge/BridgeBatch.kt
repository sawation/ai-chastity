package com.roulete.chastity.bridge

import com.roulete.chastity.AppState
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** One transaction for the entire envelope. Business failures are per item; storage errors roll back all. */
internal class BridgeBatch(
    private val rows: BridgeSoftwareSettlementRows,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    fun complete(request: BridgeDraftRequest, state: AppState, allowed: () -> Boolean): BridgeDraftResult =
        rows.transaction {
            require(request.validPayload() && request.batch.isNotEmpty())
            if (!allowed()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
            val device = checkNotNull(request.sandbox).device
            val op = request.operationId.toString()
            val key = request.idempotencyKey.toString()
            val identity = "batch:$device:${request.issuedAt}:${request.expiresAt}:${request.batch}"
            val prior = rows.receipts(op, key)
            if (prior.isNotEmpty()) {
                val receipt = prior.singleOrNull()
                if (receipt?.operationId != op || receipt.idempotencyKey != key || receipt.requestDigest != identity)
                    return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
                return@transaction BridgeDraftResult(when (receipt.reason) {
                    "expired" -> BridgeDraftStatus.Expired
                    "declined_on_device" -> BridgeDraftStatus.Declined
                    else -> BridgeDraftStatus.Saved
                }, receipt)
            }
            val now = clock()
            require(now >= request.issuedAt)
            val reason = when {
                now >= request.expiresAt -> "expired"
                request.decline -> "declined_on_device"
                else -> null
            }
            val changes = mutableListOf<BridgeSoftwareSettlement>()
            val items = JSONArray()
            var current = state
            // Subreceipts carry the original cycle claim and ledger link but never enter the network outbox.
            val childRows = object : BridgeSoftwareSettlementRows by rows {
                override fun insertReceipt(receipt: BridgeDraftReceipt) {
                    rows.insertReceipt(receipt.copy(deliveredAt = now.toEpochMilli()))
                }
            }
            val writer = BridgeSoftwareSettlementWriter(childRows, { now }, zone)
            if (reason == null) request.batch.forEach { target ->
                val selected = current.tasks.singleOrNull {
                    it.isOriginalSoftwareTask() && it.bridgeTaskReference(device) == target.reference
                }
                val child = request.copy(batch = emptyList(), completionTarget = target, selectedTask = selected?.id,
                    operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID())
                val result = writer.complete(child, current, allowed)
                val saved = checkNotNull(result.receipt)
                val item = JSONObject().put("task_ref", target.reference)
                    .put("expected_task_revision", target.expectedRevision).put("status", saved.outcome)
                if (result.settlement != null) {
                    changes += result.settlement
                    current = result.settlement.publish(current)
                    item.put("earned_points", saved.earnedPoints).put("ledger_id", saved.operationId)
                        .put("revision", target.expectedRevision + 1)
                } else item.put("reason", checkNotNull(saved.reason))
                items.put(item)
            }
            check(allowed() && (reason != null || clock() < request.expiresAt))
            val receipt = BridgeDraftReceipt(op, key, "", "", request.issuedAt.toString(), request.expiresAt.toString(),
                now.toEpochMilli(), sandboxDevice = device.toString(), requestDigest = identity,
                outcome = when (reason) { null -> "applied"; "expired" -> "failed"; else -> "rejected" },
                reason = reason, taskReportJson = if (reason == null) JSONObject().put("batch", items).toString() else null)
            rows.insertReceipt(receipt)
            BridgeDraftResult(when (reason) {
                null -> BridgeDraftStatus.Saved
                "expired" -> BridgeDraftStatus.Expired
                else -> BridgeDraftStatus.Declined
            }, receipt, settlements = changes)
        }
}
