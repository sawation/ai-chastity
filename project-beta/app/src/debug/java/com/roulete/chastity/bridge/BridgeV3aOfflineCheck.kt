package com.roulete.chastity.bridge

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import com.roulete.chastity.AppState
import com.roulete.chastity.BetalockerDatabase
import com.roulete.chastity.DailyTask
import com.roulete.chastity.HistoryEntry
import com.roulete.chastity.toDailyTask
import com.roulete.chastity.toEntity
import com.roulete.chastity.toMetaEntity
import com.roulete.chastity.tokenTransactionsFromHistory
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Callable

/** Starts from a newly generated Room file and removes it when the offline check ends. */
internal fun bridgeV3aOfflineCheck(context: Context): String {
    val scratch = File.createTempFile("bridge-v3a-fixture-", ".db", context.cacheDir)
    check(scratch.delete())
    val zone = ZoneId.systemDefault()
    var now = Instant.now()
    var replay: FixtureRequest? = null
    var applied: FixtureReceipt? = null
    val draft = BridgeDraftRequest(BridgeDraftNamespace, UUID.randomUUID(), UUID.randomUUID(),
        "拉伸练习", now, now.plusSeconds(60))
    fun request(revision: Long, task: FixtureTask = FixtureTask.Study) = FixtureRequest(
        FixtureNamespace, UUID.randomUUID(), UUID.randomUUID(), task, now, now.plusSeconds(7_200), revision,
    )

    try {
        withFixtureRoom(context, scratch) { room ->
            val dao = room.dao()
            val seed = AppState(tasks = FixtureTask.entries.map(FixtureTask::row), betaTokens = 100)
            room.runInTransaction {
                dao.insertMeta(seed.toMetaEntity())
                val safeDraft = DailyTask(title = "日语词汇复习")
                val rewarded = FixtureTask.Study.row().copy(id = "fixture-disallowed-reward", title = safeDraft.title)
                dao.insertMissions((seed.tasks + listOf(safeDraft, rewarded, DailyTask(title = "合成隐私备注"))).map { it.toEntity() })
            }
            val denied = BridgeLocalReadGrant()
            val ticket = denied.allow()
            val preview = denied.read(ticket) { BridgeLocalReader(room).read({ now }, { 0L }) }
            check(preview?.getPoints() == 100)
            val allowed = checkNotNull(preview).listTasks().single()
            check(allowed.title == "日语词汇复习" && preview.getTask(allowed.alias) == allowed)
            check(preview.listPointTransactions() == BridgeLocalTransactions.IndependentProvenanceUnavailable)
            check(preview.isFresh(29_999L) && !preview.isFresh(30_000L))
            denied.revoke()
            check(denied.read<Unit>(ticket) { error("revoked read must not reach Room") } == null)
            val writer = BridgeTaskDraftWriter(RoomBridgeDraftRows(room)) { now }
            check(writer.create(draft) { false }.status == BridgeDraftStatus.Denied)
            val saved = writer.create(draft) { true }
            check(saved.status == BridgeDraftStatus.Saved && saved.task?.rewardTokens == 0)
            check(seed.tasks.publishBridgeDraft(saved).size == seed.tasks.size + 1)
            // Emulate the old UI snapshot saver after the authoritative draft commit.
            room.runInTransaction {
                dao.clearLegacyMissions()
                dao.insertMissions(seed.tasks.map { it.toEntity() })
            }
            check(dao.getMissions().any { it.id == saved.task?.id })
            check(dao.getBridgeBalance() == 100 && dao.getTokenTransactions().isEmpty())
            val fixture = room.fixture({ now }, zone)
            check(fixture.listTasks(FixtureNamespace, completed = false).map { it.id }.toSet() ==
                FixtureTask.entries.map { it.id }.toSet())
            val declined = fixture.complete(request(0, FixtureTask.Exercise)) { false }
            check(declined.status == FixtureStatus.ConfirmationRequired && declined.before == declined.after)
            val approved = request(0)
            replay = approved
            val receipt = fixture.complete(approved) { true }
            applied = receipt
            check(receipt.status == FixtureStatus.Applied && receipt.before == 100 && receipt.after == 105)
            check(fixture.getTask(FixtureNamespace, FixtureTask.Study)?.completed == true)
            check(fixture.getPoints(FixtureNamespace) == 105)
            check(fixture.listPointTransactions(FixtureNamespace).single().id == receipt.historyId)
            // Leave the accepted receipt unacknowledged to simulate a lost reply.
        }
        withFixtureRoom(context, scratch) { room ->
            val fixture = room.fixture({ now }, zone)
            val repeatedDraft = BridgeTaskDraftWriter(RoomBridgeDraftRows(room)) { now }.create(draft) { true }
            check(repeatedDraft.status == BridgeDraftStatus.Saved && repeatedDraft.task?.title == "拉伸练习")
            check(room.dao().getMissions().count { it.id == repeatedDraft.task?.id } == 1)
            val receipt = checkNotNull(applied)
            check(receipt in fixture.pending())
            check(fixture.complete(checkNotNull(replay)) { error("replay must not request approval") } == receipt)
            val duplicate = fixture.complete(request(1)) { true }
            check(duplicate.status == FixtureStatus.AlreadySettled && duplicate.before == duplicate.after)
            fixture.acknowledge(receipt)
            check(receipt !in fixture.pending())
            now = now.atZone(zone).plusDays(1).toInstant()
            val nextDay = fixture.complete(request(1)) { true }
            check(nextDay.status == FixtureStatus.Applied && nextDay.after == 110)
            check(fixture.listPointTransactions(FixtureNamespace).map { it.delta } == listOf(5, 5))
        }
        return "V3A 离线 Room 自检通过：现有任务表草稿、旧快照保护、回执重开与合成结算。"
    } finally {
        SQLiteDatabase.deleteDatabase(scratch)
    }
}

private inline fun withFixtureRoom(context: Context, path: File, action: (BetalockerDatabase) -> Unit) {
    val room = Room.databaseBuilder(context.applicationContext, BetalockerDatabase::class.java, path.absolutePath).build()
    try {
        check(File(checkNotNull(room.openHelper.writableDatabase.path)).canonicalFile == path.canonicalFile)
        action(room)
    } finally {
        room.close()
    }
}

private fun BetalockerDatabase.fixture(clock: () -> Instant, zone: ZoneId): BridgeV3aFixture {
    val dao = dao()
    val sqlite: SupportSQLiteDatabase = openHelper.writableDatabase
    val sql = object : BridgeSql {
        override fun <T> transaction(block: () -> T): T = runInTransaction(Callable(block))
        override fun execute(sql: String, vararg args: Any?) = sqlite.execSQL(sql, args)
        override fun query(sql: String, vararg args: String): List<List<String?>> =
            sqlite.query(sql, args).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(List(cursor.columnCount) { column ->
                        if (cursor.isNull(column)) null else cursor.getString(column)
                    })
                }
            }
    }
    val rows = object : FixtureRows {
        override fun tasks(): List<DailyTask> = dao.getMissions().map { it.toDailyTask() }
        override fun balance(): Int = checkNotNull(dao.getMeta()).betaTokens
        override fun transactions() = dao.getTokenTransactions()
        override fun saveCompletion(task: DailyTask, points: Int, entry: HistoryEntry) {
            dao.insertMissions(listOf(task.toEntity()))
            dao.insertMeta(checkNotNull(dao.getMeta()).copy(betaTokens = points))
            dao.insertHistory(listOf(entry.toEntity()))
            dao.insertTokenTransactions(tokenTransactionsFromHistory(listOf(entry)))
        }
    }
    return BridgeV3aFixture(sql, rows, clock, zone).apply { initialize() }
}
