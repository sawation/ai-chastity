package com.roulete.chastity.bridge

import com.roulete.chastity.AppState
import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.ProofCheck
import com.roulete.chastity.toMetaEntity
import com.roulete.chastity.withDailyReset
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class BridgeSoftwareTimerTest {
    private val now = Instant.parse("2026-01-01T15:59:00Z")
    private val nowMillis = now.toEpochMilli()
    private val paired = UUID.randomUUID()
    private val initial = AppState(lockedUntilMillis = nowMillis, betaTokens = 17, lastResetDay = "2000-01-01")
    private fun request(state: AppState, delta: Int) = BridgeDraftRequest(
        BridgeSandboxDraftNamespace, UUID.randomUUID(), UUID.randomUUID(), "", now.minusSeconds(1), now.plusSeconds(60),
        BridgeSandboxDraft(paired, "", "", "", null),
        timerChange = BridgeSoftwareTimerChange(delta, state.bridgeTimerRevision, state.lockedUntilMillis),
    )

    @Test fun noActiveRemoteStartClampReplayAndStaleEnd() {
        val rows = TimerRows(initial)
        val writer = BridgeSoftwareTimerWriter(rows) { now }
        assertEquals("no_active_timer", writer.adjust(request(rows.state, 30), rows.state) { true }.receipt?.reason)
        assertEquals(nowMillis, rows.state.lockedUntilMillis)
        val local = writer.local(LocalSoftwareTimerAction.Start(1), rows.state) { true }
        assertEquals(BridgeDraftStatus.Saved, local.status)
        assertEquals(nowMillis + 60_000, rows.state.lockedUntilMillis)
        val peer = request(rows.state, -120)
        val changed = writer.adjust(peer, rows.state) { true }
        val receipt = checkNotNull(changed.receipt)
        assertEquals(nowMillis + 60_000, receipt.timerBeforeEndMillis)
        assertEquals(nowMillis, receipt.timerAfterEndMillis)
        assertEquals(60L, receipt.timerBeforeRemainingSeconds)
        assertEquals(0L, receipt.timerAfterRemainingSeconds)
        assertEquals(2L, receipt.timerVersion)
        assertEquals(17, rows.state.betaTokens)
        assertNull(writer.adjust(peer, rows.state) { true }.timer)
        val outdated = request(rows.state, 1).let {
            it.copy(timerChange = checkNotNull(it.timerChange).copy(expectedEndMillis = nowMillis + 1))
        }
        assertEquals(BridgeDraftStatus.Stale, writer.adjust(outdated, rows.state) { true }.status)
    }

    @Test fun offlineStopPreservesMetadataAndDailyResetDoesNotOwnTheClock() {
        val owned = initial.copy(lockedUntilMillis = nowMillis + 120_000, bridgeTimerOwned = true,
            proofCheck = ProofCheck(code = "fixture", frozenRemainingMillis = 10_000, startedAtMillis = 1L),
            proofChecksEnabled = true, strictMode = true, pendingExtensionMinutes = 91, lastEmergencyAt = 80,
            tasks = listOf(DailyTask(title = "日语阅读", validationStatus = MissionValidationStatus.Validated)))
        val daily = owned.withDailyReset(legacyTimerEffects = false)
        assertEquals(owned.lockedUntilMillis, daily.lockedUntilMillis)
        assertEquals(owned.lockedSinceMillis, daily.lockedSinceMillis)
        assertEquals(owned.history, daily.history)
        assertEquals(owned.proofCheck, daily.proofCheck)
        val rows = TimerRows(owned)
        val writer = BridgeSoftwareTimerWriter(rows) { now }
        assertEquals("timer_unavailable", writer.adjust(request(owned, 60), owned) { true }.receipt?.reason)
        val stop = writer.local(LocalSoftwareTimerAction.Stop, rows.state) { true }
        assertEquals(BridgeDraftStatus.Saved, stop.status)
        assertEquals(nowMillis, rows.state.lockedUntilMillis)
        assertEquals(owned.proofCheck, rows.state.proofCheck)
        assertEquals(owned.proofChecksEnabled, rows.state.proofChecksEnabled)
        assertEquals(owned.pendingExtensionMinutes, rows.state.pendingExtensionMinutes)
        assertEquals(owned.lastEmergencyAt, rows.state.lastEmergencyAt)
        assertEquals(owned.history, rows.state.history)
    }

    @Test fun authorizationRecheckExpiryCumulativeLimitAndRollback() {
        val owned = initial.copy(lockedUntilMillis = nowMillis + 5_000, bridgeTimerOwned = true,
            bridgeTimerAdjustmentSeconds = 14_399)
        val rows = TimerRows(owned)
        val writer = BridgeSoftwareTimerWriter(rows) { now }
        val tooLarge = writer.adjust(request(owned, 2), owned) { true }
        assertEquals("timer_limit", tooLarge.receipt?.reason)
        val expired = request(owned, 1).copy(expiresAt = now)
        assertEquals(BridgeDraftStatus.Expired, writer.adjust(expired, owned) { true }.status)
        var checks = 0
        assertEquals(BridgeDraftStatus.Denied, writer.adjust(request(owned, 1), owned) { ++checks == 1 }.status)
        val command = request(owned, 1)
        rows.rejectReceipt = true
        assertThrows(IllegalStateException::class.java) { writer.adjust(command, owned) { true } }
        assertEquals(owned, rows.state)
        rows.rejectReceipt = false
        assertEquals(6L, writer.adjust(command, owned) { true }.receipt?.timerAfterRemainingSeconds)
        assertEquals(14_400, rows.state.bridgeTimerAdjustmentSeconds)
    }

    @Test fun configuredCapsIncludeDecreasesAndUseOnlyActualClampedTime() {
        val state = AppState(lockedUntilMillis = now.toEpochMilli() + 120_000L, bridgeTimerOwned = true)
        val rows = TimerRows(state)
        var configured = BridgeTimerLimits(60, 120)
        val writer = BridgeSoftwareTimerWriter(rows, limits = { configured }) { now }
        assertEquals("timer_limit", writer.adjust(request(rows.state, -61), rows.state) { true }.receipt?.reason)
        assertEquals(60, writer.adjust(request(rows.state, -60), rows.state) { true }.timer?.usedSeconds)
        assertEquals(61, writer.adjust(request(rows.state, 1), rows.state) { true }.timer?.usedSeconds)
        configured = BridgeTimerLimits(90, 121)
        assertEquals("timer_limit", writer.adjust(request(rows.state, -90), rows.state) { true }.receipt?.reason)
        configured = BridgeTimerLimits(90, 122)
        val clamped = writer.adjust(request(rows.state, -90), rows.state) { true }
        assertEquals(122, clamped.timer?.usedSeconds)
        assertEquals(0L, clamped.receipt?.timerAfterRemainingSeconds)
    }

    private class TimerRows(var state: AppState) : BridgeSoftwareTimerRows {
        private val saved = mutableListOf<BridgeDraftReceipt>()
        var rejectReceipt = false
        override fun meta() = state.toMetaEntity()
        override fun receipts(operation: String, key: String) = saved.filter { it.operationId == operation || it.idempotencyKey == key }
        override fun insertReceipt(receipt: BridgeDraftReceipt) {
            check(!rejectReceipt)
            saved += receipt
        }
        override fun changeTimer(before: com.roulete.chastity.AppMetaEntity, change: BridgeSoftwareTimerProjection) {
            check(before.lockedUntilMillis == state.lockedUntilMillis)
            state = change.publish(state)
        }
        override fun <T> transaction(block: () -> T): T {
            val oldState = state
            val oldReceipts = saved.toList()
            return try { block() } catch (failure: Exception) {
                state = oldState
                saved.clear()
                saved.addAll(oldReceipts)
                throw failure
            }
        }
    }
}
