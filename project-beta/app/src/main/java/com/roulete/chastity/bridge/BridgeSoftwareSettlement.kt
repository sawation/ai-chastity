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
import com.roulete.chastity.withDailyReset
import com.roulete.chastity.tokenTransactionsFromHistory
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.UUID
import org.json.JSONObject

internal val ordinaryActivity = Regex("备考|背词|做题|刷题|练习|自习|听写|听读|跟读|背诵|汉字|文法|N[1-5]|JLPT|健身|跑步机|俯卧撑|深蹲|平板支撑|跳绳|游泳|骑行|仰卧起坐|学习|复习|单词|词汇|课文|课程|阅读|读书|写作|作业|语法|听力|日语|英语|数学|运动|锻炼|慢跑|跑步|散步|拉伸|步行|瑜伽|cycling|reading|study|exercise|walking", RegexOption.IGNORE_CASE)
internal val excludedActivity = Regex("实体|身体|硬件|穿戴|佩戴|取下|物理|蓝牙|证明|拍照|验收|限制|监督|胁迫|电击|钥匙|安全退出|私聊|隐私|私照|角色扮演|琉璃子|惩戒|口令|身份证|住址|手机号|邮箱|@|[0-9]{8,}")

internal fun DailyTask.isOrdinarySoftwareRewardCandidate(): Boolean =
    isOriginalSoftwareTask() && !completed && !bridgeArchived &&
        validationStatus == MissionValidationStatus.Validated && difficulty?.tokens == rewardTokens &&
        bridgeRevision < Int.MAX_VALUE && (bridgeSchedule != "once" || rewardClaimedDay == null)

// Before the first foreground resume, use the same day projection for reads,
// confirmation previews and settlement. Never introduce a task missing from Room.
internal fun List<DailyTask>.ordinaryForDay(lastResetDay: String?, day: String): List<DailyTask> {
    val eligible = filter { it.isOriginalSoftwareTask() }
    if (lastResetDay == null || lastResetDay >= day) return eligible
    val reset = AppState(tasks = eligible, lastResetDay = lastResetDay)
        .withDailyReset(legacyTimerEffects = false, today = day).tasks.associateBy { it.id }
    return eligible.mapNotNull { old ->
        val current = reset[old.id] ?: return@mapNotNull null
        if (!current.isOriginalSoftwareTask()) return@mapNotNull null
        current.copy(bridgeRevision = old.bridgeRevision)
    }
}

internal data class BridgeTaskCompletionTarget(val reference: String, val expectedRevision: Int) {
    fun valid() = reference.matches(Regex("[a-f0-9]{64}")) && expectedRevision in 0 until Int.MAX_VALUE

    fun matches(task: DailyTask, device: UUID) = task.bridgeTaskReference(device) == reference &&
        task.bridgeRevision == expectedRevision
}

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
    override fun pointReceipts(device: UUID, cursor: UUID?) = dao.getSoftwarePointReceipts(device.toString(), cursor?.toString())
    override fun originalCustomTasks() = dao.getOriginalCustomMissions().map { it.toDailyTask() }
    override fun changeOriginalTask(before: AppMetaEntity, projection: BridgeSoftwareTaskProjection, new: Boolean) {
        check(dao.advanceSoftwareTaskEpoch(before.bridgeSettlementEpoch) == 1)
        val entity = projection.task.toEntity()
        if (new) dao.insertBridgeDraft(entity) else check(dao.writeOriginalCustomMission(entity) == 1)
    }
    override fun changeTimer(before: AppMetaEntity, change: BridgeSoftwareTimerProjection) {
        check(dao.writeSoftwareTimer(before.lockedUntilMillis, change.endMillis, before.bridgeTimerRevision,
            before.bridgeSettlementEpoch, before.bridgeTimerOwned, change.usedSeconds, change.startedAtMillis) == 1)
    }
    override fun settle(selected: DailyTask, day: String, before: AppMetaEntity, projection: BridgeSoftwareSettlement) {
        // The native reset normally runs on RESUMED. Only reopen the selected ordinary
        // daily row when the native software reset already made it eligible for this day.
        if (selected.completed) {
            check(selected.bridgeSchedule != "once" && selected.rewardClaimedDay != day && before.lastResetDay < day)
            check(dao.writeOriginalCustomMission(selected.copy(completed = false, rewardClaimedDay = null).toEntity()) == 1)
        }
        check(dao.completeSoftwareMission(selected.id, selected.title, day, selected.rewardTokens, checkNotNull(selected.difficulty).name, selected.bridgeRevision) == 1)
        adjustBalance(before, projection)
    }
    override fun adjustBalance(before: AppMetaEntity, projection: BridgeSoftwareSettlement) {
        check(dao.settleSoftwareMission(before.betaTokens, projection.balance, before.bridgeSettlementEpoch, before.bridgeBalanceRevision) == 1)
        dao.insertHistory(listOf(projection.entry.toEntity()))
        dao.insertTokenTransactions(tokenTransactionsFromHistory(listOf(projection.entry)))
    }
}

/** A request can name an already disclosed task revision. An explicit target still requires a valid grant or foreground confirmation. */
internal class BridgeSoftwareSettlementWriter(
    private val rows: BridgeSoftwareSettlementRows,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    fun complete(request: BridgeDraftRequest, state: AppState, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        if (!request.softwareCompletion || request.batch.isNotEmpty() || !request.validPayload()) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val pairedDevice = checkNotNull(request.sandbox).device
        val device = pairedDevice.toString()
        val operation = request.operationId.toString()
        val key = request.idempotencyKey.toString()
        val target = request.completionTarget
        val fingerprint = hash("complete_ordinary_task:$device:${request.issuedAt}:${request.expiresAt}" +
            (target?.let { ":${it.reference}:${it.expectedRevision}" } ?: ""))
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
        val reward = selected?.rewardTokens ?: 0
        val claim = selected?.let { hash("ordinary-reward:${if (it.bridgeSchedule == "once") "once" else day}:${it.id}") }
        val visible = selected?.takeIf { it.isOriginalSoftwareTask() &&
            (target == null || it.bridgeTaskReference(pairedDevice) == target.reference) }
        val daily = visible != null && visible.bridgeSchedule != "once" && request.ticket != null
        val candidate = if (daily) listOf(visible).ordinaryForDay(before?.lastResetDay, day).singleOrNull() else visible
        val reason = when {
            now >= request.expiresAt -> "expired"
            request.decline -> "declined_on_device"
            visible == null || visible.bridgeArchived -> "task_unavailable"
            target != null && !target.matches(visible, pairedDevice) -> "stale_revision"
            !matchesDisplayedTask -> if (target == null) "task_unavailable" else "stale_revision"
            daily && (before == null || before.lastResetDay > day ||
                request.issuedAt.atZone(zone()).toLocalDate().toString() != day) -> "cycle_changed"
            visible.rewardClaimedDay == day || (claim != null && rows.alreadyEarned(claim)) ||
                candidate?.completed == true || (visible.bridgeSchedule == "once" && visible.rewardClaimedDay != null) ->
                if (target == null) "task_unavailable" else "already_completed"
            candidate == null || candidate.validationStatus != MissionValidationStatus.Validated ||
                visible.validationStatus != MissionValidationStatus.Validated ->
                if (target == null) "task_unavailable" else "review_required"
            !candidate.isOrdinarySoftwareRewardCandidate() || candidate.rewardTokens != reward ||
                candidate.difficulty != visible.difficulty -> if (target == null) "task_unavailable" else "reward_invalid"
            before == null || before.strictMode || before.proofCheckJson != null || before.betaTokens != state.betaTokens ||
                before.bridgeSettlementEpoch != state.bridgeSettlementEpoch || before.betaTokens !in 0..Int.MAX_VALUE - reward -> "stale_revision"
            else -> null
        }
        var projection: BridgeSoftwareSettlement? = null
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        if (reason == null) {
            val task = checkNotNull(candidate).copy(bridgeRevision = checkNotNull(selected).bridgeRevision)
            val meta = checkNotNull(before)
            val current = AppState(tasks = listOf(task), betaTokens = meta.betaTokens)
            val changed = current.toggleTask(task, true, day) { now.toEpochMilli() }
            check(changed.betaTokens - current.betaTokens == reward)
            projection = BridgeSoftwareSettlement(changed.tasks.single().copy(bridgeRevision = task.bridgeRevision + 1), changed.betaTokens,
                changed.history.single().copy(id = operation, pointsDelta = reward), meta.bridgeSettlementEpoch + 1)
            rows.settle(selected, day, meta, projection)
        }
        val outcome = when (reason) {
            null -> "applied"
            "declined_on_device" -> "rejected"
            else -> "failed"
        }
        val report = target?.takeUnless { reason == "expired" || reason == "declined_on_device" }?.let {
            JSONObject().put("task_ref", it.reference).put("completed", projection != null)
                .put("revision", projection?.task?.bridgeRevision ?: visible?.bridgeRevision ?: JSONObject.NULL)
                .put("earned_points", if (projection != null) reward else 0)
                .apply {
                    if (projection != null) {
                        put("ledger_id", operation)
                        if (request.shareCompletionBalances) {
                            put("before_balance", checkNotNull(before).betaTokens)
                            put("after_balance", projection.balance)
                        }
                    } else put("reason", reason)
                }.toString()
        }
        val receipt = BridgeDraftReceipt(operation, key, "", selected?.id.orEmpty(), request.issuedAt.toString(),
            request.expiresAt.toString(), now.toEpochMilli(), sandboxDevice = device, requestDigest = fingerprint,
            outcome = outcome, reason = reason, completionClaim = claim.takeIf { projection != null },
            earnedPoints = reward.takeIf { projection != null },
            balanceBefore = before?.betaTokens?.takeIf { projection != null }, balanceAfter = projection?.balance, softwareEntryReason = "普通任务完成".takeIf { projection != null },
            taskReportJson = report, stateReportType = BridgeSoftwareStateKind.Points.wire.takeIf {
                projection != null && report != null && request.shareCompletionBalances
            })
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
