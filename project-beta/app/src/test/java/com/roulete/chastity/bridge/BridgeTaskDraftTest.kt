package com.roulete.chastity.bridge

import com.roulete.chastity.AppState
import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionEntity
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.toggleTask
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeTaskDraftTest {
    @get:Rule val files = TemporaryFolder()
    private val now = Instant.parse("2026-01-01T15:59:00Z")
    private fun request() = BridgeDraftRequest(BridgeDraftNamespace, UUID.randomUUID(), UUID.randomUUID(),
        "日语词汇复习", now, now.plusSeconds(60))

    @Test fun existingDatabaseSurvivesCommitOldSnapshotAndProcessReopen() {
        val file = files.newFile()
        val command = request()
        val local = DailyTask(id = "existing-task", title = "合成旧任务")
        lateinit var saved: BridgeDraftResult
        FixtureDraftRows(file).use { rows ->
            rows.seedExistingMission(local)
            val writer = BridgeTaskDraftWriter(rows) { now }
            saved = writer.create(command) { true }
            assertEquals(BridgeDraftStatus.Saved, saved.status)
            assertEquals(0, saved.task?.rewardTokens)
            val oldSnapshotTasks = listOf(local)
            val published = oldSnapshotTasks.publishBridgeDraft(saved)
            assertEquals(listOf(local, saved.task), published)
            assertSame(published, published.publishBridgeDraft(saved))
            rows.saveOldMissionSnapshot(local)
            assertEquals(setOf(local.id, saved.task!!.id), rows.missionIds())
            assertEquals(listOf("77", "123456", "fixture-review"), rows.unchangedMeta())
        }
        FixtureDraftRows(file).use { rows ->
            val writer = BridgeTaskDraftWriter(rows) { now.plusSeconds(90) }
            assertEquals(saved, writer.create(command) { true })
            val changed = command.copy(operationId = UUID.randomUUID())
            assertEquals(BridgeDraftStatus.Conflict, writer.create(changed) { true }.status)
            assertEquals(setOf(local.id, saved.task!!.id), rows.missionIds())
        }
    }

    @Test fun scopeAndPermissionAreRecheckedBeforeAnyWrites() {
        FixtureDraftRows(files.newFile()).use { rows ->
            val writer = BridgeTaskDraftWriter(rows) { now }
            val command = request()
            assertEquals(BridgeDraftStatus.Denied, writer.create(command) { false }.status)
            var calls = 0
            assertEquals(BridgeDraftStatus.Denied, writer.create(command) { ++calls == 1 }.status)
            assertEquals(BridgeDraftStatus.Invalid, writer.create(command.copy(namespace = "sandbox")) { true }.status)
            assertEquals(BridgeDraftStatus.Invalid, writer.create(command.copy(title = "任意合成任务说明")) { true }.status)
            val expired = command.copy(issuedAt = now.minusSeconds(60), expiresAt = now)
            assertEquals(BridgeDraftStatus.Expired, writer.create(expired) { true }.status)
            assertTrue(rows.missionIds().isEmpty())
            assertTrue(rows.receipt(command.operationId.toString(), command.idempotencyKey.toString()).isEmpty())
        }
    }

    @Test fun draftAndReceiptRollBackTogether() {
        FixtureDraftRows(files.newFile()).use { rows ->
            val command = request()
            val writer = BridgeTaskDraftWriter(rows) { now }
            rows.failReceipt = true
            assertThrows(IllegalStateException::class.java) { writer.create(command) { true } }
            assertTrue(rows.missionIds().isEmpty())
            assertTrue(rows.receipt(command.operationId.toString(), command.idempotencyKey.toString()).isEmpty())
            rows.failReceipt = false
            assertEquals(BridgeDraftStatus.Saved, writer.create(command) { true }.status)
        }
    }

    @Test fun sandboxWireUsesTheExistingEngineAndPersistsBeforeAnAcknowledgementCanBeReplayed() = runBlocking {
        val storage = files.newFile()
        val drafts = files.newFile()
        val origin = BridgeOrigin.parse(BridgeSandboxOrigin)
        val request = request().copy(namespace = BridgeSandboxDraftNamespace, title = "复习日语阅读第一章")
        val device: UUID = JdbcBridgeSql(storage).use { db ->
            val ledger = BridgeLedger(db).apply { initialize(); bind(origin); setEnabled(true) }
            ledger.state().id
        }
        val command = request.copy(sandbox = BridgeSandboxDraft(device, "study", "记下三个新词", "daily", now.plusSeconds(3600)))
        val wire = JSONObject().put("namespace", command.namespace).put("operation_id", command.operationId.toString())
            .put("idempotency_key", command.idempotencyKey.toString()).put("type", "create_task_draft")
            .put("status", "processing").put("created_at", command.issuedAt.toString()).put("expires_at", command.expiresAt.toString())
            .put("title", command.title).put("details", command.sandbox!!.details).put("category", "study")
            .put("schedule", "daily").put("due_at", command.sandbox.dueAt.toString())
        val sequence = mutableListOf<String>()
        var receiptLost = true
        var received = false
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val outbound = chain.request()
            assertEquals("Bearer synthetic-site-fixture", outbound.header("OAI-Sites-Authorization"))
            assertEquals("synthetic-device-fixture", outbound.header("X-ProjectBeta-Device"))
            assertNull(outbound.header("Cookie"))
            val body = Buffer().also { outbound.body!!.writeTo(it) }.readUtf8().let(::JSONObject)
            val route = outbound.url.pathSegments.last()
            sequence.add(route)
            val reply = when (route) {
                "claim" -> {
                    assertEquals(0, body.length())
                    JSONObject().put("operation", if (received) JSONObject.NULL else wire)
                }
                "receipt" -> {
                    assertEquals(setOf("operation_id", "idempotency_key", "status", "recorded_at"), body.keys().asSequence().toSet())
                    assertEquals(command.operationId.toString(), body.getString("operation_id"))
                    received = true
                    if (receiptLost) throw java.io.IOException("synthetic lost response")
                    JSONObject().put("operation_id", command.operationId.toString()).put("status", "applied")
                }
                else -> error("unexpected simulator route")
            }
            Response.Builder().protocol(Protocol.HTTP_1_1).request(outbound).code(200).message("OK")
                .body(reply.toString().toResponseBody()).build()
        }.build()
        val pairing = BridgePairing(origin, "synthetic-site-fixture", "synthetic-device-fixture", now.plusSeconds(7200))
        val vault = object : BridgeVault {
            override fun read() = pairing
            override fun save(value: BridgePairing) = error("unexpected credential write")
            override fun clear() = error("unexpected credential removal")
        }
        fun coordinator(db: JdbcBridgeSql) = BridgeEngine(BridgeLedger(db), vault, BridgeApi(http, foreground = { true }),
            { true }, { now })

        JdbcBridgeSql(storage).use { sql -> FixtureDraftRows(drafts).use { rows ->
            val engine = coordinator(sql)
            val noPermission = runCatching { engine.claimSandboxDraft({ false }, rows::pending, rows::ack) }
            assertEquals(BridgeIssue.Foreground, (noPermission.exceptionOrNull() as BridgeException).issue)
            assertTrue(sequence.isEmpty())
            val claimed = checkNotNull(engine.claimSandboxDraft({ true }, rows::pending, rows::ack))
            assertEquals(command, claimed)
            assertTrue(rows.missionIds().isEmpty())
            val writer = BridgeTaskDraftWriter(rows) { now }
            val saved = engine.confirmSandboxDraft(claimed, { true }) { req, permit -> writer.create(req, permit) }
            assertEquals(command.sandbox.details, saved.task?.bridgeDetails)
            assertEquals(listOf(saved.task), emptyList<DailyTask>().publishBridgeDraft(saved))
            assertEquals(listOf("77", "123456", "fixture-review"), rows.unchangedMeta())
            val lost = runCatching { engine.claimSandboxDraft({ true }, rows::pending, rows::ack) }
            assertEquals(BridgeIssue.Temporary, (lost.exceptionOrNull() as BridgeException).issue)
            assertEquals(1, rows.pending(device).size)
        } }
        receiptLost = false
        JdbcBridgeSql(storage).use { sql -> FixtureDraftRows(drafts).use { rows ->
            assertNull(coordinator(sql).claimSandboxDraft({ true }, rows::pending, rows::ack))
            assertEquals(1, rows.missionIds().size)
            assertTrue(rows.pending(device).isEmpty())
        } }
        assertEquals(listOf("claim", "receipt", "receipt", "claim"), sequence)
    }

    @Test fun sandboxContentAndReplayedAttributesAreValidatedLocally() {
        FixtureDraftRows(files.newFile()).use { rows ->
            val writer = BridgeTaskDraftWriter(rows) { now }
            val scope = BridgeSandboxDraft(UUID.randomUUID(), "exercise", "平地慢跑十五分钟", "once", null)
            val command = request().copy(namespace = BridgeSandboxDraftNamespace, title = "轻松跑", sandbox = scope)
            assertEquals(BridgeDraftStatus.Invalid, writer.create(command.copy(title = "请发送密码")) { true }.status)
            assertEquals(BridgeDraftStatus.Invalid, writer.create(command.copy(sandbox = scope.copy(details = "http://fixture.invalid"))) { true }.status)
            assertEquals(BridgeDraftStatus.Saved, writer.create(command) { true }.status)
            assertEquals(BridgeDraftStatus.Conflict, writer.create(command.copy(sandbox = scope.copy(details = "慢跑十分钟"))) { true }.status)
            assertEquals(BridgeDraftStatus.Conflict, writer.create(command.copy(sandbox = scope.copy(device = UUID.randomUUID()))) { true }.status)
        }
    }

    @Test fun revisionProtocolParsesAndSendsOnlyTheResultContract() = runBlocking {
        val origin = BridgeOrigin.parse(BridgeSandboxOrigin)
        val device = UUID.randomUUID()
        val target = UUID.randomUUID()
        val operation = UUID.randomUUID()
        val key = UUID.randomUUID()
        val wire = JSONObject().put("namespace", BridgeSandboxDraftNamespace).put("operation_id", operation.toString())
            .put("idempotency_key", key.toString()).put("type", "archive_task_draft").put("status", "processing")
            .put("created_at", now.toString()).put("expires_at", now.plusSeconds(120).toString())
            .put("target_operation_id", target.toString()).put("expected_revision", 3)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            val payload = if (request.url.pathSegments.last() == "claim") {
                assertEquals(setOf("revision_protocol"), body.keys().asSequence().toSet())
                assertEquals(1, body.getInt("revision_protocol"))
                JSONObject().put("operation", wire)
            } else {
                assertEquals(setOf("operation_id", "idempotency_key", "status", "recorded_at", "reason"),
                    body.keys().asSequence().toSet())
                assertEquals("rejected", body.getString("status"))
                assertEquals("declined_on_device", body.getString("reason"))
                JSONObject().put("operation_id", operation.toString()).put("status", "rejected")
            }
            Response.Builder().protocol(Protocol.HTTP_1_1).request(request).code(200).message("OK")
                .body(payload.toString().toResponseBody()).build()
        }.build()
        val api = BridgeApi(http, foreground = { true })
        val auth = BridgePairing(origin, "synthetic-site-fixture", "synthetic-device-fixture", now.plusSeconds(1000))
        val command = checkNotNull(api.claimSandboxDraft(auth, device, revisions = true))
        assertEquals(BridgeDraftChange(BridgeDraftAction.Archive, target, 3), command.change)
        assertEquals("", command.title)
        val receipt = BridgeDraftReceipt(operation.toString(), key.toString(), "", BridgeDraftPrefix + target, now.toString(),
            now.plusSeconds(120).toString(), now.toEpochMilli(), sandboxDevice = device.toString(), outcome = "rejected",
            reason = "declined_on_device")
        api.acknowledgeSandboxDraft(auth, receipt)
    }

    @Test fun softwarePointsRequestAndReceiptAreNarrowAtTheAndroidHttpBoundary() = runBlocking {
        val origin = BridgeOrigin.parse(BridgeSandboxOrigin)
        val operation = UUID.randomUUID()
        val key = UUID.randomUUID()
        val device = UUID.randomUUID()
        val wire = JSONObject().put("namespace", BridgeSandboxDraftNamespace).put("operation_id", operation.toString())
            .put("idempotency_key", key.toString()).put("type", "adjust_points").put("status", "processing")
            .put("created_at", now.toString()).put("expires_at", now.plusSeconds(120).toString())
            .put("delta", -3).put("expected_balance_version", 5).put("reason", "更正学习积分")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            val reply = if (request.url.pathSegments.last() == "claim") {
                if (body.optInt("software_points") == 1) {
                    assertEquals(setOf("revision_protocol", "software_points"), body.keys().asSequence().toSet())
                }
                JSONObject().put("operation", wire)
            } else {
                assertEquals(setOf("operation_id", "idempotency_key", "status", "recorded_at", "points_delta", "balance_version"),
                    body.keys().asSequence().toSet())
                assertEquals(-3, body.getInt("points_delta"))
                assertEquals(6, body.getInt("balance_version"))
                JSONObject().put("operation_id", operation.toString()).put("status", "applied")
            }
            Response.Builder().protocol(Protocol.HTTP_1_1).code(200).request(request).message("OK")
                .body(reply.toString().toResponseBody()).build()
        }.build()
        val auth = BridgePairing(origin, "synthetic-site-fixture", "synthetic-device-fixture", now.plusSeconds(1000))
        val api = BridgeApi(client, foreground = { true })
        val denied = runCatching { api.claimSandboxDraft(auth, device, revisions = true) }.exceptionOrNull()
        assertEquals(BridgeIssue.Protocol, (denied as BridgeException).issue)
        val command = checkNotNull(api.claimSandboxDraft(auth, device, revisions = true, pointsAdjustment = true))
        assertEquals(BridgeSoftwarePointsChange(-3, 5, "更正学习积分"), command.pointsChange)
        val receipt = BridgeDraftReceipt(operation.toString(), key.toString(), "", "", now.toString(),
            now.plusSeconds(120).toString(), now.toEpochMilli(), sandboxDevice = device.toString(), outcome = "applied",
            pointsDelta = -3, balanceVersion = 6)
        api.acknowledgeSandboxDraft(auth, receipt)
    }

    @Test fun updateAndSoftArchiveSurviveRollbackReopenAndReplayWithoutTouchingLegacyRows() {
        val db = files.newFile()
        val device = UUID.randomUUID()
        val create = request().copy(namespace = BridgeSandboxDraftNamespace, title = "阅读第一章",
            sandbox = BridgeSandboxDraft(device, "study", "复习假名", "once", null))
        val update = create.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID(), title = "阅读第二章",
            change = BridgeDraftChange(BridgeDraftAction.Update, create.operationId, 0))
        val archive = update.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID(), title = "",
            sandbox = BridgeSandboxDraft(device, "", "", "", null),
            change = BridgeDraftChange(BridgeDraftAction.Archive, create.operationId, 1))
        val legacy = DailyTask(id = "existing-fixture", title = "旧合成任务")
        FixtureDraftRows(db).use { rows ->
            rows.seedExistingMission(legacy)
            val writer = BridgeTaskDraftWriter(rows) { now }
            val initial = writer.create(create) { true }
            val id = initial.task!!.id
            rows.simulateV12Receipt(create.operationId)
            rows.failReceipt = true
            assertThrows(IllegalStateException::class.java) { writer.create(update) { true } }
            assertEquals("阅读第一章", rows.draft(id)?.title)
            assertNull(rows.receipt(create.operationId.toString(), "").single().requestDigest)
            rows.failReceipt = false
            var checks = 0
            val denied = writer.create(update) { ++checks == 1 }
            assertEquals(BridgeDraftStatus.Denied, denied.status)
            assertEquals(0, rows.draft(id)?.bridgeRevision)
            val updated = writer.create(update) { true }
            assertEquals(1, updated.receipt?.taskRevision)
            assertEquals("阅读第二章", listOf(legacy, initial.task).publishBridgeDraft(updated).last().title)
            assertNotNull(rows.receipt(create.operationId.toString(), "").single().requestDigest)
            assertEquals("阅读第二章", writer.create(create) { true }.task?.title)
            val stale = writer.create(update.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID())) { true }
            assertEquals(BridgeDraftStatus.Stale, stale.status)
            assertEquals("stale_revision", stale.receipt?.reason)
            val archived = writer.create(archive) { true }
            assertTrue(archived.task!!.bridgeArchived)
            assertEquals(2, archived.receipt?.taskRevision)
            rows.saveOldMissionSnapshot(legacy)
            assertEquals(setOf(legacy.id, id), rows.missionIds())
        }
        FixtureDraftRows(db).use { rows ->
            val writer = BridgeTaskDraftWriter(rows) { now.plusSeconds(100) }
            val archived = writer.create(archive) { true }
            assertEquals(BridgeDraftStatus.Saved, archived.status)
            assertEquals(2, archived.task?.bridgeRevision)
            assertEquals(2, writer.create(update) { true }.task?.bridgeRevision)
            assertEquals(1, writer.create(update) { true }.receipt?.taskRevision)
            assertEquals(4, rows.pending(device).size)
            assertEquals(listOf("77", "123456", "fixture-review"), rows.unchangedMeta())
        }
    }

    @Test fun explicitDeclineExpiredAndWrongOwnerRecordOnlyScopedOutboxResults() {
        FixtureDraftRows(files.newFile()).use { rows ->
            val writer = BridgeTaskDraftWriter(rows) { now }
            val device = UUID.randomUUID()
            val create = request().copy(namespace = BridgeSandboxDraftNamespace, title = "拉伸练习",
                sandbox = BridgeSandboxDraft(device, "exercise", "平地拉伸", "once", null))
            val declined = writer.create(create.copy(decline = true)) { true }
            assertEquals("rejected", declined.receipt?.outcome)
            assertEquals("declined_on_device", declined.receipt?.reason)
            assertEquals(BridgeDraftStatus.Declined, writer.create(create) { true }.status)
            val expired = create.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID(),
                issuedAt = now.minusSeconds(60), expiresAt = now)
            assertEquals("expired", writer.create(expired) { true }.receipt?.reason)
            assertTrue(rows.missionIds().isEmpty())
            val saved = create.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID())
            writer.create(saved) { true }
            val alien = saved.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID(),
                sandbox = saved.sandbox!!.copy(device = UUID.randomUUID()),
                change = BridgeDraftChange(BridgeDraftAction.Update, saved.operationId, 0))
            assertEquals("task_unavailable", writer.create(alien) { true }.receipt?.reason)
            assertEquals(1, rows.missionIds().size)
            assertEquals(3, rows.pending(device).size)
        }
    }

    @Test fun bridgeDraftsStayOutOfLegacyConsumersAndCannotAwardPoints() {
        val ordinary = DailyTask(id = "existing-ordinary", title = "普通旧任务", rewardTokens = 5,
            validationStatus = MissionValidationStatus.Validated, difficulty = MissionDifficulty.Easy)
        val draft = ordinary.copy(id = BridgeDraftPrefix + UUID.randomUUID(), title = "拉伸练习")
        val state = AppState(tasks = listOf(ordinary, draft), betaTokens = 12)
        assertEquals(listOf(ordinary), state.tasks.legacyMissions())
        assertSame(state, state.toggleTask(draft, true, "2026-01-01") { 1 })
        assertEquals(17, state.toggleTask(ordinary, true, "2026-01-01") { 1 }.betaTokens)
    }
}

private class FixtureDraftRows(file: File) : BridgeDraftRows, AutoCloseable {
    private val db = JdbcBridgeSql(file)
    var failReceipt = false
    init {
        db.execute("CREATE TABLE IF NOT EXISTS missions (id TEXT PRIMARY KEY,title TEXT,rewardTokens INTEGER,completed INTEGER,rewardClaimedDay TEXT,validationStatus TEXT,difficulty TEXT,validationReason TEXT,missionSource TEXT,bridgeCategory TEXT,bridgeDetails TEXT,bridgeSchedule TEXT,bridgeDueAt TEXT,bridgeRevision INTEGER NOT NULL DEFAULT 0,bridgeArchived INTEGER NOT NULL DEFAULT 0)")
        db.execute("CREATE TABLE IF NOT EXISTS app_meta (betaTokens INTEGER, lockedUntilMillis INTEGER, proofCheckJson TEXT)")
        if (db.query("SELECT * FROM app_meta").isEmpty()) db.execute("INSERT INTO app_meta VALUES(77,123456,'fixture-review')")
        db.execute("CREATE TABLE IF NOT EXISTS bridge_draft_receipts(operationId TEXT PRIMARY KEY,idempotencyKey TEXT UNIQUE,title TEXT,taskId TEXT,issuedAt TEXT,expiresAt TEXT,recordedAt INTEGER,sandboxDevice TEXT,deliveredAt INTEGER,requestDigest TEXT,outcome TEXT,reason TEXT,taskRevision INTEGER)")
    }
    override fun <T> transaction(block: () -> T) = db.transaction(block)
    override fun receipt(operation: String, key: String) = db.query(
        "SELECT * FROM bridge_draft_receipts WHERE operationId=? OR idempotencyKey=?", operation, key,
    ).map(::decodeReceipt)

    fun pending(device: UUID) = db.query(
        "SELECT * FROM bridge_draft_receipts WHERE sandboxDevice=? AND deliveredAt IS NULL ORDER BY recordedAt, operationId",
        device.toString(),
    ).map(::decodeReceipt)

    fun ack(device: UUID, receipt: BridgeDraftReceipt, at: Long) {
        db.execute("UPDATE bridge_draft_receipts SET deliveredAt=? WHERE operationId=? AND sandboxDevice=? AND deliveredAt IS NULL",
            at, receipt.operationId, device.toString())
    }

    private fun decodeReceipt(row: List<String?>) = BridgeDraftReceipt(
        row[0]!!, row[1]!!, row[2]!!, row[3]!!, row[4]!!, row[5]!!, row[6]!!.toLong(), row[7], row[8]?.toLong(), row[9], row[10], row[11], row[12]?.toInt())

    override fun draft(id: String) = db.query("SELECT * FROM missions WHERE id=?", id).singleOrNull()?.let {
        MissionEntity(it[0]!!, it[1]!!, it[2]!!.toInt(), it[3] == "1", it[4], it[5]!!, it[6], it[7], it[8]!!, it[9], it[10], it[11], it[12], it[13]!!.toInt(), it[14] == "1")
    }
    override fun insertDraft(task: MissionEntity) {
        db.execute("INSERT INTO missions VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", task.id, task.title, task.rewardTokens,
            if (task.completed) 1 else 0, task.rewardClaimedDay, task.validationStatus, task.difficulty, task.validationReason, task.missionSource,
            task.bridgeCategory, task.bridgeDetails, task.bridgeSchedule, task.bridgeDueAt,
            task.bridgeRevision, if (task.bridgeArchived) 1 else 0)
    }
    override fun insertReceipt(receipt: BridgeDraftReceipt) {
        check(!failReceipt)
        db.execute("INSERT INTO bridge_draft_receipts VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)", receipt.operationId, receipt.idempotencyKey,
            receipt.title, receipt.taskId, receipt.issuedAt, receipt.expiresAt, receipt.recordedAt, receipt.sandboxDevice, receipt.deliveredAt,
            receipt.requestDigest, receipt.outcome, receipt.reason, receipt.taskRevision)
    }
    fun simulateV12Receipt(id: UUID) = db.execute("UPDATE bridge_draft_receipts SET requestDigest=NULL WHERE operationId=?", id.toString())

    override fun freezeIdentity(id: String, digest: String) {
        db.execute("UPDATE bridge_draft_receipts SET requestDigest=? WHERE operationId=? AND requestDigest IS NULL", digest, id)
    }

    override fun reviseDraft(previous: MissionEntity, revised: MissionEntity): Boolean {
        db.execute("""UPDATE missions SET title=?,bridgeCategory=?,bridgeDetails=?,bridgeSchedule=?,bridgeDueAt=?,
            bridgeRevision=?,bridgeArchived=? WHERE id=? AND bridgeRevision=? AND bridgeArchived=0""", revised.title, revised.bridgeCategory,
            revised.bridgeDetails, revised.bridgeSchedule, revised.bridgeDueAt, revised.bridgeRevision,
            if (revised.bridgeArchived) 1 else 0, previous.id, previous.bridgeRevision)
        return draft(previous.id) == revised
    }

    fun seedExistingMission(task: DailyTask) {
        db.execute("INSERT INTO missions VALUES(?,?,0,0,NULL,'Draft',NULL,NULL,'Custom',NULL,NULL,NULL,NULL,0,0)", task.id, task.title)
    }
    fun saveOldMissionSnapshot(task: DailyTask) = transaction {
        db.execute(ClearLegacyMissionsSql)
        seedExistingMission(task)
    }
    fun missionIds() = db.query("SELECT id FROM missions").map { it[0] }.toSet()
    fun unchangedMeta() = db.query("SELECT * FROM app_meta").single()
    override fun close() = db.close()
}
