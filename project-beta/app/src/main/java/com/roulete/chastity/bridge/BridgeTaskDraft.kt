package com.roulete.chastity.bridge

import androidx.room.Entity
import java.security.MessageDigest
import androidx.room.Index
import androidx.room.PrimaryKey
import com.roulete.chastity.BetalockerDatabase
import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionEntity
import com.roulete.chastity.toDailyTask
import com.roulete.chastity.toEntity
import java.text.Normalizer
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable

internal const val BridgeDraftPrefix = "bridge-draft-"
internal const val BridgeDraftNamespace = "project-beta-local-draft"
internal const val BridgeSandboxDraftNamespace = "project-beta-sandbox-task-draft"
internal const val ClearLegacyMissionsSql = "DELETE FROM missions WHERE id NOT GLOB 'bridge-draft-*'"

internal val DailyTask.isBridgeDraft: Boolean get() = id.startsWith(BridgeDraftPrefix)
internal fun List<DailyTask>.legacyMissions(): List<DailyTask> = filterNot { it.isBridgeDraft }

internal data class BridgeDraftRequest(
    val namespace: String,
    val operationId: UUID,
    val idempotencyKey: UUID,
    val title: String,
    val issuedAt: Instant,
    val expiresAt: Instant,
    val sandbox: BridgeSandboxDraft? = null,
    val change: BridgeDraftChange? = null,
    val decline: Boolean = false,
    val softwareCompletion: Boolean = false,
    val selectedTask: String? = null,
    val pointsChange: BridgeSoftwarePointsChange? = null,
    val timerChange: BridgeSoftwareTimerChange? = null,
    val taskManagement: BridgeSoftwareTaskChange? = null,
    val approvedTaskRead: String? = null,
    val stateRead: BridgeSoftwareStateKind? = null,
    val approvedStateRead: String? = null,
    val pointReceiptCursor: UUID? = null,
    val batch: List<BridgeTaskCompletionTarget> = emptyList(),
    val completionTarget: BridgeTaskCompletionTarget? = null,
    val shareCompletionBalances: Boolean = false,
    val ticket: BusinessTicket? = null,
    val recoveredClaim: Boolean = false,
    val wire: String? = null, // validated operation fields only, never HTTP headers
)

internal enum class BridgeDraftAction(val wire: String) {
    Update("update_task_draft"), Archive("archive_task_draft"),
}

internal data class BridgeDraftChange(
    val action: BridgeDraftAction,
    val target: UUID,
    val expectedRevision: Int,
)

internal data class BridgeSandboxDraft(
    val device: UUID,
    val category: String,
    val details: String,
    val schedule: String,
    val dueAt: Instant?,
)

private val disallowedDraftText = Regex(
    "锁|钥匙|处罚|惩罚|私密|裸照|验证码|凭据|密码|令牌|\\b(?:lock|unlock|bluetooth|ble|key|punish|proof|password|token|oauth|cookie|secret)\\b|https?[:：]|www\\.",
    RegexOption.IGNORE_CASE,
)

internal fun BridgeDraftRequest.validPayload(): Boolean {
    if (batch.isNotEmpty() && (!softwareCompletion || completionTarget != null || selectedTask != null ||
            batch.size !in 1..8 || batch.any { !it.valid() } || batch.map { it.reference }.distinct().size != batch.size)) return false
    if (completionTarget != null && (sandbox == null || !softwareCompletion || !completionTarget.valid())) return false
    if (shareCompletionBalances && (decline || completionTarget == null)) return false
    if (pointReceiptCursor != null && (sandbox == null || stateRead != BridgeSoftwareStateKind.PointTransactions)) return false
    if (expiresAt <= issuedAt || expiresAt > issuedAt.plusSeconds(86_400)) return false
    val remote = sandbox ?: return namespace == BridgeDraftNamespace && change == null && !decline && !softwareCompletion && selectedTask == null && pointsChange == null && timerChange == null && taskManagement == null && stateRead == null && approvedStateRead == null && title in BridgeOrdinaryTitles
    if (namespace != BridgeSandboxDraftNamespace) return false
    if (change != null && (change.target == operationId || change.expectedRevision !in 0 until Int.MAX_VALUE)) return false
    if (approvedTaskRead != null && taskManagement?.action?.readsText != true) return false
    if (approvedStateRead != null && stateRead == null || stateRead != null && change != null) return false
    if (listOf(softwareCompletion, pointsChange != null, timerChange != null, taskManagement != null, stateRead != null).count { it } > 1) return false
    if (taskManagement != null && (change != null || !taskManagement.valid(issuedAt))) return false
    if (softwareCompletion && change != null) return false
    if (pointsChange != null && (softwareCompletion || change != null || timerChange != null || !pointsChange.valid())) return false
    if (timerChange != null && (softwareCompletion || change != null || !timerChange.valid())) return false
    if (!softwareCompletion && selectedTask != null) return false
    if (softwareCompletion || pointsChange != null || timerChange != null || taskManagement != null || stateRead != null || change?.action == BridgeDraftAction.Archive) {
        return title.isEmpty() && remote.category.isEmpty() && remote.details.isEmpty() && remote.schedule.isEmpty() && remote.dueAt == null
    }
    return remote.category in setOf("study", "exercise") && remote.schedule in setOf("once", "daily") &&
        remote.dueAt?.let { it >= issuedAt && it <= issuedAt.plusSeconds(366L * 86_400) } != false &&
        safeDraftText(title, 1, 80) && safeDraftText(remote.details, 0, 480)
}

internal fun safeDraftText(text: String, min: Int, max: Int): Boolean =
    text.length in min..max && text == text.trim() &&
        text.none { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() } &&
        !disallowedDraftText.containsMatchIn(Normalizer.normalize(text, Normalizer.Form.NFKC))

@Entity(tableName = "bridge_draft_receipts", indices = [
    Index(value = ["idempotencyKey"], unique = true),
    Index(value = ["completionClaim"], unique = true),
])
data class BridgeDraftReceipt(
    @PrimaryKey val operationId: String,
    val idempotencyKey: String,
    val title: String,
    val taskId: String,
    val issuedAt: String,
    val expiresAt: String,
    val recordedAt: Long,
    val sandboxDevice: String? = null,
    val deliveredAt: Long? = null,
    val requestDigest: String? = null,
    val outcome: String? = null,
    val reason: String? = null,
    val taskRevision: Int? = null,
    val completionClaim: String? = null,
    val earnedPoints: Int? = null,
    val pointsDelta: Int? = null,
    val balanceVersion: Long? = null,
    val timerVersion: Long? = null,
    val timerBeforeEndMillis: Long? = null,
    val timerAfterEndMillis: Long? = null,
    val timerBeforeRemainingSeconds: Long? = null,
    val timerAfterRemainingSeconds: Long? = null,
    val taskReportJson: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0") val taskReportSharesText: Boolean = false,
    val stateReportJson: String? = null,
    val stateReportType: String? = null,
    val balanceBefore: Int? = null,
    val balanceAfter: Int? = null,
    val softwareEntryReason: String? = null,
)

internal enum class BridgeDraftStatus { Saved, Denied, Invalid, Expired, Conflict, Declined, Unavailable, Stale }

internal data class BridgeDraftResult(
    val status: BridgeDraftStatus,
    val receipt: BridgeDraftReceipt? = null,
    val task: DailyTask? = null,
    val settlements: List<BridgeSoftwareSettlement> = emptyList(),
    val settlement: BridgeSoftwareSettlement? = null,
    val timer: BridgeSoftwareTimerProjection? = null,
    val originalTask: BridgeSoftwareTaskProjection? = null,
)

internal fun List<DailyTask>.publishBridgeDraft(result: BridgeDraftResult): List<DailyTask> {
    val task = result.task ?: return this
    if (result.status != BridgeDraftStatus.Saved || !task.isBridgeDraft) return this
    val index = indexOfFirst { it.id == task.id }
    if (index == -1) return this + task
    if (this[index].bridgeRevision >= task.bridgeRevision) return this
    return toMutableList().also { it[index] = task }
}

/** Only the ordinary task row and its receipt are writable through this capability. */
internal interface BridgeDraftRows {
    fun <T> transaction(block: () -> T): T
    fun receipt(operation: String, key: String): List<BridgeDraftReceipt>
    fun draft(id: String): MissionEntity?
    fun insertDraft(task: MissionEntity)
    fun insertReceipt(receipt: BridgeDraftReceipt)
    fun freezeIdentity(id: String, digest: String)
    fun reviseDraft(previous: MissionEntity, revised: MissionEntity): Boolean
}

internal class RoomBridgeDraftRows(private val database: BetalockerDatabase) : BridgeDraftRows {
    private val dao = database.dao()
    override fun <T> transaction(block: () -> T): T = database.runInTransaction(Callable(block))
    override fun receipt(operation: String, key: String) = dao.bridgeDraftReceipts(operation, key)
    override fun draft(id: String) = dao.bridgeDraft(id)
    override fun insertDraft(task: MissionEntity) = dao.insertBridgeDraft(task)
    override fun insertReceipt(receipt: BridgeDraftReceipt) = dao.insertBridgeDraftReceipt(receipt)
    override fun freezeIdentity(id: String, digest: String) = dao.freezeSandboxDraftIdentity(id, digest)
    override fun reviseDraft(previous: MissionEntity, revised: MissionEntity) = dao.reviseSandboxDraft(
        previous.id, previous.bridgeRevision, revised.title, revised.bridgeCategory, revised.bridgeDetails,
        revised.bridgeSchedule, revised.bridgeDueAt, revised.bridgeArchived,
    ) == 1
}

internal class BridgeTaskDraftWriter(private val rows: BridgeDraftRows, private val clock: () -> Instant = Instant::now) {
    fun create(request: BridgeDraftRequest, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        if (!request.validPayload() || request.softwareCompletion || request.pointsChange != null || request.timerChange != null || request.taskManagement != null || request.stateRead != null) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val operation = request.operationId.toString()
        val key = request.idempotencyKey.toString()
        val taskId = BridgeDraftPrefix + (request.change?.target ?: request.operationId)
        val digest = request.fingerprint()
        val existing = rows.receipt(operation, key)
        if (existing.isNotEmpty()) {
            val original = existing.singleOrNull() ?: return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            val current = rows.draft(taskId)
            val same = original.operationId == operation && original.idempotencyKey == key &&
                original.taskId == taskId && original.sandboxDevice == request.sandbox?.device?.toString() &&
                (original.requestDigest ?: current?.let { original.legacyFingerprint(it) }) == digest
            if (!same) return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
            val status = when (original.reason) {
                "declined_on_device" -> BridgeDraftStatus.Declined
                "stale_revision" -> BridgeDraftStatus.Stale
                "task_unavailable" -> BridgeDraftStatus.Unavailable
                "expired" -> BridgeDraftStatus.Expired
                else -> BridgeDraftStatus.Saved
            }
            return@transaction BridgeDraftResult(status, original, current?.toDailyTask().takeIf { status == BridgeDraftStatus.Saved })
        }
        val now = clock()
        if (now < request.issuedAt) return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        val change = request.change
        val remote = request.sandbox
        val mutation = when {
            now >= request.expiresAt -> DraftMutation(BridgeDraftStatus.Expired)
            request.decline -> DraftMutation(BridgeDraftStatus.Declined)
            change != null && remote != null -> revision(change, taskId, request, remote)
            else -> DraftMutation(BridgeDraftStatus.Saved, revised = DailyTask(id = taskId, title = request.title,
                bridgeCategory = remote?.category, bridgeDetails = remote?.details, bridgeSchedule = remote?.schedule,
                bridgeDueAt = remote?.dueAt?.toString()).toEntity())
        }
        if (remote == null && mutation.status != BridgeDraftStatus.Saved) return@transaction BridgeDraftResult(mutation.status)
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        val revised = mutation.revised
        if (revised != null) {
            if (mutation.previous == null) {
                rows.insertDraft(revised)
            } else {
                val previous = mutation.previous
                val creation = checkNotNull(mutation.creation)
                if (creation.requestDigest == null) rows.freezeIdentity(creation.operationId, creation.legacyFingerprint(previous))
                // A failed conditional update aborts the same transaction as the identity and outbox writes.
                check(rows.reviseDraft(previous, revised))
            }
        }
        val outcome = when (mutation.status) {
            BridgeDraftStatus.Saved -> if (change == null) null else "applied"
            BridgeDraftStatus.Declined -> "rejected"
            else -> "failed"
        }
        val reason = when (mutation.status) {
            BridgeDraftStatus.Declined -> "declined_on_device"
            BridgeDraftStatus.Stale -> "stale_revision"
            BridgeDraftStatus.Unavailable -> "task_unavailable"
            BridgeDraftStatus.Expired -> "expired"
            else -> null
        }
        val receipt = BridgeDraftReceipt(operation, key, request.title, taskId, request.issuedAt.toString(), request.expiresAt.toString(),
            now.toEpochMilli(), sandboxDevice = remote?.device?.toString(), requestDigest = digest, outcome = outcome,
            reason = reason, taskRevision = revised?.bridgeRevision?.takeIf { change != null })
        rows.insertReceipt(receipt)
        BridgeDraftResult(mutation.status, receipt, revised?.toDailyTask())
    }

    private fun revision(
        change: BridgeDraftChange, taskId: String, request: BridgeDraftRequest, remote: BridgeSandboxDraft,
    ): DraftMutation {
        val target = change.target.toString()
        val creation = rows.receipt(target, target).singleOrNull { it.operationId == target }
        val previous = rows.draft(taskId)
        if (creation == null || creation.taskId != taskId || creation.sandboxDevice != remote.device.toString() ||
            creation.reason != null || previous == null || previous.bridgeCategory !in setOf("study", "exercise") ||
            previous.completed || previous.bridgeArchived) return DraftMutation(BridgeDraftStatus.Unavailable)
        if (previous.bridgeRevision != change.expectedRevision) return DraftMutation(BridgeDraftStatus.Stale)
        val revised = when (change.action) {
            BridgeDraftAction.Archive -> previous.copy(bridgeArchived = true, bridgeRevision = previous.bridgeRevision + 1)
            BridgeDraftAction.Update -> previous.copy(title = request.title, bridgeCategory = remote.category,
                bridgeDetails = remote.details, bridgeSchedule = remote.schedule, bridgeDueAt = remote.dueAt?.toString(),
                bridgeRevision = previous.bridgeRevision + 1)
        }
        return DraftMutation(BridgeDraftStatus.Saved, previous, revised, creation)
    }
}

private data class DraftMutation(
    val status: BridgeDraftStatus,
    val previous: MissionEntity? = null,
    val revised: MissionEntity? = null,
    val creation: BridgeDraftReceipt? = null,
)

private fun BridgeDraftRequest.fingerprint(): String = digest(
    namespace, title, issuedAt.toString(), expiresAt.toString(), sandbox?.device?.toString(),
    sandbox?.category, sandbox?.details, sandbox?.schedule, sandbox?.dueAt?.toString(),
    change?.action?.wire, change?.target?.toString(), change?.expectedRevision?.toString(),
)

private fun BridgeDraftReceipt.legacyFingerprint(row: MissionEntity): String = digest(
    if (sandboxDevice == null) BridgeDraftNamespace else BridgeSandboxDraftNamespace,
    title, issuedAt, expiresAt, sandboxDevice, row.bridgeCategory, row.bridgeDetails, row.bridgeSchedule, row.bridgeDueAt,
    null, null, null,
)

private fun digest(vararg fields: String?): String {
    val canonical = buildString { fields.forEach { if (it == null) append("-1:") else append(it.length).append(':').append(it) } }
    return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
