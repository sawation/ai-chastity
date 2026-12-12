package com.roulete.chastity.bridge

import com.roulete.chastity.AppMetaEntity
import com.roulete.chastity.AppState
import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionSource
import com.roulete.chastity.MissionValidationStatus
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class BridgeOrdinaryTaskAction(val wire: String) {
    ListTasks("list"), Get("get"), Create("create"), Update("update"), Review("review"), Archive("archive");

    val readsText: Boolean get() = this == ListTasks || this == Get
    val targetsExisting: Boolean get() = this != ListTasks && this != Create
    val editsContent: Boolean get() = this == Create || this == Update
}

internal data class BridgeSoftwareTaskContent(
    val title: String, val details: String, val category: String, val schedule: String, val dueAt: Instant?,
    val acceptance: String? = null,
)

internal data class BridgeSoftwareTaskChange(
    val action: BridgeOrdinaryTaskAction,
    val reference: String?,
    val expectedRevision: Int?,
    val content: BridgeSoftwareTaskContent?,
    val completedFilter: Boolean? = null,
    val scheduleFilter: String? = null,
    val afterTaskRef: String? = null,
    val difficulty: MissionDifficulty? = null,
) {
    fun valid(issuedAt: Instant): Boolean {
        if (action != BridgeOrdinaryTaskAction.ListTasks && (completedFilter != null || scheduleFilter != null || afterTaskRef != null)) return false
        if (afterTaskRef?.matches(Regex("[0-9a-f]{64}")) == false) return false
        if (difficulty != null && action != BridgeOrdinaryTaskAction.Review && !action.editsContent) return false
        if (scheduleFilter != null && scheduleFilter !in setOf("once", "daily")) return false
        if (action.targetsExisting != (reference != null) || reference?.matches(Regex("[0-9a-f]{64}")) == false) return false
        val versionRequired = !action.readsText && action.targetsExisting
        if (versionRequired != (expectedRevision != null) || expectedRevision?.let { it !in 0 until Int.MAX_VALUE } == true) return false
        if (action.editsContent != (content != null)) return false
        val supplied = content ?: return true
        return ordinaryTaskTitle(supplied.title) && safeDraftText(supplied.details, 0, 480) &&
            !excludedActivity.containsMatchIn(supplied.details) &&
            supplied.acceptance?.let { safeDraftText(it, 1, 320) && !excludedActivity.containsMatchIn(it) } != false &&
            supplied.category in setOf("study", "exercise") &&
            supplied.schedule in setOf("once", "daily") &&
            supplied.dueAt?.let { it >= issuedAt && it <= issuedAt.plusSeconds(366L * 86_400L) } != false
    }
}

private fun ordinaryTaskTitle(title: String) = safeDraftText(title, 1, 80) &&
    ordinaryActivity.containsMatchIn(title) && !excludedActivity.containsMatchIn(title)

internal fun DailyTask.isOriginalSoftwareTask(): Boolean =
    (ordinaryActivity.containsMatchIn(title) || bridgeCategory in setOf("study", "exercise")) && canClassifyOrdinaryTask()

internal fun DailyTask.canClassifyOrdinaryTask(): Boolean =
    !isBridgeDraft && missionSource in setOf(MissionSource.Custom, MissionSource.Template, MissionSource.Daily) &&
        id !in setOf("daily_health_check", "daily_lock_secure", "daily_hygiene", "daily_reflection") &&
        safeDraftText(title, 1, 80) && !excludedActivity.containsMatchIn(title) && rewardTokens in 0..20 && bridgeRevision >= 0 &&
        bridgeSchedule in setOf(null, "daily", "once") && bridgeCategory in setOf(null, "study", "exercise") &&
        listOfNotNull(bridgeDetails, bridgeAcceptance).all { safeDraftText(it, 0, 480) && !excludedActivity.containsMatchIn(it) }

internal fun DailyTask.ordinaryTaskSchedule(): String = if (bridgeSchedule == "once") "once" else "daily"

internal fun DailyTask.bridgeTaskReference(device: UUID) = digestTaskFields(device.toString(), id)

internal fun softwareTaskReadStamp(tasks: List<DailyTask>, device: UUID): String =
    digestTaskFields(*tasks.flatMap {
        listOf(it.bridgeTaskReference(device), it.title, it.bridgeRevision.toString(), it.completed.toString(),
            it.bridgeArchived.toString(), it.validationStatus.name, it.rewardTokens.toString(),
            it.missionSource.name, it.bridgeCategory, it.bridgeSchedule, it.bridgeDueAt, it.bridgeDetails, it.bridgeAcceptance, it.difficulty?.name)
    }.toTypedArray())

internal fun softwareTaskReadPreview(tasks: List<DailyTask>, change: BridgeSoftwareTaskChange, device: UUID): List<DailyTask> =
    softwareTaskReadPage(tasks, change, device).take(12)

private fun softwareTaskReadPage(tasks: List<DailyTask>, change: BridgeSoftwareTaskChange, device: UUID): List<DailyTask> =
    tasks.filter { it.isOriginalSoftwareTask() &&
        (change.afterTaskRef == null || it.bridgeTaskReference(device) > change.afterTaskRef) &&
        (change.reference == null || it.bridgeTaskReference(device) == change.reference) &&
        (change.completedFilter == null || it.completed == change.completedFilter) &&
        (change.scheduleFilter == null || it.ordinaryTaskSchedule() == change.scheduleFilter) }
        .sortedBy { it.bridgeTaskReference(device) }.take(13)

internal data class BridgeSoftwareTaskProjection(val task: DailyTask, val epoch: Long) {
    fun publish(state: AppState): AppState {
        if (epoch <= state.bridgeSettlementEpoch) return state
        val changed = if (state.tasks.any { it.id == task.id }) state.tasks.map { if (it.id == task.id) task else it }
            else state.tasks + task
        return state.copy(tasks = changed, bridgeSettlementEpoch = epoch)
    }
}

internal interface BridgeSoftwareTaskRows {
    fun <T> transaction(block: () -> T): T
    fun meta(): AppMetaEntity?
    fun receipts(operation: String, key: String): List<BridgeDraftReceipt>
    fun insertReceipt(receipt: BridgeDraftReceipt)
    fun originalCustomTasks(): List<DailyTask>
    fun changeOriginalTask(before: AppMetaEntity, projection: BridgeSoftwareTaskProjection, new: Boolean)
}

internal class BridgeSoftwareTaskWriter(
    private val rows: BridgeSoftwareTaskRows,
    private val clock: () -> Instant = Instant::now,
) {
    fun run(request: BridgeDraftRequest, state: AppState, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        val change = request.taskManagement ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        if (!request.validPayload()) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val device = checkNotNull(request.sandbox).device
        val operation = request.operationId.toString()
        val key = request.idempotencyKey.toString()
        val edit = change.content
        val originalFields = arrayOf("ordinary_task", device.toString(), change.action.wire, change.reference, change.expectedRevision?.toString(),
            edit?.title, edit?.details, edit?.category, edit?.schedule, edit?.dueAt?.toString(),
            change.completedFilter?.toString(), change.scheduleFilter, request.issuedAt.toString(), request.expiresAt.toString())
        val extended = arrayOf(edit?.acceptance, change.afterTaskRef, change.difficulty?.name)
        val fingerprint = digestTaskFields(*(if (extended.all { it == null }) originalFields else originalFields + extended))
        val prior = rows.receipts(operation, key)
        if (prior.isNotEmpty()) {
            val receipt = prior.singleOrNull() ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            if (receipt.operationId != operation || receipt.idempotencyKey != key || receipt.sandboxDevice != device.toString() ||
                receipt.requestDigest != fingerprint) return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            return@transaction BridgeDraftResult(status(receipt.reason), receipt)
        }
        val now = clock()
        if (now < request.issuedAt) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val tasks = rows.originalCustomTasks().filter { it.isOriginalSoftwareTask() }
        val target = change.reference?.let { reference -> tasks.singleOrNull { it.bridgeTaskReference(device) == reference } }
        val page = if (change.action.readsText) softwareTaskReadPage(tasks, change, device) else emptyList()
        val preview = page.take(12)
        val before = rows.meta()
        val current = target?.let { selected -> state.tasks.singleOrNull { it.id == selected.id } }
        val reason = when {
            now >= request.expiresAt -> "expired"
            request.decline -> "declined_on_device"
            change.action.targetsExisting && target == null -> "task_unavailable"
            change.action.readsText && request.approvedTaskRead != softwareTaskReadStamp(preview, device) -> "stale_revision"
            !change.action.readsText && (before == null || before.strictMode || before.proofCheckJson != null ||
                before.bridgeSettlementEpoch != state.bridgeSettlementEpoch) -> "stale_revision"
            target != null && !change.action.readsText &&
                (target.bridgeRevision != change.expectedRevision || target.copy(bridgeRevision = current?.bridgeRevision ?: -1) != current) -> "stale_revision"
            target != null && !isAllowed(target, change.action) -> "task_unavailable"
            else -> null
        }
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        var projection: BridgeSoftwareTaskProjection? = null
        val report = if (reason != null) null else when (change.action) {
            BridgeOrdinaryTaskAction.ListTasks -> JSONObject().put("entries", JSONArray().apply {
                preview.forEach { put(it.reportRow(device, includeText = true)) }
            }).put("truncated", page.size > 12).apply {
                if (page.size > 12) put("next_cursor", preview.last().bridgeTaskReference(device))
            }
            BridgeOrdinaryTaskAction.Get -> JSONObject().put("entries",
                JSONArray().put(checkNotNull(target).reportRow(device, includeText = true, details = true))).put("truncated", false)
            else -> {
                val meta = checkNotNull(before)
                val task = mutate(operation, change, target)
                projection = BridgeSoftwareTaskProjection(task, meta.bridgeSettlementEpoch + 1)
                rows.changeOriginalTask(meta, checkNotNull(projection), change.action == BridgeOrdinaryTaskAction.Create)
                JSONObject().put("entries", JSONArray().put(task.reportRow(device, includeText = false))).put("truncated", false)
            }
        }
        val outcome = when (reason) {
            null -> "applied"
            "declined_on_device" -> "rejected"
            else -> "failed"
        }
        val receipt = BridgeDraftReceipt(operation, key, "", projection?.task?.id.orEmpty(), request.issuedAt.toString(),
            request.expiresAt.toString(), now.toEpochMilli(), sandboxDevice = device.toString(), requestDigest = fingerprint,
            outcome = outcome, reason = reason, taskReportJson = report?.toString(),
            taskReportSharesText = report != null && change.action.readsText)
        rows.insertReceipt(receipt)
        BridgeDraftResult(status(reason), receipt, originalTask = projection)
    }

    private fun isAllowed(task: DailyTask, action: BridgeOrdinaryTaskAction) = when (action) {
        BridgeOrdinaryTaskAction.Get, BridgeOrdinaryTaskAction.ListTasks -> true
        BridgeOrdinaryTaskAction.Update -> !task.completed && !task.bridgeArchived
        BridgeOrdinaryTaskAction.Review -> !task.completed && !task.bridgeArchived && task.validationStatus == MissionValidationStatus.Draft &&
            task.rewardTokens == 0 && task.rewardClaimedDay == null
        BridgeOrdinaryTaskAction.Archive -> !task.bridgeArchived
        BridgeOrdinaryTaskAction.Create -> false
    }

    private fun mutate(operation: String, change: BridgeSoftwareTaskChange, previous: DailyTask?): DailyTask = when (change.action) {
        BridgeOrdinaryTaskAction.Create -> DailyTask(id = "bridge-ordinary-$operation", title = checkNotNull(change.content).title)
            .withContent(change.content).copy(difficulty = change.difficulty)
        BridgeOrdinaryTaskAction.Update -> checkNotNull(previous).withContent(checkNotNull(change.content))
            .copy(bridgeRevision = previous.bridgeRevision + 1, validationStatus = MissionValidationStatus.Draft,
                difficulty = change.difficulty, validationReason = null, rewardTokens = 0)
        BridgeOrdinaryTaskAction.Review -> {
            val difficulty = change.difficulty ?: previous?.difficulty ?: MissionDifficulty.Easy
            checkNotNull(previous).copy(bridgeRevision = previous.bridgeRevision + 1,
                validationStatus = MissionValidationStatus.Validated, difficulty = difficulty,
                validationReason = "本机确认普通任务", rewardTokens = difficulty.tokens)
        }
        BridgeOrdinaryTaskAction.Archive -> checkNotNull(previous).copy(
            bridgeRevision = previous.bridgeRevision + 1, bridgeArchived = true)
        else -> error("Read actions do not mutate tasks")
    }

    private fun DailyTask.withContent(content: BridgeSoftwareTaskContent) = copy(
        title = content.title, bridgeCategory = content.category, bridgeDetails = content.details,
        bridgeAcceptance = content.acceptance, bridgeSchedule = content.schedule, bridgeDueAt = content.dueAt?.toString(),
    )

    private fun DailyTask.reportRow(device: UUID, includeText: Boolean, details: Boolean = false) = JSONObject()
        .put("task_ref", bridgeTaskReference(device)).put("revision", bridgeRevision).put("archived", bridgeArchived)
        .put("completed", completed).put("review", validationStatus.name).put("reward_points", rewardTokens)
        .apply {
            if (includeText) {
                put("title", title)
                put("source", if (id.startsWith("bridge-ordinary-")) "Bridge" else missionSource.name)
                if (validationStatus == MissionValidationStatus.Draft) difficulty?.let { put("proposed_difficulty", it.name) }
                difficulty?.takeIf { it.tokens == rewardTokens }?.let { put("difficulty", it.name) }
                put("schedule", ordinaryTaskSchedule())
                bridgeCategory?.takeIf { it in setOf("study", "exercise") }?.let { put("category", it) }
            }
            if (details) {
                bridgeAcceptance?.takeIf { safeDraftText(it, 1, 320) && !excludedActivity.containsMatchIn(it) }?.let { put("acceptance", it) }
                bridgeDetails?.takeIf { safeDraftText(it, 0, 480) && !excludedActivity.containsMatchIn(it) }?.let { put("details", it) }
                bridgeDueAt?.let { runCatching { Instant.parse(it).toString() }.getOrNull() }?.let { put("due_at", it) }
            }
        }

    private fun status(reason: String?): BridgeDraftStatus = when (reason) {
        null -> BridgeDraftStatus.Saved
        "expired" -> BridgeDraftStatus.Expired
        "declined_on_device" -> BridgeDraftStatus.Declined
        "stale_revision" -> BridgeDraftStatus.Stale
        else -> BridgeDraftStatus.Unavailable
    }
}

private fun digestTaskFields(vararg fields: String?): String {
    val canonical = buildString { fields.forEach { if (it == null) append("-1:") else append(it.length).append(':').append(it) } }
    return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
