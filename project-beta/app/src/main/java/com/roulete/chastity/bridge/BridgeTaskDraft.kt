package com.roulete.chastity.bridge

import androidx.room.Entity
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
    if (expiresAt <= issuedAt || expiresAt > issuedAt.plusSeconds(86_400)) return false
    val remote = sandbox ?: return namespace == BridgeDraftNamespace && title in BridgeOrdinaryTitles
    return namespace == BridgeSandboxDraftNamespace &&
        remote.category in setOf("study", "exercise") && remote.schedule in setOf("once", "daily") &&
        remote.dueAt?.let { it >= issuedAt && it <= issuedAt.plusSeconds(366L * 86_400) } != false &&
        safeDraftText(title, 1, 80) && safeDraftText(remote.details, 0, 480)
}

private fun safeDraftText(text: String, min: Int, max: Int): Boolean =
    text.length in min..max && text == text.trim() &&
        text.none { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() } &&
        !disallowedDraftText.containsMatchIn(Normalizer.normalize(text, Normalizer.Form.NFKC))

@Entity(tableName = "bridge_draft_receipts", indices = [Index(value = ["idempotencyKey"], unique = true)])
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
)

internal enum class BridgeDraftStatus { Saved, Denied, Invalid, Expired, Conflict }

internal data class BridgeDraftResult(
    val status: BridgeDraftStatus,
    val receipt: BridgeDraftReceipt? = null,
    val task: DailyTask? = null,
)

internal fun List<DailyTask>.publishBridgeDraft(result: BridgeDraftResult): List<DailyTask> {
    val task = result.task ?: return this
    if (result.status != BridgeDraftStatus.Saved || !task.isBridgeDraft || any { it.id == task.id }) return this
    return this + task
}

/** Only the ordinary task row and its receipt are writable through this capability. */
internal interface BridgeDraftRows {
    fun <T> transaction(block: () -> T): T
    fun receipt(operation: String, key: String): List<BridgeDraftReceipt>
    fun draft(id: String): MissionEntity?
    fun insertDraft(task: MissionEntity)
    fun insertReceipt(receipt: BridgeDraftReceipt)
}

internal class RoomBridgeDraftRows(private val database: BetalockerDatabase) : BridgeDraftRows {
    private val dao = database.dao()
    override fun <T> transaction(block: () -> T): T = database.runInTransaction(Callable(block))
    override fun receipt(operation: String, key: String) = dao.bridgeDraftReceipts(operation, key)
    override fun draft(id: String) = dao.bridgeDraft(id)
    override fun insertDraft(task: MissionEntity) = dao.insertBridgeDraft(task)
    override fun insertReceipt(receipt: BridgeDraftReceipt) = dao.insertBridgeDraftReceipt(receipt)
}

internal class BridgeTaskDraftWriter(private val rows: BridgeDraftRows, private val clock: () -> Instant = Instant::now) {
    fun create(request: BridgeDraftRequest, permitted: () -> Boolean): BridgeDraftResult = rows.transaction {
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        if (!request.validPayload()) {
            return@transaction BridgeDraftResult(BridgeDraftStatus.Invalid)
        }
        val operation = request.operationId.toString()
        val key = request.idempotencyKey.toString()
        val sandbox = request.sandbox
        val device = sandbox?.device?.toString()
        val task = DailyTask(id = BridgeDraftPrefix + operation, title = request.title,
            bridgeCategory = sandbox?.category, bridgeDetails = sandbox?.details,
            bridgeSchedule = sandbox?.schedule, bridgeDueAt = sandbox?.dueAt?.toString())
        val existing = rows.receipt(operation, key)
        if (existing.isNotEmpty()) {
            val original = existing.singleOrNull()
            if (original == null || original.operationId != operation || original.idempotencyKey != key ||
                original.title != request.title || original.issuedAt != request.issuedAt.toString() ||
                original.expiresAt != request.expiresAt.toString() || original.sandboxDevice != device ||
                original.taskId != task.id || rows.draft(task.id) != task.toEntity()) {
                return@transaction BridgeDraftResult(BridgeDraftStatus.Conflict)
            }
            if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
            return@transaction BridgeDraftResult(BridgeDraftStatus.Saved, original, task)
        }
        val now = clock()
        if (now < request.issuedAt || now >= request.expiresAt) return@transaction BridgeDraftResult(BridgeDraftStatus.Expired)
        val receipt = BridgeDraftReceipt(operation, key, request.title, task.id, request.issuedAt.toString(),
            request.expiresAt.toString(), now.toEpochMilli(), sandboxDevice = device)
        if (!permitted()) return@transaction BridgeDraftResult(BridgeDraftStatus.Denied)
        rows.insertDraft(task.toEntity())
        rows.insertReceipt(receipt)
        BridgeDraftResult(BridgeDraftStatus.Saved, receipt, checkNotNull(rows.draft(task.id)).toDailyTask())
    }
}
