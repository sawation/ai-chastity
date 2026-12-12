package com.roulete.chastity.bridge

import com.roulete.chastity.AppState
import com.roulete.chastity.toMetaEntity
import java.time.Instant
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BridgeSoftwareStateTest {
    private val now = Instant.parse("2026-01-01T15:59:00Z")
    private val paired = UUID.randomUUID()
    private fun command(kind: BridgeSoftwareStateKind) = BridgeDraftRequest(
        BridgeSandboxDraftNamespace, UUID.randomUUID(), UUID.randomUUID(), "", now.minusSeconds(1), now.plusSeconds(60),
        BridgeSandboxDraft(paired, "", "", "", null), stateRead = kind,
    )

    @Test fun timerReadRequiresConsentAndHidesUnownedDeadline() {
        val rows = StateRows(AppState(lockedUntilMillis = now.toEpochMilli() + 10_000))
        val reader = BridgeSoftwareStateReader(rows) { now }
        val base = command(BridgeSoftwareStateKind.Timer)
        val unsigned = reader.run(base) { true }
        assertEquals(BridgeDraftStatus.Stale, unsigned.status)
        assertNull(unsigned.receipt?.stateReportJson)

        val command = command(BridgeSoftwareStateKind.Timer)
        val preview = reader.preview(BridgeSoftwareStateKind.Timer, paired)!!
        val result = reader.run(command.copy(approvedStateRead = preview.toString())) { true }.receipt!!
        val response = JSONObject(result.stateReportJson!!)
        assertTrue(response.isNull("end_millis"))
        assertFalse(response.getBoolean("active"))
        assertEquals(0, response.getInt("remaining_seconds"))
        assertEquals("timer", result.stateReportType)
        assertFalse(response.has("proof"))
        assertEquals(result, reader.run(command) { true }.receipt)
    }

    @Test fun aPreviewedBalanceMustStillMatchAndLedgerSharesOnlySelectedDomain() {
        val rows = StateRows(AppState(betaTokens = 10))
        val reader = BridgeSoftwareStateReader(rows) { now }
        val base = command(BridgeSoftwareStateKind.Points)
        val approved = reader.preview(BridgeSoftwareStateKind.Points, paired)!!.toString()
        rows.state = rows.state.copy(betaTokens = 11)
        assertEquals(BridgeDraftStatus.Stale, reader.run(base.copy(approvedStateRead = approved)) { true }.status)
        val ledger = command(BridgeSoftwareStateKind.PointTransactions)
        val preview = reader.preview(BridgeSoftwareStateKind.PointTransactions, paired)!!.toString()
        val result = reader.run(ledger.copy(approvedStateRead = preview)) { true }.receipt!!
        val record = JSONObject(result.stateReportJson!!).getJSONArray("transactions").getJSONObject(0)
        assertEquals(-3, record.getInt("points_delta"))
        assertEquals(13, record.getInt("before_balance"))
        assertEquals(10, record.getInt("after_balance"))
        assertFalse(record.has("title"))
        assertFalse(record.has("taskId"))
    }

    private class StateRows(var state: AppState) : BridgeSoftwareStateRows {
        private val saved = mutableListOf<BridgeDraftReceipt>()
        override fun meta() = state.toMetaEntity()
        override fun receipts(operation: String, key: String) = saved.filter { it.operationId == operation || it.idempotencyKey == key }
        override fun insertReceipt(receipt: BridgeDraftReceipt) { saved += receipt }
        override fun pointReceipts(device: UUID, cursor: UUID?) = listOf(BridgeDraftReceipt(
            "00000000-0000-4000-8000-000000000001", "fixture-key", "本机信息", "fixture-task", "", "", 1,
            pointsDelta = -3, balanceBefore = 13, balanceAfter = 10, sandboxDevice = device.toString()))
        override fun <T> transaction(block: () -> T): T = block()
    }
}
