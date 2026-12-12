package com.roulete.chastity.bridge

import com.roulete.chastity.AppState
import com.roulete.chastity.DailyTask
import com.roulete.chastity.HistoryEntry
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionSource
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.TokenTransactionEntity
import com.roulete.chastity.toggleTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal const val FixtureNamespace = "bridge-v3a-fixture"
private const val MaxFixtureTtl = 86_400L

/** Closed catalog for the offline acceptance screen. No input comes from the site or the user's task list. */
internal enum class FixtureTask(val id: String, val title: String) {
    Study("v3a-fixture-study", "合成学习任务 · 日语词汇复习"),
    Exercise("v3a-fixture-exercise", "合成运动任务 · 拉伸");

    fun row() = DailyTask(id = id, title = title, rewardTokens = MissionDifficulty.Easy.tokens,
        validationStatus = MissionValidationStatus.Validated, difficulty = MissionDifficulty.Easy,
        validationReason = "仅用于离线验收的合成记录", missionSource = MissionSource.Template)
}

internal data class FixtureRequest(
    val namespace: String,
    val operationId: UUID,
    val idempotencyKey: UUID,
    val task: FixtureTask,
    val created: Instant,
    val expires: Instant,
    val expectedRevision: Long,
)

internal enum class FixtureStatus { Applied, AlreadySettled, ConfirmationRequired, Expired, VersionConflict, Forbidden, Cancelled }

internal data class FixtureReceipt(
    val operationId: UUID,
    val task: FixtureTask,
    val day: LocalDate,
    val status: FixtureStatus,
    val completed: Boolean,
    val before: Int,
    val after: Int,
    val historyId: String?,
    val revision: Long,
)

internal interface FixtureRows {
    fun tasks(): List<DailyTask>
    fun balance(): Int
    fun transactions(): List<TokenTransactionEntity>
    fun saveCompletion(task: DailyTask, points: Int, entry: HistoryEntry)
}

/**
 * Acceptance commands run only in the temporary debug database. A receipt and the
 * existing task/accounting writes commit together, even if its acknowledgement is lost.
 */
internal class BridgeV3aFixture(
    private val sql: BridgeSql,
    private val rows: FixtureRows,
    private val now: () -> Instant,
    private val zone: ZoneId,
) {
    fun initialize() = sql.transaction {
        sql.execute("""
            CREATE TABLE IF NOT EXISTS v3a_fixture_receipt (
                operation_id TEXT PRIMARY KEY, idem_key TEXT NOT NULL UNIQUE, fingerprint TEXT NOT NULL,
                task TEXT NOT NULL, cycle TEXT NOT NULL, status TEXT NOT NULL, completed INTEGER NOT NULL,
                before_points INTEGER NOT NULL, after_points INTEGER NOT NULL, history_id TEXT,
                revision INTEGER NOT NULL, acknowledged INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        sql.execute("""
            CREATE UNIQUE INDEX IF NOT EXISTS fixture_one_reward_per_cycle ON v3a_fixture_receipt(task,cycle)
            WHERE status='Applied'
        """.trimIndent())
    }

    fun revision(): Long = sql.query("SELECT COALESCE(MAX(revision),0) FROM v3a_fixture_receipt").single()[0]!!.toLong()

    fun listTasks(namespace: String, completed: Boolean? = null): List<DailyTask> {
        require(namespace == FixtureNamespace)
        return rows.tasks().filter { task -> FixtureTask.entries.any { it.id == task.id && it.title == task.title } }
            .filter { completed == null || it.completed == completed }
    }

    fun getTask(namespace: String, task: FixtureTask): DailyTask? = listTasks(namespace).singleOrNull { it.id == task.id }

    fun getPoints(namespace: String): Int {
        require(namespace == FixtureNamespace)
        return rows.balance()
    }

    fun listPointTransactions(namespace: String): List<TokenTransactionEntity> {
        require(namespace == FixtureNamespace)
        return rows.transactions()
    }

    fun complete(request: FixtureRequest, localConfirmation: () -> Boolean): FixtureReceipt =
        handle(request, localConfirmation, cancel = false)

    fun cancel(request: FixtureRequest): FixtureReceipt = handle(request, { false }, cancel = true)

    private fun handle(request: FixtureRequest, localConfirmation: () -> Boolean, cancel: Boolean): FixtureReceipt = sql.transaction {
        require(request.namespace == FixtureNamespace)
        require(request.expires.isAfter(request.created) && request.expires <= request.created.plusSeconds(MaxFixtureTtl))
        val fingerprint = listOf(request.task.name, request.created.toString(), request.expires.toString(),
            request.expectedRevision.toString()).joinToString("|")
        val matches = sql.query("""
            SELECT operation_id,task,cycle,status,completed,before_points,after_points,history_id,revision,idem_key,fingerprint
            FROM v3a_fixture_receipt WHERE operation_id=? OR idem_key=?
        """.trimIndent(), request.operationId.toString(), request.idempotencyKey.toString())
        if (matches.isNotEmpty()) {
            val echo = matches.singleOrNull() ?: error("fixture identity collision")
            check(echo[0] == request.operationId.toString() && echo[9] == request.idempotencyKey.toString() &&
                echo[10] == fingerprint) { "fixture identity reused" }
            return@transaction echo.asReceipt()
        }
        val instant = now()
        val day = instant.atZone(zone).toLocalDate()
        val before = rows.balance()
        val task = rows.tasks().single { it.id == request.task.id }
        val baseRevision = revision()
        val alreadySettled = task.rewardClaimedDay == day.toString() || sql.query(
            "SELECT operation_id FROM v3a_fixture_receipt WHERE task=? AND cycle=? AND status='Applied'",
            request.task.name, day.toString()).isNotEmpty()
        val result = when {
            instant < request.created || instant >= request.expires -> FixtureStatus.Expired
            request.expectedRevision != baseRevision -> FixtureStatus.VersionConflict
            cancel -> FixtureStatus.Cancelled
            task.title != request.task.title || task.validationStatus != MissionValidationStatus.Validated ||
                task.difficulty != MissionDifficulty.Easy || task.rewardTokens != MissionDifficulty.Easy.tokens ||
                before !in 0..(Int.MAX_VALUE - task.rewardTokens) -> FixtureStatus.Forbidden
            alreadySettled -> FixtureStatus.AlreadySettled
            !localConfirmation() -> FixtureStatus.ConfirmationRequired
            else -> FixtureStatus.Applied
        }
        val applied = result == FixtureStatus.Applied
        val next = if (applied) AppState(tasks = listOf(task), betaTokens = before)
            .toggleTask(task.copy(completed = false), true, day.toString()) { instant.toEpochMilli() } else null
        val history = next?.history?.single()
        if (next != null) rows.saveCompletion(next.tasks.single(), next.betaTokens, checkNotNull(history))
        val receipt = FixtureReceipt(request.operationId, request.task, day, result, applied || task.completed,
            before, next?.betaTokens ?: before, history?.id, if (applied) baseRevision + 1 else baseRevision)
        sql.execute("""
            INSERT INTO v3a_fixture_receipt(operation_id,idem_key,fingerprint,task,cycle,status,completed,
                before_points,after_points,history_id,revision) VALUES(?,?,?,?,?,?,?,?,?,?,?)
        """.trimIndent(), receipt.operationId.toString(), request.idempotencyKey.toString(), fingerprint,
            receipt.task.name, receipt.day.toString(), receipt.status.name, if (receipt.completed) 1 else 0,
            receipt.before, receipt.after, receipt.historyId, receipt.revision)
        receipt
    }

    fun pending(): List<FixtureReceipt> = sql.query("""
        SELECT operation_id,task,cycle,status,completed,before_points,after_points,history_id,revision
        FROM v3a_fixture_receipt WHERE acknowledged=0 ORDER BY rowid
    """.trimIndent()).map { it.asReceipt() }

    fun acknowledge(receipt: FixtureReceipt) = sql.transaction {
        val recorded = sql.query("""
            SELECT operation_id,task,cycle,status,completed,before_points,after_points,history_id,revision
            FROM v3a_fixture_receipt WHERE operation_id=?
        """.trimIndent(), receipt.operationId.toString()).singleOrNull()?.asReceipt()
        require(recorded == receipt)
        sql.execute("UPDATE v3a_fixture_receipt SET acknowledged=1 WHERE operation_id=?", receipt.operationId.toString())
    }

    private fun List<String?>.asReceipt() = FixtureReceipt(UUID.fromString(this[0]), FixtureTask.valueOf(this[1]!!),
        LocalDate.parse(this[2]), FixtureStatus.valueOf(this[3]!!), this[4] == "1", this[5]!!.toInt(),
        this[6]!!.toInt(), this[7], this[8]!!.toLong())
}
