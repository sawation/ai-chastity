package com.roulete.chastity.bridge

import com.roulete.chastity.AppState
import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.toMetaEntity
import com.roulete.chastity.withDailyReset
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class BridgeSoftwareSettlementTest {
    private val now = Instant.parse("2026-01-01T15:59:00Z")
    private val day = ZoneId.of("Asia/Shanghai")
    private val task = DailyTask(id = "existing-study-fixture", title = "阅读日语课文", rewardTokens = 5,
        validationStatus = MissionValidationStatus.Validated, difficulty = MissionDifficulty.Easy)
    private val original = AppState(tasks = listOf(task), betaTokens = 12, lockedUntilMillis = 44)

    private fun request() = BridgeDraftRequest(
        BridgeSandboxDraftNamespace, UUID.randomUUID(), UUID.randomUUID(), "", now.minusSeconds(1), now.plusSeconds(3600),
        BridgeSandboxDraft(UUID.randomUUID(), "", "", "", null), softwareCompletion = true, selectedTask = task.id,
    )

    @Test fun actualBindingAndManifestCapabilitiesFailClosed() {
        val safe = emptySet<String>()
        assertEquals(BridgeSoftwareStatus.OtherBuild, BridgeSoftwareRuntime.evaluate(false, false, safe, safe))
        assertEquals(BridgeSoftwareStatus.Bound, BridgeSoftwareRuntime.evaluate(true, true, safe, safe))
        assertEquals(BridgeSoftwareStatus.CapabilityMismatch, BridgeSoftwareRuntime.evaluate(true, false,
            setOf("android.permission.BLUETOOTH_CONNECT"), safe))
        assertEquals(BridgeSoftwareStatus.CapabilityMismatch, BridgeSoftwareRuntime.evaluate(true, false,
            safe, setOf("android.hardware.usb.host")))
        assertEquals(BridgeSoftwareStatus.Available, BridgeSoftwareRuntime.evaluate(true, false,
            setOf("android.permission.INTERNET"), safe))
    }

    @Test fun originalRewardReducerPublishesOnceAndDoesNotTouchExistingTimer() {
        val rows = SettlementRows(original)
        val writer = BridgeSoftwareSettlementWriter(rows, { now }, { day })
        val command = request()
        var checks = 0
        assertEquals(BridgeDraftStatus.Denied, writer.complete(command, original) { ++checks == 1 }.status)
        assertEquals(12, rows.state.betaTokens)
        val result = writer.complete(command, original) { true }
        assertEquals(5, result.receipt?.earnedPoints)
        val published = result.settlement!!.publish(original)
        assertEquals("2026-01-01", published.tasks.single().rewardClaimedDay)
        assertEquals(17, published.betaTokens)
        assertTrue(published.tasks.single().completed)
        assertEquals(44L, published.lockedUntilMillis)
        assertEquals(5, published.history.single().pointsDelta)
        assertEquals(1L, published.bridgeSettlementEpoch)
        assertSame(published, result.settlement.publish(published))
        assertNull(writer.complete(command, published) { true }.settlement)
        assertEquals(1, rows.receipts.size)

        // Clearing a checkbox/reward day in another app screen does not remove the unique Bridge claim for today.
        val unchecked = published.copy(tasks = listOf(task))
        rows.state = unchecked
        val different = command.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID())
        val duplicate = writer.complete(different, unchecked) { true }
        assertEquals(BridgeDraftStatus.Unavailable, duplicate.status)
        assertEquals(17, rows.state.betaTokens)
        val tomorrow = BridgeSoftwareSettlementWriter(rows, { now.plusSeconds(61) }, { day })
        val next = different.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID())
        assertEquals(5, tomorrow.complete(next, unchecked) { true }.receipt?.earnedPoints)
        assertEquals(22, rows.state.betaTokens)
    }

    @Test fun outboxFailureRollsBackRewardAndExplicitDeclineDoesNotComplete() {
        val rows = SettlementRows(original)
        val writer = BridgeSoftwareSettlementWriter(rows, { now }, { day })
        val command = request()
        rows.failReceipt = true
        assertThrows(IllegalStateException::class.java) { writer.complete(command, original) { true } }
        assertEquals(original, rows.state)
        assertTrue(rows.receipts.isEmpty())
        rows.failReceipt = false
        val declined = writer.complete(command.copy(decline = true, selectedTask = null), original) { true }
        assertEquals("rejected", declined.receipt?.outcome)
        assertEquals(BridgeDraftStatus.Declined, writer.complete(command, original) { true }.status)
        assertEquals(12, rows.state.betaTokens)
        assertFalse(task.copy(title = "学习并检查实体锁具").isOrdinarySoftwareRewardCandidate())
        assertFalse(task.copy(id = BridgeDraftPrefix + "fixture").isOrdinarySoftwareRewardCandidate())
        assertFalse(task.copy(validationStatus = MissionValidationStatus.Draft).isOrdinarySoftwareRewardCandidate())
    }

    @Test fun nativeTaskPageSaveMayAdvanceOnlyTheDurableRevisionBeforeReward() {
        val durable = original.copy(tasks = listOf(task.copy(bridgeRevision = 2)))
        val rows = SettlementRows(durable)
        val writer = BridgeSoftwareSettlementWriter(rows, { now }, { day })
        val changedContent = original.copy(tasks = listOf(task.copy(title = "阅读英文课文")))
        assertEquals(BridgeDraftStatus.Unavailable, writer.complete(request(), changedContent) { true }.status)
        assertEquals(12, rows.state.betaTokens)
        val accepted = writer.complete(request(), original) { true }
        assertEquals(5, accepted.receipt?.earnedPoints)
        assertEquals(3, accepted.settlement?.task?.bridgeRevision)
        assertTrue(accepted.settlement?.publish(original)?.tasks?.single()?.completed == true)
    }

    @Test fun existingNativeDifficultySetsRewardAndRejectsMismatchedAmount() {
        val medium = task.copy(difficulty = MissionDifficulty.Medium, rewardTokens = 7)
        assertFalse(medium.copy(rewardTokens = 20).isOrdinarySoftwareRewardCandidate())
        val state = original.copy(tasks = listOf(medium))
        val rows = SettlementRows(state)
        val result = BridgeSoftwareSettlementWriter(rows, { now }, { day }).complete(request(), state) { true }
        assertEquals(7, result.receipt?.earnedPoints)
        assertEquals(19, rows.state.betaTokens)
        assertEquals(7, rows.state.history.single().pointsDelta)
    }

    @Test fun targetedCompletionChecksRevisionAndSharesTotalsOnlyByExplicitApproval() {
        val rows = SettlementRows(original)
        val writer = BridgeSoftwareSettlementWriter(rows, { now }, { day })
        val command = request()
        val ref = task.bridgeTaskReference(command.sandbox!!.device)
        val wrong = command.copy(completionTarget = BridgeTaskCompletionTarget(ref, 1))
        assertEquals(BridgeDraftStatus.Stale, writer.complete(wrong, original) { true }.status)
        val targeted = wrong.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID(),
            completionTarget = BridgeTaskCompletionTarget(ref, 0), shareCompletionBalances = true)
        val result = writer.complete(targeted, original) { true }.receipt!!
        val report = org.json.JSONObject(result.taskReportJson!!)
        assertEquals(12, report.getInt("before_balance"))
        assertEquals(17, report.getInt("after_balance"))
        assertEquals(targeted.operationId.toString(), report.getString("ledger_id"))
        assertEquals(ref, report.getString("task_ref"))
        assertEquals(1, report.getInt("revision"))
        assertEquals(BridgeSoftwareStateKind.Points.wire, result.stateReportType)
        assertEquals(result, writer.complete(targeted.copy(shareCompletionBalances = false), rows.state) { true }.receipt)

        val separateRows = SettlementRows(original)
        val sparse = BridgeSoftwareSettlementWriter(separateRows, { now }, { day })
            .complete(targeted.copy(shareCompletionBalances = false), original) { true }.receipt!!
        assertFalse(org.json.JSONObject(sparse.taskReportJson!!).has("before_balance"))
        assertNull(sparse.stateReportType)
    }

    @Test fun provenanceRejectsNonSoftwareOpenButPermitsUnmodifiedDatabase() {
        com.roulete.chastity.requireCompatibleSoftwareDatabase(false, 0)
        assertThrows(com.roulete.chastity.SoftwareDatabaseRequired::class.java) {
            com.roulete.chastity.requireCompatibleSoftwareDatabase(false, 1)
        }
        com.roulete.chastity.requireCompatibleSoftwareDatabase(true, 1)
    }

    @Test fun directPointWriteUsesVersionAndReasonAndIsAtomicWithReceipt() {
        val rows = SettlementRows(original)
        val writer = BridgeSoftwarePointsWriter(rows) { now }
        val command = request().copy(softwareCompletion = false, selectedTask = null,
            pointsChange = BridgeSoftwarePointsChange(-5, 0, "更正合成学习记录"))
        rows.failReceipt = true
        assertThrows(IllegalStateException::class.java) { writer.adjust(command, original) { true } }
        assertEquals(original, rows.state)
        assertEquals(0L, rows.revision)
        rows.failReceipt = false

        val result = writer.adjust(command, original) { true }
        assertEquals(-5, result.receipt?.pointsDelta)
        assertEquals(1L, result.receipt?.balanceVersion)
        val published = result.settlement!!.publish(original)
        assertEquals(7, published.betaTokens)
        assertEquals(44L, published.lockedUntilMillis)
        assertEquals(listOf(task), published.tasks)
        assertEquals("更正合成学习记录", published.history.single().detail)
        val ledger = com.roulete.chastity.tokenTransactionsFromHistory(published.history).single()
        assertEquals(-5, ledger.delta)
        assertTrue(ledger.label.contains("更正合成学习记录"))
        assertNull(writer.adjust(command, published) { true }.settlement)

        val second = command.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID())
        assertEquals(BridgeDraftStatus.Stale, writer.adjust(second, published) { true }.status)
        assertEquals(BridgeDraftStatus.Conflict, writer.adjust(command.copy(pointsChange = command.pointsChange!!.copy(delta = 4)), published) { true }.status)
        val withNoBalance = published.copy(betaTokens = 0)
        rows.state = withNoBalance
        val insufficient = second.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID(),
            pointsChange = command.pointsChange!!.copy(expectedVersion = 1))
        assertEquals("points_out_of_range", writer.adjust(insufficient, withNoBalance) { true }.receipt?.reason)
        val positive = insufficient.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID(),
            pointsChange = insufficient.pointsChange!!.copy(delta = 3))
        assertEquals(3, writer.adjust(positive, withNoBalance) { true }.settlement?.balance)
    }

    @Test fun automaticDailyBeforeFirstForegroundResetUsesRealCycleAndSurvivesOpeningApp() {
        val rows = SettlementRows(original.copy(lastResetDay="2026-01-01"))
        val base = request()
        val device = base.sandbox!!.device
        var time = now
        fun next(revision:Int) = base.copy(issuedAt=time.minusSeconds(1),operationId=UUID.randomUUID(),
            idempotencyKey=UUID.randomUUID(),completionTarget=BridgeTaskCompletionTarget(task.bridgeTaskReference(device),revision),
            ticket=BusinessTicket("$device:pair","auto",true))
        val writer = BridgeSoftwareSettlementWriter(rows,{time},{day})
        assertEquals(5,writer.complete(next(0),rows.state){true}.receipt?.earnedPoints)
        val yesterday = next(1)
        val stillSaved = rows.state.tasks.single()
        val projected = rows.state.tasks.ordinaryForDay("2026-01-01","2026-01-02").single()
        assertFalse(projected.completed)
        assertEquals(1,projected.bridgeRevision)
        assertTrue(stillSaved.completed)
        time = now.plusSeconds(120)
        assertEquals("cycle_changed",writer.complete(yesterday,rows.state){true}.receipt?.reason)
        assertEquals(5,writer.complete(next(1),rows.state){true}.receipt?.earnedPoints)
        assertEquals("already_completed",writer.complete(next(2),rows.state){true}.receipt?.reason)
        val refreshed = rows.state.withDailyReset(false,"2026-01-02")
        assertEquals(22,refreshed.betaTokens)
        val updated = refreshed.tasks.single { it.id == task.id }
        assertTrue(updated.completed)
        assertEquals("2026-01-02",updated.rewardClaimedDay)
        assertEquals(2,updated.bridgeRevision)
        assertEquals(2,rows.receipts.count { it.earnedPoints == 5 })
    }

    @Test fun batchMixedRollbackReplayAndNextDay() {
        val other = task.copy(id = "daily-two", missionSource = com.roulete.chastity.MissionSource.Daily)
        val source = original.copy(tasks = listOf(task.copy(bridgeSchedule = "once"), other))
        val command = request().copy(selectedTask = null)
        val device = command.sandbox!!.device
        val targets = source.tasks.map { BridgeTaskCompletionTarget(it.bridgeTaskReference(device), 0) }
        val batch = command.copy(batch = targets + BridgeTaskCompletionTarget("a".repeat(64), 0))
        assertFalse(batch.copy(batch = targets + targets).validPayload())
        val rows = SettlementRows(source)
        val writer = BridgeBatch(rows, { now }, { day })
        rows.failParent = true
        assertThrows(IllegalStateException::class.java) { writer.complete(batch, source) { true } }
        assertEquals(source, rows.state)
        assertTrue(rows.receipts.isEmpty())
        rows.failParent = false
        val saved = writer.complete(batch, source) { true }
        assertEquals(2, saved.settlements.size)
        assertEquals("Partial", saved.callStatus())
        assertEquals(22, rows.state.betaTokens)
        assertTrue(saved.receipt!!.taskReportJson!!.contains("task_unavailable"))
        assertEquals(1, rows.receipts.count { it.deliveredAt == null })
        assertEquals(saved.receipt, writer.complete(batch, rows.state) { true }.receipt)
        fun retry() = batch.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID(),
            batch = targets.map { it.copy(expectedRevision = 1) })
        rows.state = rows.state.copy(tasks = rows.state.tasks.map { it.copy(completed = false) })
        assertTrue(writer.complete(retry(), rows.state) { true }.settlements.isEmpty())
        assertEquals(1, BridgeBatch(rows, { now.plusSeconds(61) }, { day }).complete(retry(), rows.state) { true }.settlements.size)
        assertEquals(27, rows.state.betaTokens)
    }

    @Test fun lifeBatchHonorsReviewAndLocalOnlyExclusionsAcrossCycles() {
        val once = task.copy(id="once",title="洗碗",bridgeCategory="life",bridgeSchedule="once")
        val daily = task.copy(id="daily",title="整理房间",missionSource=com.roulete.chastity.MissionSource.Daily)
        val hidden = daily.copy(id="private",bridgeCategory="life",bridgeAcceptance="私聊")
        val draft = daily.copy(id="draft",validationStatus=MissionValidationStatus.Draft)
        val rows = SettlementRows(original.copy(tasks=listOf(once,daily,hidden,draft)))
        val base = request().copy(selectedTask=null)
        val device = base.sandbox!!.device
        fun command() = base.copy(operationId=UUID.randomUUID(),idempotencyKey=UUID.randomUUID(),
            batch=rows.state.tasks.map { BridgeTaskCompletionTarget(it.bridgeTaskReference(device),it.bridgeRevision) })
        val writer = BridgeBatch(rows,{ now },{ day })
        val batch = command()
        val result = writer.complete(batch,rows.state) { true }
        assertEquals(2,result.settlements.size)
        assertEquals(22,rows.state.betaTokens)
        assertFalse(result.receipt!!.taskReportJson!!.contains("私聊"))
        assertEquals(result.receipt,writer.complete(batch,rows.state) { true }.receipt)
        rows.state = rows.state.copy(tasks=rows.state.tasks.map { it.copy(completed=false) })
        assertTrue(writer.complete(command(),rows.state) { true }.settlements.isEmpty())
        assertEquals(1,BridgeBatch(rows,{ now.plusSeconds(61) },{ day }).complete(command(),rows.state) { true }.settlements.size)
        assertEquals(27,rows.state.betaTokens)
    }

    private class SettlementRows(var state: AppState) : BridgeSoftwareSettlementRows {
        val receipts = mutableListOf<BridgeDraftReceipt>()
        var failReceipt = false
        var failParent = false
        var revision = 0L
        override fun <T> transaction(block: () -> T): T {
            val before = state
            val size = receipts.size
            val previousRevision = revision
            return try {
                block()
            } catch (failure: Exception) {
                state = before
                revision = previousRevision
                while (receipts.size > size) receipts.removeAt(receipts.lastIndex)
                throw failure
            }
        }
        override fun meta() = state.toMetaEntity().copy(bridgeBalanceRevision = revision)
        override fun task(id: String) = state.tasks.singleOrNull { it.id == id }
        override fun receipts(operation: String, key: String) = receipts.filter {
            it.operationId == operation || it.idempotencyKey == key
        }
        override fun alreadyEarned(claim: String) = receipts.any { it.completionClaim == claim }
        override fun insertReceipt(receipt: BridgeDraftReceipt) {
            check(!failReceipt && (!failParent || receipt.deliveredAt != null))
            receipts += receipt
        }
        override fun settle(selected: DailyTask, day: String, before: com.roulete.chastity.AppMetaEntity, projection: BridgeSoftwareSettlement) {
            assertEquals(selected.id, projection.task?.id)
            assertEquals(day, projection.task?.rewardClaimedDay)
            assertEquals(before.betaTokens + selected.rewardTokens, projection.balance)
            adjustBalance(before, projection)
        }
        override fun adjustBalance(before: com.roulete.chastity.AppMetaEntity, projection: BridgeSoftwareSettlement) {
            check(before.bridgeBalanceRevision == revision)
            state = projection.publish(state)
            revision++
        }
    }
}
