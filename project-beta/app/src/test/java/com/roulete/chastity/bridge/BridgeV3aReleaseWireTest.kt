package com.roulete.chastity.bridge

import com.roulete.chastity.AppMetaEntity
import com.roulete.chastity.AppState
import com.roulete.chastity.DailyTask
import com.roulete.chastity.toMetaEntity
import com.roulete.chastity.toEntity
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionValidationStatus
import java.io.Closeable
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeV3aReleaseWireTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun connectsProductionAndroidWireAndWritersToWorkerAgainstSyntheticData() = runBlocking {
        val path = System.getenv("BETA_BRIDGE_WORKER_HARNESS")
        assumeTrue("Set BETA_BRIDGE_WORKER_HARNESS to the test-android-transport.mjs path", !path.isNullOrBlank())
        var now = Instant.parse("2026-01-01T15:59:58Z")
        val origin = BridgeOrigin.parse(BridgeSandboxOrigin)
        val roomModel = FixtureRows(AppState(betaTokens = 12, lockedUntilMillis = now.toEpochMilli(),
            tasks = listOf(DailyTask(id = "existing-study-row-fixture", title = "日语阅读练习"))))
        val timer = BridgeSoftwareTimerWriter(roomModel) { now }
        val wallet = BridgeSoftwarePointsWriter(roomModel) { now }
        val task = BridgeSoftwareTaskWriter(roomModel) { now }
        val reward = BridgeSoftwareSettlementWriter(roomModel, { now }, { ZoneId.of("Asia/Shanghai") })

        JdbcBridgeSql(files.newFile()).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize(); bind(origin); setEnabled(true) }
            val device = ledger.state().id
            NodeWorker(checkNotNull(path), device, now).use { worker ->
                var active = true
                val pairing = BridgePairing(origin, "synthetic-site-fixture", "synthetic-device-fixture", now.plusSeconds(3600))
                val vault = object : BridgeVault {
                    override fun read() = pairing
                    override fun save(pairing: BridgePairing) = error("unexpected fixture credential write")
                    override fun clear() = error("unexpected fixture credential clear")
                }
                val api = BridgeApi(worker.transport(), foreground = { active })
                val engine = BridgeEngine(ledger, vault, api, { active }, { now })
                val gate = { active }

                suspend fun claim(
                    time: Boolean = false, points: Boolean = false, readTask: Boolean = false,
                    writeTasks: Set<BridgeOrdinaryTaskAction> = emptySet(), complete: Boolean = false, fetch: Boolean = true, walletRead: Boolean = false,
                ) = engine.claimSandboxDraft(gate, roomModel::pending, roomModel::markDelivered, claim = fetch,
                    timerAdjustment = time, pointsAdjustment = points, taskRead = readTask,
                    taskWrites = writeTasks, softwareCompletion = complete, walletRead = walletRead)

                suspend fun confirm(command: BridgeDraftRequest, permit: () -> Boolean = gate) =
                    engine.confirmSandboxDraft(command, permit) { request, authorized ->
                        when {
                            request.timerChange != null -> timer.adjust(request, roomModel.state, authorized)
                            request.pointsChange != null -> wallet.adjust(request, roomModel.state, authorized)
                            request.taskManagement != null -> task.run(request, roomModel.state, authorized)
                            request.batch.isNotEmpty() -> BridgeBatch(roomModel, { now }, { ZoneId.of("Asia/Shanghai") })
                                .complete(request, roomModel.state, authorized)
                            request.softwareCompletion -> reward.complete(request, roomModel.state, authorized)
                            else -> error("unexpected caller input")
                        }
                    }

                assertEquals(BridgeDraftStatus.Saved, timer.local(LocalSoftwareTimerAction.Start(1), roomModel.state) { true }.status)
                val stop = worker.queue("sandbox_adjust_timer", JSONObject().put("delta_seconds", -90)
                    .put("expected_timer_version", roomModel.state.bridgeTimerRevision)
                    .put("expected_end_millis", roomModel.state.lockedUntilMillis))
                assertNull(claim(points = true))
                val claimedStop = checkNotNull(claim(time = true))
                active = false
                val revoked = runCatching { confirm(claimedStop) }.exceptionOrNull() as BridgeException
                assertEquals(BridgeIssue.Foreground, revoked.issue)
                assertFalse(roomModel.state.lockedUntilMillis == now.toEpochMilli())
                active = true
                assertEquals(0L, confirm(checkNotNull(claim(time = true))).receipt?.timerAfterRemainingSeconds)
                claim(fetch = false)
                assertEquals(0, worker.status(stop).getInt("after_remaining_seconds"))
                assertEquals(now.toEpochMilli(), roomModel.state.lockedUntilMillis)

                val points = worker.queue("sandbox_adjust_points", JSONObject().put("delta", 2)
                    .put("expected_balance_version", 0).put("reason", "更正合成练习积分"))
                assertEquals(BridgeDraftStatus.Saved, confirm(checkNotNull(claim(points = true))).status)
                worker.loseNextReceiptResponse = true
                assertEquals(BridgeIssue.Temporary, (runCatching { claim(fetch = false) }.exceptionOrNull() as BridgeException).issue)
                assertEquals(14, roomModel.state.betaTokens)
                assertEquals("applied", worker.status(points).getString("status"))
                claim(fetch = false)
                assertEquals(1L, worker.status(points).getLong("balance_version"))
                assertTrue(roomModel.pending(device).isEmpty())
                val stale = worker.queue("sandbox_adjust_points", JSONObject().put("delta", 1)
                    .put("expected_balance_version", 0).put("reason", "旧版本更正"))
                assertEquals(BridgeDraftStatus.Stale, confirm(checkNotNull(claim(points = true))).status)
                claim(fetch = false)
                assertEquals("stale_revision", worker.status(stale).getString("reason"))

                val list = worker.queue("sandbox_list_ordinary_tasks")
                val read = checkNotNull(claim(readTask = true))
                val preview = softwareTaskReadPreview(roomModel.state.tasks, checkNotNull(read.taskManagement), device)
                assertTrue(confirm(read.copy(approvedTaskRead = softwareTaskReadStamp(preview, device))).receipt!!.taskReportSharesText)
                val readGate = runCatching { claim(fetch = false) }.exceptionOrNull() as BridgeException
                assertEquals(BridgeIssue.TaskConsent, readGate.issue)
                assertEquals("processing", worker.status(list).getString("status"))
                claim(readTask = true, fetch = false)
                val entry = worker.status(list).getJSONObject("task_report").getJSONArray("entries").getJSONObject(0)
                assertEquals("日语阅读练习", entry.getString("title"))
                assertFalse(entry.toString().contains("existing-study-row-fixture"))

                val ref = entry.getString("task_ref")
                val reviewed = worker.queue("sandbox_review_ordinary_task", JSONObject().put("task_ref", ref).put("expected_task_revision", 0))
                assertNull(claim(writeTasks = setOf(BridgeOrdinaryTaskAction.Update)))
                assertEquals(BridgeDraftStatus.Saved, confirm(checkNotNull(claim(writeTasks = setOf(BridgeOrdinaryTaskAction.Review)))).status)
                claim(fetch = false)
                assertEquals("Validated", worker.status(reviewed).getJSONObject("task_report").getJSONArray("entries")
                    .getJSONObject(0).getString("review"))

                val award = worker.queue("sandbox_complete_ordinary_task")
                val reviewedTaskId = roomModel.state.tasks.single().id
                val command = checkNotNull(claim(complete = true)).copy(selectedTask = reviewedTaskId)
                confirm(command)
                claim(fetch = false)
                assertEquals(5, worker.status(award).getInt("earned_points"))
                assertEquals(19, roomModel.state.betaTokens)
                assertTrue(roomModel.state.tasks.single().completed)
                assertNull(confirm(command).settlement)

                val duplicate = worker.queue("sandbox_complete_ordinary_task")
                roomModel.state = roomModel.state.copy(tasks = roomModel.state.tasks.map { it.copy(completed = false, rewardClaimedDay = null) })
                confirm(checkNotNull(claim(complete = true)).copy(selectedTask = reviewedTaskId))
                claim(fetch = false)
                assertEquals("task_unavailable", worker.status(duplicate).getString("reason"))
                now = now.plusSeconds(3)
                worker.clock(now)
                val tomorrow = worker.queue("sandbox_complete_ordinary_task", JSONObject().put("task_ref", ref)
                    .put("expected_task_revision", roomModel.state.tasks.single().bridgeRevision))
                confirm(checkNotNull(claim(complete = true)).copy(selectedTask = reviewedTaskId, shareCompletionBalances = true))
                val consent = runCatching { claim(fetch = false) }.exceptionOrNull() as BridgeException
                assertEquals(BridgeIssue.StateConsent, consent.issue)
                claim(fetch = false, walletRead = true)
                assertEquals(24, roomModel.state.betaTokens)
                val awarded = worker.status(tomorrow)
                assertEquals(5, awarded.getInt("earned_points"))
                assertEquals(19, awarded.getJSONObject("completion_report").getInt("before_balance"))
                assertEquals(tomorrow, awarded.getJSONObject("completion_report").getString("ledger_id"))

                val newTask = roomModel.state.tasks.single().copy(id = "template-study",
                    title = "锻炼或拉伸", missionSource = com.roulete.chastity.MissionSource.Template,
                    completed = false, rewardClaimedDay = null, bridgeRevision = 0)
                roomModel.state = roomModel.state.copy(tasks = roomModel.state.tasks + newTask)
                val batch = worker.queue("sandbox_complete_ordinary_tasks", JSONObject().put("targets", org.json.JSONArray()
                    .put(JSONObject().put("task_ref", newTask.bridgeTaskReference(device)).put("expected_task_revision", 0))
                    .put(JSONObject().put("task_ref", ref).put("expected_task_revision", 0))))
                val batchClaim = checkNotNull(claim(complete = true))
                assertEquals(2, batchClaim.batch.size)
                val result = confirm(batchClaim)
                assertEquals(1, result.settlements.size)
                worker.loseNextReceiptResponse = true
                assertTrue(runCatching { claim(fetch = false) }.exceptionOrNull() is BridgeException)
                claim(fetch = false)
                assertEquals(29, roomModel.state.betaTokens)
                val items = worker.status(batch).getJSONObject("batch_report").getJSONArray("batch")
                assertEquals(5, items.getJSONObject(0).getInt("earned_points"))
                assertEquals("stale_revision", items.getJSONObject(1).getString("reason"))
                assertTrue(confirm(batchClaim).settlements.isEmpty())
                assertTrue(roomModel.pending(device).isEmpty())

                // A v18 ordinary life action uses the same authenticated serializer and receipt queue.
                val createLife = worker.queue("sandbox_create_ordinary_task", JSONObject()
                    .put("title","整理书桌").put("category","life").put("schedule","once").put("difficulty","Easy"))
                val incoming = checkNotNull(claim(writeTasks = setOf(BridgeOrdinaryTaskAction.Create)))
                assertEquals("life",incoming.taskManagement?.content?.category)
                val life = confirm(incoming).originalTask!!.task
                assertEquals(0,life.rewardTokens)
                claim(fetch = false)
                assertEquals("applied",worker.status(createLife).getString("status"))
                val lifeRef = life.bridgeTaskReference(device)
                val reviewArgs = JSONObject().put("task_ref",lifeRef).put("expected_task_revision",0)
                val reviewLife = worker.queue("sandbox_review_ordinary_task",reviewArgs)
                val validated = confirm(checkNotNull(claim(writeTasks=setOf(BridgeOrdinaryTaskAction.Review)))).originalTask!!.task
                assertEquals(5,validated.rewardTokens)
                claim(fetch = false)
                assertEquals("applied",worker.status(reviewLife).getString("status"))
                val done = worker.queue("sandbox_complete_ordinary_task",JSONObject()
                    .put("task_ref",lifeRef).put("expected_task_revision",validated.bridgeRevision))
                val targeted = checkNotNull(claim(complete=true)).copy(selectedTask=life.id)
                assertEquals(BridgeDraftStatus.Saved,confirm(targeted).status)
                assertNull(confirm(targeted).settlement)
                claim(fetch=false)
                assertEquals(5,worker.status(done).getInt("earned_points"))
                assertEquals(34,roomModel.state.betaTokens)
                val getLife = worker.queue("sandbox_get_ordinary_task",JSONObject().put("task_ref",lifeRef))
                val get = checkNotNull(claim(readTask=true))
                val stamp = softwareTaskReadStamp(softwareTaskReadPreview(roomModel.state.tasks,get.taskManagement!!,device),device)
                confirm(get.copy(approvedTaskRead=stamp))
                claim(readTask=true,fetch=false)
                val shared = worker.status(getLife).getJSONObject("task_report").getJSONArray("entries").getJSONObject(0)
                assertEquals("life",shared.getString("category"))
                assertTrue(shared.getBoolean("completed"))

                val cancelled = worker.queue("sandbox_adjust_points", JSONObject().put("delta", 1)
                    .put("expected_balance_version", 3).put("reason", "可撤销的合成调整"))
                assertEquals("cancelled", worker.cancel(cancelled).getString("status"))
                assertNull(claim(points = true))
            }
        }
    }

    @Test fun liveLeaseWithoutPagePollingParksAskAndFinishesNextAutoAcrossReopen() = runBlocking {
        val path = System.getenv("BETA_BRIDGE_WORKER_HARNESS")
        assumeTrue(!path.isNullOrBlank())
        val now = Instant.ofEpochMilli(System.currentTimeMillis() - 2000)
        val origin = BridgeOrigin.parse(BridgeSandboxOrigin)
        val rows = FixtureRows(AppState(betaTokens = 17, tasks = listOf(
            DailyTask(id = "ordinary", title = "复习单词"),
            DailyTask(id = "life", title = "整理书桌", missionSource = com.roulete.chastity.MissionSource.Template),
            DailyTask(id = "local-only", title = "奖惩记录", bridgeCategory = "life"),
            DailyTask(id = "not-shared", title = "私聊", missionSource = com.roulete.chastity.MissionSource.Ai))))
        val records = mutableMapOf<String, BridgeAccessRow>()
        val db = files.newFile()
        val device = JdbcBridgeSql(db).use { sql ->
            BridgeLedger(sql).run { initialize(); bind(origin); state().id }
        }
        val daoType = com.roulete.chastity.BetalockerDao::class.java
        val fixture = java.lang.reflect.Proxy.newProxyInstance(daoType.classLoader, arrayOf(daoType)) { _, method, args ->
            when (method.name) {
                "getOriginalCustomMissions" -> rows.state.tasks.map { it.toEntity() }
                "businessReceipt" -> rows.receipts(args[0] as String,"").singleOrNull()
                "verifiedBridgeAward" -> rows.state.history.any { it.id == args[0] && it.pointsDelta == args[2] }
                "businessInbox" -> records.values.filter { it.id.startsWith("inbox:") && it.pairing == args[0] }
                "removeInbox" -> { records.remove(args[0]); null }
                "pendingBridgeDraftReceipts" -> rows.pending(device)
                "acknowledgeBridgeDraftReceipt" -> {
                    rows.markDelivered(device, rows.pending(device).single { it.operationId == args[0] }, args[2] as Long)
                    null
                }
                "businessRow" -> records[args[0] as String]
                "saveBusinessRow" -> (args[0] as BridgeAccessRow).let { records[it.id] = it; null }
                else -> error(method.name)
            }
        } as com.roulete.chastity.BetalockerDao
        NodeWorker(checkNotNull(path), device, now).use { worker ->
            val vault = object : BridgeVault {
                override fun read() = BridgePairing(origin, "synthetic-site-fixture", "synthetic-device-fixture", now.plusSeconds(3600))
                override fun save(pairing: BridgePairing) = error("unexpected write")
                override fun clear() = error("unexpected clear")
            }
            val api = BridgeApi(worker.transport(), now = { now }, foreground = { true })
            val peer = object : BridgePeer by api, BridgeSandboxDraftPeer by api {
                override suspend fun state(auth: BridgePairing) = BridgeRemoteState(device,100,0L,now,true)
                override suspend fun claim(auth: BridgePairing): BridgeOperation? = null
            }
            val ask = worker.queue("sandbox_list_ordinary_tasks")
            repeat(2) { round ->
                JdbcBridgeSql(db).use { sql ->
                    val ledger = BridgeLedger(sql).apply { initialize() }
                    val pair = ledger.businessPair()
                    val access = BridgeAccess(fixture,pair)
                    val client = object : BusinessQueue() {
                        override val dao = fixture
                        override fun available() = true
                        override fun <T> atomic(block: () -> T) = block()
                        override suspend fun automatic(ready: BridgeDraftRequest, gate: () -> Boolean): BridgeDraftResult {
                            val result = if (ready.softwareCompletion) {
                                check(automaticEvidence(ready,rows.state.tasks) { error("no extra task authorization") })
                                val authorized = { gate() && access.accepts(ready,ready.ticket!!,System.currentTimeMillis()) }
                                if (ready.batch.isNotEmpty()) BridgeBatch(rows,{now}).complete(ready,rows.state,authorized)
                                else BridgeSoftwareSettlementWriter(rows,{now}).complete(
                                    ready.selectOrdinaryTarget(rows.state.tasks,device),rows.state,authorized)
                            } else if (ready.taskManagement != null) {
                                val preview = softwareTaskReadPreview(rows.state.tasks,ready.taskManagement,device)
                                val stamp = softwareTaskReadStamp(preview,device)
                                BridgeSoftwareTaskWriter(rows) { now }.run(ready.copy(approvedTaskRead = stamp),rows.state,gate)
                            } else {
                                val reader = BridgeSoftwareStateReader(rows) { now }
                                val report = reader.preview(checkNotNull(ready.stateRead),device).toString()
                                reader.run(ready.copy(approvedStateRead = report),gate)
                            }
                            access.record(ready,ready.ticket!!,result.status.name)
                            return result
                        }
                    }
                    val engine = BridgeEngine(ledger,vault,peer,{true},{now},business = client)
                    assertFalse(ledger.enabled())
                    if (round == 0) {
                        fixture.saveBusinessRow(accessGrant(pair,BusinessScope.TasksRead,AccessMode.Ask,GrantTerm.Week,now.toEpochMilli()-1))
                        fixture.saveBusinessRow(accessGrant(pair,BusinessScope.PointsRead,AccessMode.Auto,GrantTerm.Week,now.toEpochMilli()-1))
                        engine.configure(BridgeSyncSettings(BridgeMode.Live,3))
                        engine.authorizeLive()
                        assertEquals(BridgeBackgroundResult.Completed,engine.syncInBackground(ledger.background().lease!!))
                        assertEquals("processing",worker.status(ask).getString("status"))
                        assertEquals("inbox:$ask",access.pending().single().id)
                    } else {
                        val stored = checkNotNull(access.restore(access.pending().single()))
                        assertFalse(stored.ticket!!.automatic)
                        assertNull(BridgeAccess(fixture,"$device:other").restore(access.pending().single()))
                        val auto = worker.queue("sandbox_get_points")
                        worker.loseNextReceiptResponse = true
                        assertEquals(BridgeBackgroundResult.Retry,engine.syncInBackground(ledger.background().lease!!))
                        assertEquals("applied",worker.status(auto).getString("status"))
                        assertEquals("processing",worker.status(ask).getString("status"))
                        assertEquals(1,rows.pending(device).size)
                        assertEquals(BridgeBackgroundResult.Completed,engine.syncInBackground(ledger.background().lease!!))
                        assertTrue(rows.pending(device).isEmpty())
                        assertEquals(1,access.pending().size)
                        engine.confirmSandboxDraft(stored.copy(decline = true),{true}) { request, gate ->
                            val result = BridgeSoftwareTaskWriter(rows) { now }.run(request,rows.state,gate)
                            assertEquals(BridgeDraftStatus.Declined,result.status)
                            access.record(request,request.ticket!!,result.status.name)
                            result
                        }
                        engine.businessExchange(client,false,{true})
                        assertEquals("rejected",worker.status(ask).getString("status"))
                        assertTrue(access.pending().isEmpty())
                        assertFalse(access.accepts(stored,stored.ticket!!,System.currentTimeMillis()))

                        // Same native list endpoint as a task query, no page, no target or filter.
                        fixture.saveBusinessRow(accessGrant(pair,BusinessScope.TasksRead,AccessMode.Auto,GrantTerm.Permanent,now.toEpochMilli()-1))
                        val tasks = worker.queue("sandbox_list_ordinary_tasks")
                        assertEquals(BridgeBackgroundResult.Completed,engine.syncInBackground(ledger.background().lease!!))
                        val answer = worker.status(tasks)
                        assertEquals("applied",answer.getString("status"))
                        val entries = answer.getJSONObject("task_report").getJSONArray("entries")
                        assertEquals(2,entries.length())
                        val categories = (0 until entries.length()).associate { i ->
                            val entry = entries.getJSONObject(i)
                            entry.getString("title") to entry.getString("category")
                        }
                        assertEquals(mapOf("复习单词" to "study","整理书桌" to "life"),categories)
                        assertFalse(answer.toString().contains("奖惩记录"))
                        assertFalse(answer.toString().contains("私聊"))
                        assertTrue(access.pending().isEmpty())
                        assertEquals("业务回执已送达",engine.view().run.businessStatus)

                        fixture.saveBusinessRow(accessGrant(pair,BusinessScope.Complete,AccessMode.Auto,
                            GrantTerm.Permanent,now.toEpochMilli()-1))
                        rows.state = rows.state.copy(lastResetDay = now.atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                            tasks = rows.state.tasks.map { if (it.id == "ordinary")
                                it.copy(validationStatus=MissionValidationStatus.Validated,difficulty=MissionDifficulty.Easy,
                                    rewardTokens=5,bridgeAcceptance="阅读两页") else it })
                        fun target(index:Int, rev:Int=0) = JSONObject().put("task_ref",rows.state.tasks[index].bridgeTaskReference(device))
                            .put("expected_task_revision",rev)
                        suspend fun sync() = engine.syncInBackground(ledger.background().lease!!)
                        val batch = worker.queue("sandbox_complete_ordinary_tasks",JSONObject().put("targets",
                            org.json.JSONArray().put(target(0)).put(target(1)).put(target(2))))
                        worker.loseNextReceiptResponse = true
                        assertEquals(BridgeBackgroundResult.Retry,sync())
                        val items = worker.status(batch).getJSONObject("batch_report").getJSONArray("batch")
                        assertEquals(5,items.getJSONObject(0).getInt("earned_points"))
                        assertEquals("复习单词",items.getJSONObject(0).getString("title"))
                        assertEquals("review_required",items.getJSONObject(1).getString("reason"))
                        assertEquals(0,items.getJSONObject(1).getInt("earned_points"))
                        assertEquals("task_unavailable",items.getJSONObject(2).getString("reason"))
                        assertFalse(items.getJSONObject(2).has("title"))
                        assertTrue(items.getJSONObject(2).isNull("revision"))
                        assertEquals(22,rows.state.betaTokens)
                        assertFalse(rows.pending(device).single().taskReportJson!!.contains("复习单词"))
                        fixture.saveBusinessRow(accessGrant(pair,BusinessScope.TasksRead,AccessMode.Deny,GrantTerm.Once,now.toEpochMilli()))
                        assertEquals(BridgeBackgroundResult.Completed,sync())
                        assertTrue(rows.pending(device).isEmpty())
                        val sameCycle = worker.queue("sandbox_complete_ordinary_task",target(0,1))
                        assertEquals(BridgeBackgroundResult.Completed,sync())
                        val failure = worker.status(sameCycle).getJSONObject("completion_report")
                        assertEquals("already_completed",failure.getString("reason"))
                        assertFalse(failure.has("title"))
                        assertEquals(22,rows.state.betaTokens)
                        rows.state = rows.state.copy(tasks=rows.state.tasks.map { if (it.id == "life")
                            it.copy(validationStatus=MissionValidationStatus.Validated,difficulty=MissionDifficulty.Medium,
                                rewardTokens=7,bridgeRevision=1) else it })
                        val single = worker.queue("sandbox_complete_ordinary_task",target(1,1))
                        assertEquals(BridgeBackgroundResult.Completed,sync())
                        assertEquals(7,worker.status(single).getInt("earned_points"))
                        assertFalse(worker.status(single).getJSONObject("completion_report").has("title"))
                        assertEquals(29,rows.state.betaTokens)
                        assertTrue(access.pending().isEmpty())
                        val old = worker.queue("sandbox_complete_ordinary_task",target(1,2))
                        val recovered = api.claimSandboxDraft(vault.read(),device,true,softwareCompletion=true)
                        assertEquals(old,recovered!!.operationId.toString())
                        assertEquals(BridgeBackgroundResult.Completed,sync())
                        assertEquals("NeedsCheck",records["call:$old"]!!.result)
                        assertEquals("processing",worker.status(old).getString("status"))
                        assertEquals(29,rows.state.betaTokens)
                    }
                }
            }
        }
    }

    private class FixtureRows(var state: AppState) :
        BridgeSoftwareTimerRows, BridgeSoftwareSettlementRows, BridgeSoftwareTaskRows, BridgeSoftwareStateRows {
        override fun pointReceipts(device: UUID, cursor: UUID?) = emptyList<BridgeDraftReceipt>()
        private val results = mutableListOf<BridgeDraftReceipt>()
        private var revision = 0L
        override fun meta() = state.toMetaEntity().copy(bridgeBalanceRevision = revision)
        override fun task(id: String) = state.tasks.singleOrNull { it.id == id }
        override fun receipts(operation: String, key: String) =
            results.filter { it.operationId == operation || it.idempotencyKey == key }
        override fun alreadyEarned(claim: String) = results.any { it.completionClaim == claim }
        override fun insertReceipt(receipt: BridgeDraftReceipt) { results += receipt }
        override fun changeTimer(before: AppMetaEntity, change: BridgeSoftwareTimerProjection) { state = change.publish(state) }
        override fun adjustBalance(before: AppMetaEntity, projection: BridgeSoftwareSettlement) {
            state = projection.publish(state)
            revision++
        }
        override fun settle(selected: DailyTask, day: String, before: AppMetaEntity, projection: BridgeSoftwareSettlement) {
            adjustBalance(before, projection)
        }
        override fun originalCustomTasks() = state.tasks
        override fun changeOriginalTask(before: AppMetaEntity, projection: BridgeSoftwareTaskProjection, new: Boolean) {
            state = projection.publish(state)
        }
        override fun <T> transaction(block: () -> T): T = block()
        fun pending(device: UUID) = results.filter { it.sandboxDevice == device.toString() && it.deliveredAt == null }
        fun markDelivered(device: UUID, receipt: BridgeDraftReceipt, at: Long) {
            val index = results.indexOfFirst { it.operationId == receipt.operationId && it.sandboxDevice == device.toString() }
            check(index >= 0)
            results[index] = results[index].copy(deliveredAt = at)
        }
    }

    private class NodeWorker(path: String, private val device: UUID, now: Instant) : Closeable {
        private val process = ProcessBuilder("node", path, device.toString(), now.toEpochMilli().toString())
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        private val writer = process.outputStream.bufferedWriter()
        private val reader = process.inputStream.bufferedReader()
        var loseNextReceiptResponse = false

        @Synchronized
        private fun exchange(message: JSONObject): JSONObject {
            writer.write(message.toString())
            writer.newLine()
            writer.flush()
            return JSONObject(checkNotNull(reader.readLine())).also { check(!it.has("fixture_error")) }
        }

        private fun tool(name: String, args: JSONObject) =
            exchange(JSONObject().put("kind", "mcp").put("name", name).put("args", args.put("namespace", BridgeSandboxDraftNamespace)))
        fun queue(name: String, args: JSONObject = JSONObject()): String =
            tool(name, args.put("device_id", device.toString()).put("idempotency_key", UUID.randomUUID().toString()))
                .also { assertEquals("pending", it.getString("status")) }.getString("operation_id")
        fun status(id: String) = tool("sandbox_get_task_draft", JSONObject().put("operation_id", id))
        fun cancel(id: String) = tool("sandbox_cancel_task_draft", JSONObject().put("operation_id", id))
        fun clock(time: Instant) {
            assertTrue(exchange(JSONObject().put("kind", "clock").put("at", time.toEpochMilli())).getBoolean("ok"))
        }

        fun transport(): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val headers = JSONObject()
            request.headers.forEach { (key, value) -> headers.put(key, value) }
            headers.put("Content-Type", checkNotNull(request.body).contentType().toString())
            val body = JSONObject(Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())
            val response = exchange(JSONObject().put("kind", "http").put("path", request.url.toString())
                .put("headers", headers).put("body", body))
            if (loseNextReceiptResponse && request.url.pathSegments.last() == "receipt") {
                loseNextReceiptResponse = false
                throw IOException("synthetic lost acknowledgement")
            }
            Response.Builder().protocol(Protocol.HTTP_1_1).request(request).code(response.getInt("status")).message("fixture")
                .body(response.getJSONObject("body").toString().toResponseBody()).build()
        }.build()

        override fun close() {
            writer.close()
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
            reader.close()
        }
    }
}
