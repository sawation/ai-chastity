package com.roulete.chastity.bridge

import com.roulete.chastity.AppMetaEntity
import com.roulete.chastity.AppState
import com.roulete.chastity.BetalockerDatabase
import com.roulete.chastity.DailyTask
import com.roulete.chastity.HistoryEntry
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionSource
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.toDailyTask
import com.roulete.chastity.toEntity
import com.roulete.chastity.toggleTask
import com.roulete.chastity.tokenTransactionsFromHistory
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.UUID

internal val ordinaryActivity = Regex("学习|复习|单词|词汇|课文|课程|阅读|读书|写作|作业|语法|听力|日语|英语|数学|运动|锻炼|慢跑|跑步|散步|拉伸|步行|瑜伽|cycling|reading|study|exercise|walking", RegexOption.IGNORE_CASE)
internal val excludedActivity = Regex("实体|身体|硬件|穿戴|佩戴|取下|物理|蓝牙|证明|拍照|验收|限制|监督|胁迫|电击|钥匙|安全退出")

internal fun DailyTask.isOrdinarySoftwareRewardCandidate(): Boolean =
    !isBridgeDraft && !completed && !bridgeArchived && missionSource in setOf(MissionSource.Custom, MissionSource.Template) &&
        validationStatus == MissionValidationStatus.Validated && difficulty == MissionDifficulty.Easy && rewardTokens == 5 &&
        safeDraftText(title, 1, 80) && ordinaryActivity.containsMatchIn(title) && !excludedActivity.containsMatchIn(title)

internal data class BridgeSoftwareSettlement(val task: DailyTask?, val balance: Int, val entry: HistoryEntry, val epoch: Long) {
    fun publish(state: AppState): AppState = if (epoch <= state.bridgeSettlementEpoch) state else state.copy(
        tasks = task?.let { updated -> state.tasks.map { if (it.id == updated.id) updated else it } } ?: state.tasks,
        betaTokens = balance, history = listOf(entry) + state.history.filterNot { it.id == entry.id },
        bridgeSettlementEpoch = epoch,
    )
}

internal interface BridgeSoftwareSettlementRows {
    fun <T> transaction(block: () -> T): T
    fun meta(): AppMetaEntity?
    fun task(id: String): DailyTask?
    fun receipts(operation: String, key: String): List<BridgeDraftReceipt>
    fun alreadyEarned(claim: String): Boolean
    fun insertReceipt(receipt: BridgeDraftReceipt)
    fun settle(selected: DailyTask, day: String, before: AppMetaEntity, projection: BridgeSoftwareSettlement)
    fun adjustBalance(before: AppMetaEntity, projection: BridgeSoftwareSettlement)
}

internal class RoomBridgeSoftwareSettlementRows(private val database: BetalockerDatabase) : BridgeSoftwareSettlementRows, BridgeSoftwareTimerRows, BridgeSoftwareTaskRows, BridgeSoftwareStateRows {
    private val dao = database.dao()
    override fun <T> transaction(block: () -> T) = database.runInTransaction(Callable(block))
    override fun meta() = dao.getMeta()
    override fun task(id: String) = dao.getMission(id)?.toDailyTask()
    override fun receipts(operation: String, key: String) = dao.bridgeDraftReceipts(operation, key)
    override fun alreadyEarned(claim: String) = dao.hasSoftwareMissionClaim(claim)
    override fun insertReceipt(receipt: BridgeDraftReceipt) = dao.insertBridgeDraftReceipt(receipt)
    override fun pointReceipts(device: UUID) = dao.getSoftwarePointReceipts(device.toString())
    override fun originalCustomTasks() = dao.getOriginalCustomMissions().map { it.toDailyTask() }
    override fun changeOriginalTask(before: AppMetaEntity, projection: BridgeSoftwareTaskProjection, new: Boolean) {
        check(dao.advanceSoftwareTaskEpoch(before.bridgeSettlementEpoch) == 1)
        val entity = projection.task.toEntity()
        if (new) dao.insertBridgeDraft(entity) else check(dao.writeOriginalCustomMission(entity) == 1)
    }
    override fun changeTimer(before: AppMetaEntity, change: BridgeSoftwareTimerProjection) {
        check(dao.writeSoftwareTimer(before.lockedUntilMillis, change.endMillis, before.bridgeTimerRevision,
            before.bridgeSettlementEpoch, before.bridgeTimerOwned, change.positiveSeconds, change.startedAtMillis) == 1)
    }
    override fun settle(selected: DailyTask, day: String, before: AppMetaEntity, projection: BridgeSoftwareSettlement) {
        check(dao.completeSoftwareMission(selected.id, selected.title, day) == 1)
        adjustBalance(before, projection)
    }
    override fun adjustBalance(before: AppMetaEntity, projection: BridgeSoftwareSettlement) {
        check(dao.settleSoftwareMission(before.betaTokens, projection.balance, before.bridgeSettlementEpoch, before.bridgeBalanceRevision) == 1)
        dao.insertHistory(listOf(projection.entry.toEntity()))
        dao.insertTokenTransactions(tokenTransactionsFromHistory(listOf(projection.entry)))
    }
}

/** A remote request can ask for local completion. It cannot choose a record or supply an amount. */
internal class BridgeSoftwareSettlementWriter(
    private val rows: BridgeSoftwareSettlementRows,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    fun complete(request: BridgeDraftRequest, state: AppState, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        if (!request.softwareCompletion || !request.validPayload()) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val device = checkNotNull(request.sandbox).device.toString()
        val operation = request.operationId.toString()
        val key = request.idempotencyKey.toString()
        val fingerprint = hash("complete_ordinary_task:$device:${request.issuedAt}:${request.expiresAt}")
        val earlier = rows.receipts(operation, key)
        if (earlier.isNotEmpty()) {
            val original = earlier.singleOrNull() ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            if (original.operationId != operation || original.idempotencyKey != key || original.sandboxDevice != device ||
                original.requestDigest != fingerprint) return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            return@transaction BridgeDraftResult(statusForReason(original.reason), original)
        }
        val now = clock()
        if (now < request.issuedAt) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val day = now.atZone(zone()).toLocalDate().toString()
        val selected = request.selectedTask?.let(rows::task)
        val displayed = selected?.let { row -> state.tasks.singleOrNull { it.id == row.id } }
        // AppStore can advance the durable revision while persisting a native task-page edit.
        val matchesDisplayedTask = displayed != null && selected?.copy(bridgeRevision = displayed.bridgeRevision) == displayed
        val before = rows.meta()
        val claim = selected?.let { hash("ordinary-reward:$day:${it.id}") }
        val reason = when {
            now >= request.expiresAt -> "expired"
            request.decline -> "declined_on_device"
            selected == null || !matchesDisplayedTask || !selected.isOrdinarySoftwareRewardCandidate() ||
                selected.rewardClaimedDay == day || (claim != null && rows.alreadyEarned(claim)) -> "task_unavailable"
            before == null || before.strictMode || before.proofCheckJson != null || before.betaTokens != state.betaTokens ||
                before.bridgeSettlementEpoch != state.bridgeSettlementEpoch || before.betaTokens !in 0..Int.MAX_VALUE - 5 -> "stale_revision"
            else -> null
        }
        var projection: BridgeSoftwareSettlement? = null
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        if (reason == null) {
            val task = checkNotNull(selected)
            val meta = checkNotNull(before)
            val current = AppState(tasks = listOf(task), betaTokens = meta.betaTokens)
            val changed = current.toggleTask(task, true, day) { now.toEpochMilli() }
            check(changed.betaTokens - current.betaTokens == 5)
            projection = BridgeSoftwareSettlement(changed.tasks.single(), changed.betaTokens,
                changed.history.single().copy(id = operation, pointsDelta = 5), meta.bridgeSettlementEpoch + 1)
            rows.settle(task, day, meta, projection)
        }
        val outcome = when (reason) {
            null -> "applied"
            "declined_on_device" -> "rejected"
            else -> "failed"
        }
        val receipt = BridgeDraftReceipt(operation, key, "", selected?.id.orEmpty(), request.issuedAt.toString(),
            request.expiresAt.toString(), now.toEpochMilli(), sandboxDevice = device, requestDigest = fingerprint,
            outcome = outcome, reason = reason, completionClaim = claim.takeIf { projection != null },
            earnedPoints = 5.takeIf { projection != null },
            balanceBefore = before?.betaTokens?.takeIf { projection != null }, balanceAfter = projection?.balance, softwareEntryReason = "普通任务完成".takeIf { projection != null })
        rows.insertReceipt(receipt)
        BridgeDraftResult(statusForReason(reason), receipt, settlement = projection)
    }

    private fun statusForReason(reason: String?): BridgeDraftStatus = when (reason) {
        null -> BridgeDraftStatus.Saved
        "expired" -> BridgeDraftStatus.Expired
        "declined_on_device" -> BridgeDraftStatus.Declined
        "stale_revision" -> BridgeDraftStatus.Stale
        else -> BridgeDraftStatus.Unavailable
    }

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
