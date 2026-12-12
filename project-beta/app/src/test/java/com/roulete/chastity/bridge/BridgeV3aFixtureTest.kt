package com.roulete.chastity.bridge

import com.roulete.chastity.DailyTask
import com.roulete.chastity.HistoryEntry
import com.roulete.chastity.TokenTransactionEntity
import com.roulete.chastity.tokenTransactionsFromHistory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeV3aFixtureTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("Asia/Shanghai")
    private var now = Instant.parse("2026-01-01T15:59:00Z")

    private fun request(revision: Long = 0, task: FixtureTask = FixtureTask.Study) =
        FixtureRequest(FixtureNamespace, UUID.randomUUID(), UUID.randomUUID(), task, now, now.plusSeconds(7_200), revision)

    @Test fun confirmsFivePointsAndRetainsReceiptAcrossReopenWithoutASecondSettlement() {
        val file = folder.newFile()
        val command = request()
        lateinit var first: FixtureReceipt
        JdbcBridgeSql(file).use { sql ->
            val rows = TestRows(sql)
            val workflow = BridgeV3aFixture(sql, rows, { now }, zone).apply { initialize() }
            assertEquals(2, workflow.listTasks(FixtureNamespace, completed = false).size)
            first = workflow.complete(command) { true }
            assertEquals(FixtureStatus.Applied, first.status)
            assertEquals(100, first.before)
            assertEquals(105, first.after)
            assertTrue(first.completed)
            assertEquals(first.historyId, rows.transactionId())
            assertEquals(105, workflow.getPoints(FixtureNamespace))
            assertEquals(first.historyId, workflow.listPointTransactions(FixtureNamespace).single().id)
            assertEquals(listOf(FixtureTask.Study.id), workflow.listTasks(FixtureNamespace, completed = true).map { it.id })
        }
        JdbcBridgeSql(file).use { sql ->
            val rows = TestRows(sql)
            val workflow = BridgeV3aFixture(sql, rows, { now }, zone).apply { initialize() }
            assertEquals(first, workflow.pending().single())
            assertEquals(first, workflow.complete(command) { error("replay should never ask again") })
            assertThrows(IllegalStateException::class.java) {
                workflow.complete(command.copy(operationId = UUID.randomUUID())) { true }
            }
            assertEquals(first, workflow.cancel(command))
            val otherId = workflow.complete(request(1)) { true }
            assertEquals(FixtureStatus.AlreadySettled, otherId.status)
            assertEquals(105, rows.balance())
            workflow.acknowledge(first)
            workflow.acknowledge(first)
            assertFalse(first in workflow.pending())
        }
    }

    @Test fun settlesOncePerExistingLocalBusinessDateEvenWhileUtcDateDoesNotChange() {
        JdbcBridgeSql(folder.newFile()).use { sql ->
            val rows = TestRows(sql)
            val workflow = BridgeV3aFixture(sql, rows, { now }, zone).apply { initialize() }
            val onFirstDay = workflow.complete(request()) { true }
            now = now.plusSeconds(120)
            val onNextDay = workflow.complete(request(1)) { true }
            assertEquals(LocalDate.of(2026, 1, 1), onFirstDay.day)
            assertEquals(LocalDate.of(2026, 1, 2), onNextDay.day)
            assertEquals(FixtureStatus.Applied, onNextDay.status)
            assertEquals(110, rows.balance())
            assertEquals(FixtureStatus.AlreadySettled, workflow.complete(request(2)) { true }.status)
        }
    }

    @Test fun rejectsMissingApprovalForeignNamespaceStaleRevisionAndExpiredWork() {
        JdbcBridgeSql(folder.newFile()).use { sql ->
            val rows = TestRows(sql)
            val workflow = BridgeV3aFixture(sql, rows, { now }, zone).apply { initialize() }
            assertEquals(FixtureStatus.ConfirmationRequired, workflow.complete(request()) { false }.status)
            assertThrows(IllegalArgumentException::class.java) {
                workflow.complete(request().copy(namespace = "production")) { true }
            }
            assertThrows(IllegalArgumentException::class.java) { workflow.listTasks("production") }
            assertThrows(IllegalArgumentException::class.java) { workflow.getPoints("production") }
            assertEquals(FixtureStatus.VersionConflict, workflow.complete(request(1)) { true }.status)
            val cancelled = request()
            assertEquals(FixtureStatus.Cancelled, workflow.cancel(cancelled).status)
            assertEquals(FixtureStatus.Cancelled, workflow.complete(cancelled) { true }.status)
            val expired = request().copy(created = now.minusSeconds(7_200), expires = now)
            assertEquals(FixtureStatus.Expired, workflow.complete(expired) { true }.status)
            val overCap = request().copy(expires = now.plusSeconds(86_401))
            assertThrows(IllegalArgumentException::class.java) { workflow.complete(overCap) { true } }
            assertEquals(100, rows.balance())
            assertEquals(0L, workflow.revision())
            assertFalse(rows.tasks().any { it.completed })
        }
    }

    @Test fun rollsBackTaskBalanceHistoryAndReceiptWhenWritingTheRewardFails() {
        JdbcBridgeSql(folder.newFile()).use { sql ->
            val rows = TestRows(sql)
            val workflow = BridgeV3aFixture(sql, rows, { now }, zone).apply { initialize() }
            val command = request()
            rows.failAfterBalance = true
            assertThrows(IllegalStateException::class.java) { workflow.complete(command) { true } }
            assertEquals(100, rows.balance())
            assertFalse(rows.tasks().any { it.completed })
            assertNull(rows.transactionId())
            assertTrue(workflow.pending().isEmpty())
            assertEquals(0L, workflow.revision())
            rows.failAfterBalance = false
            assertEquals(FixtureStatus.Applied, workflow.complete(command) { true }.status)
        }
    }
}

private class TestRows(private val sql: BridgeSql) : FixtureRows {
    var failAfterBalance = false
    init {
        sql.execute("CREATE TABLE IF NOT EXISTS test_balance (id INTEGER PRIMARY KEY, points INTEGER NOT NULL)")
        sql.execute("INSERT OR IGNORE INTO test_balance(id,points) VALUES (1,100)")
        sql.execute("CREATE TABLE IF NOT EXISTS test_task (id TEXT PRIMARY KEY, completed INTEGER, cycle TEXT)")
        FixtureTask.entries.forEach {
            sql.execute("INSERT OR IGNORE INTO test_task(id,completed) VALUES (?,0)", it.id)
        }
        sql.execute("CREATE TABLE IF NOT EXISTS test_transaction (id TEXT PRIMARY KEY, points INTEGER NOT NULL)")
    }
    override fun tasks(): List<DailyTask> = sql.query("SELECT id,completed,cycle FROM test_task").map { row ->
        FixtureTask.entries.single { it.id == row[0] }.row().copy(completed = row[1] == "1", rewardClaimedDay = row[2])
    }
    override fun balance(): Int = sql.query("SELECT points FROM test_balance WHERE id=1").single()[0]!!.toInt()
    override fun transactions(): List<TokenTransactionEntity> = sql.query("SELECT id,points FROM test_transaction").map {
        TokenTransactionEntity(it[0]!!, "任务完成", it[1]!!.toInt(), "task", 0)
    }
    override fun saveCompletion(task: DailyTask, points: Int, entry: HistoryEntry) {
        sql.execute("UPDATE test_task SET completed=1,cycle=? WHERE id=?", task.rewardClaimedDay, task.id)
        sql.execute("UPDATE test_balance SET points=? WHERE id=1", points)
        check(!failAfterBalance)
        val transaction = tokenTransactionsFromHistory(listOf(entry)).single()
        sql.execute("INSERT INTO test_transaction(id,points) VALUES(?,?)", transaction.id, transaction.delta)
    }
    fun transactionId(): String? = sql.query("SELECT id FROM test_transaction").firstOrNull()?.firstOrNull()
}
