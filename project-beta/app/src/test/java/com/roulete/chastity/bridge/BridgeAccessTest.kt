package com.roulete.chastity.bridge

import com.roulete.chastity.BetalockerDao
import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionValidationStatus
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeAccessTest {
    @get:Rule val folder = TemporaryFolder()
    private val device = UUID.randomUUID()
    private val pair = "$device:first"
    private val now = System.currentTimeMillis() - 500
    private val scope = BusinessScope.TasksRead
    private val data = mutableMapOf<String, BridgeAccessRow>()
    private val children = mutableMapOf<String, BridgeDraftReceipt>()
    private val ledger = mutableMapOf<String,Int>()
    private val dao = Proxy.newProxyInstance(BetalockerDao::class.java.classLoader, arrayOf(BetalockerDao::class.java)) { _, method, args ->
        when (method.name) {
            "businessReceipt" -> children[args[0]]
            "verifiedBridgeAward" -> args[1] == device.toString() && ledger[args[0]] == args[2]
            "businessInbox" -> data.values.filter { it.id.startsWith("inbox:") && it.pairing == args[0] }
            "removeInbox" -> { data.remove(args[0]); null }
            "pendingBridgeDraftReceipts" -> emptyList<BridgeDraftReceipt>()
            "businessRow" -> data[args[0] as String]
            "saveBusinessRow" -> (args[0] as BridgeAccessRow).let { data[it.id] = it; null }
            else -> error(method.name)
        }
    } as BetalockerDao
    private val input = BridgeDraftRequest(BridgeSandboxDraftNamespace, UUID.randomUUID(), UUID.randomUUID(), "",
        Instant.ofEpochMilli(now), Instant.ofEpochMilli(now + 60_000),
        BridgeSandboxDraft(device,"","","",null),
        taskManagement = BridgeSoftwareTaskChange(BridgeOrdinaryTaskAction.ListTasks, null, null, null))

    @Test fun defaultsIsolationFiniteTermsAndRevocationAfterClaim() {
        val access = BridgeAccess(dao, pair)
        assertTrue(access.active(false).isEmpty())
        for (term in GrantTerm.entries) {
            val row = accessGrant(pair, scope, AccessMode.Ask, term, now)
            dao.saveBusinessRow(row)
            val ticket = BusinessTicket(pair,row.nonce,false)
            assertTrue(access.accepts(input,ticket,now))
            assertFalse(access.accepts(input,ticket.copy(automatic = true),now))
            assertFalse(access.accepts(input,ticket.copy(pair = "$device:another"),now))
            assertFalse(access.accepts(input.copy(taskManagement = null),ticket,now))
            assertFalse(access.accepts(input,ticket,now - 1))
            if (term.days > 0) {
                assertTrue(access.accepts(input,ticket,now + term.days * 86_400_000L - 1))
                assertFalse(access.accepts(input,ticket,now + term.days * 86_400_000L))
            }
            dao.saveBusinessRow(accessGrant(pair,scope,AccessMode.Deny,term,now))
            assertFalse(access.accepts(input,ticket,now))
        }
    }

    @Test fun onceConsumedByOneDecisionButIdenticalOutboxCanRecover() {
        val row = accessGrant(pair,scope,AccessMode.Auto,GrantTerm.Once,now)
        dao.saveBusinessRow(row)
        val access = BridgeAccess(dao,pair)
        val ticket = BusinessTicket(pair,row.nonce,true)
        assertTrue(access.accepts(input,ticket,now))
        access.record(input,ticket,"Waiting")
        access.pause(true)
        assertFalse(access.accepts(input,ticket,now))
        access.pause(false)
        assertTrue(access.accepts(input,ticket,now))
        access.record(input,ticket,"Saved")
        val reopened = BridgeAccess(dao,pair)
        assertTrue(reopened.active(true).isEmpty())
        assertFalse(reopened.accepts(input.copy(operationId = UUID.randomUUID()),ticket,now))
        val receipt = BridgeDraftReceipt(input.operationId.toString(),"fixture","","","","",now,
            sandboxDevice = device.toString(),taskReportSharesText = true)
        assertTrue(reopened.deliverable(receipt,true))
        assertFalse(reopened.deliverable(receipt.copy(operationId = UUID.randomUUID().toString()),true))
        assertFalse(BridgeAccess(dao,"$device:second").deliverable(receipt,false))
        dao.saveBusinessRow(accessGrant(pair,scope,AccessMode.Deny,GrantTerm.Once,now))
        assertFalse(reopened.deliverable(receipt,true))
    }

    @Test fun longGrantSurvivesRepeatedCallsButNewGrantCannotUseEarlierClaim() {
        val access = BridgeAccess(dao,pair)
        val row = accessGrant(pair,scope,AccessMode.Auto,GrantTerm.Permanent,now)
        dao.saveBusinessRow(row)
        val ticket = BusinessTicket(pair,row.nonce,true)
        repeat(3) {
            val current = input.copy(operationId = UUID.randomUUID())
            assertTrue(BridgeAccess(dao,pair).accepts(current,ticket,now + 86400000L * 365))
            access.record(current,ticket,"Saved")
        }
        access.record(input,ticket,"Waiting")
        val replacement = accessGrant(pair,scope,AccessMode.Auto,GrantTerm.Permanent,now)
        dao.saveBusinessRow(replacement)
        assertFalse(access.accepts(input,ticket,now))
        assertFalse(access.accepts(input,ticket.copy(grant = replacement.nonce),now))
    }

    @Test fun automaticReviewNeedsEvidenceButExplicitTargetedCompletionHasNoDailyGrant() {
        val task = DailyTask(id = "fixture", title = "阅读单词")
        val target = BridgeTaskCompletionTarget(task.bridgeTaskReference(device), 0)
        val review = input.copy(taskManagement = BridgeSoftwareTaskChange(BridgeOrdinaryTaskAction.Review,
            target.reference,0,null))
        assertFalse(automaticEvidence(review,listOf(task)) { false })
        assertTrue(automaticEvidence(review,listOf(task)) { true })
        assertFalse(automaticEvidence(review.copy(taskManagement = review.taskManagement!!.copy(difficulty = MissionDifficulty.Hard)),
            listOf(task)) { true })
        val valid = task.copy(validationStatus = MissionValidationStatus.Validated,difficulty = MissionDifficulty.Easy,rewardTokens = 5)
        val command = input.copy(taskManagement = null,softwareCompletion = true,batch = listOf(target))
        assertTrue(automaticEvidence(command,listOf(valid)) { false })
        assertTrue(automaticEvidence(command,listOf(valid)) { true })
        assertFalse(automaticEvidence(command.copy(batch = emptyList()),listOf(valid)) { true })
        val day = LocalDate.of(2026,1,2)
        val evidence = valid.evidenceId(device,"grant",day)
        assertNotEquals(evidence,valid.copy(bridgeRevision = 1).evidenceId(device,"grant",day))
        assertNotEquals(evidence,valid.evidenceId(device,"grant",day.plusDays(1)))
        assertNotEquals(evidence,valid.evidenceId(device,"new",day))
    }

    @Test fun realQueueOnlyDispatchesMatchingActiveAutoScope() = kotlinx.coroutines.runBlocking {
        var calls = 0
        var claims = 0
        val client = object : BusinessQueue() {
            override val dao get() = this@BridgeAccessTest.dao
            override fun available() = true
            override fun <T> atomic(block: () -> T) = block()
            override suspend fun automatic(ready: BridgeDraftRequest, gate: () -> Boolean): BridgeDraftResult {
                assertTrue(gate())
                assertTrue(ready.ticket!!.automatic)
                calls++
                return BridgeDraftResult(BridgeDraftStatus.Saved,
                    BridgeDraftReceipt(ready.operationId.toString(),"fixture","","","","",now))
            }
        }
        suspend fun poll(background: Boolean, duringClaim: () -> Unit = {}) =
            client.exchange(device,pair,background,true,{true},{ scopes, _ ->
                assertEquals(setOf(scope),scopes)
                claims++
                duringClaim()
                input.copy(operationId = UUID.randomUUID())
            },{ _,_ -> error("no outbox in fixture") })
        assertNull(poll(true))
        dao.saveBusinessRow(accessGrant(pair,scope,AccessMode.Ask,GrantTerm.Week,now))
        assertFalse(poll(true)!!.ticket!!.automatic)
        assertEquals(1,claims)
        assertFalse(poll(false)!!.ticket!!.automatic)
        assertEquals(0,calls)
        dao.saveBusinessRow(accessGrant(pair,scope,AccessMode.Auto,GrantTerm.Day,now))
        assertNull(poll(true))
        assertNull(poll(false))
        assertEquals(2,calls)
        val access = BridgeAccess(dao,pair)
        assertFalse(poll(true) { access.pause(true) }!!.ticket!!.automatic)
        access.pause(false)
        assertNull(poll(true) { dao.saveBusinessRow(accessGrant(pair,scope,AccessMode.Deny,GrantTerm.Once,now)) })
        assertEquals(2,calls)
    }

    @Test fun oldWaitingMarkerGetsBodyOnlyForOriginalGrantAndRevocationScrubsIt() = kotlinx.coroutines.runBlocking {
        val access = BridgeAccess(dao,pair)
        val ask = accessGrant(pair,scope,AccessMode.Ask,GrantTerm.Permanent,now)
        dao.saveBusinessRow(ask)
        val ticket = BusinessTicket(pair,ask.nonce,false)
        access.record(input,ticket,"Waiting")
        assertTrue(access.pending().isEmpty())
        val wire = org.json.JSONObject().put("type","manage_ordinary_task").put("task_action","list")
            .put("operation_id",input.operationId).put("idempotency_key",input.idempotencyKey)
            .put("created_at",input.issuedAt).put("expires_at",input.expiresAt)
            .put("namespace",input.namespace).put("status","processing").toString()
        val client = object : BusinessQueue() {
            override val dao = this@BridgeAccessTest.dao
            override fun available() = true
            override fun <T> atomic(block: () -> T) = block()
            override suspend fun automatic(ready: BridgeDraftRequest, gate: () -> Boolean): BridgeDraftResult =
                error("never auto-complete a previous confirmation")
        }
        suspend fun poll() = client.exchange(device,pair,true,true,{true},{ _,held ->
            if (input.operationId.toString() in held) null else input.copy(wire = wire)
        },{ _,_ -> error("no automatic receipts") })
        assertEquals(input.operationId,poll()?.operationId)
        val entry = access.pending().single()
        assertEquals(input.operationId,access.restore(entry)?.operationId)
        dao.saveBusinessRow(accessGrant(pair,scope,AccessMode.Auto,GrantTerm.Permanent,now))
        assertNull(poll())
        assertNull(access.restore(entry))
        assertEquals("",dao.businessInbox(pair).single().result)
        assertEquals("Revoked",dao.businessRow("call:${input.operationId}")?.result)
        access.expireInbox(input.expiresAt.toEpochMilli())
        assertTrue(dao.businessInbox(pair).isEmpty())
    }

    @Test fun effectiveConfigIsScopedAndNeverInferredFromDraftOrLastCall() {
        val scope = BusinessScope.Complete
        val access = BridgeAccess(dao,pair)
        val old = accessGrant(pair,scope,AccessMode.Ask,GrantTerm.Once,now)
        dao.saveBusinessRow(old.copy(id="call:old",result="Revoked"))
        val grant = accessGrant(pair,scope,AccessMode.Auto,GrantTerm.Permanent,now)
        dao.saveBusinessRow(grant)
        val saved = access.configuration(scope,now)
        assertEquals("范围内自动 · 直到撤销",saved.label)
        val draft = saved.draft().copy(mode=AccessMode.Ask,term=GrantTerm.Once)
        assertNotEquals(draft,BridgeAccess(dao,pair).configuration(scope,now+86400000L).draft())
        assertTrue(scope in access.active(true))
        access.pause(true)
        assertTrue(access.configuration(scope,now).label.contains("已暂停"))
        assertFalse(scope in access.active(true))
        access.pause(false)
        assertFalse(BridgeAccess(dao,"$device:second").configuration(scope,now).available)
        dao.saveBusinessRow(accessGrant(pair,scope,draft.mode,draft.term,now))
        assertEquals(draft,access.configuration(scope,now).draft())
        assertFalse(scope in access.active(true))
        dao.saveBusinessRow(accessGrant(pair,scope,AccessMode.Deny,GrantTerm.Once,now))
        assertFalse(access.configuration(scope,now).available)
        assertFalse(scope in access.active(false))
    }

    @Test fun oldCompletionInboxRequiresOriginalDecisionAndOrphansAreNeverRun() = kotlinx.coroutines.runBlocking {
        val access = BridgeAccess(dao,pair)
        val grant = accessGrant(pair,BusinessScope.Complete,AccessMode.Auto,GrantTerm.Permanent,now-1)
        dao.saveBusinessRow(grant)
        val ticket = BusinessTicket(pair,grant.nonce,false)
        val ref = "a".repeat(64)
        val wire = org.json.JSONObject().put("type","complete_ordinary_task")
            .put("task_ref",ref).put("expected_task_revision",1)
            .put("operation_id",input.operationId).put("idempotency_key",input.idempotencyKey)
            .put("created_at",input.issuedAt).put("expires_at",input.expiresAt)
            .put("namespace",input.namespace).put("status","processing").toString()
        val command = input.copy(wire=wire,softwareCompletion=true,taskManagement=null,
            completionTarget=BridgeTaskCompletionTarget(ref,1))
        access.record(command,ticket,"Waiting")
        val reopened = BridgeAccess(dao,pair)
        val restored = checkNotNull(reopened.restore(reopened.pending().single()))
        assertFalse(restored.ticket!!.automatic)
        assertFalse(reopened.accepts(restored,ticket.copy(automatic=true),now))
        val orphan = command.copy(operationId=UUID.randomUUID(),wire=null)
        access.record(orphan,ticket,"Waiting")
        val client = object : BusinessQueue() {
            override val dao = this@BridgeAccessTest.dao
            override fun available() = true
            override fun <T> atomic(block: () -> T) = block()
            override suspend fun automatic(ready: BridgeDraftRequest, gate: () -> Boolean): BridgeDraftResult =
                error("old operation cannot run")
        }
        assertNull(client.exchange(device,pair,true,true,{true},{ _,held ->
            assertTrue(command.operationId.toString() in held)
            orphan
        },{_,_->error("no synthetic receipt")}))
        assertEquals("NeedsCheck",data["call:${orphan.operationId}"]?.result)
        assertEquals(1,access.pending().size)
        val once = accessGrant(pair,BusinessScope.Complete,AccessMode.Ask,GrantTerm.Once,now)
        dao.saveBusinessRow(once)
        reopened.expireInbox(now)
        assertTrue(reopened.pending().isEmpty())
        val fresh = command.copy(operationId=UUID.randomUUID())
        access.record(fresh,ticket.copy(grant=once.nonce),"Declined")
        assertEquals("已用完",reopened.configuration(BusinessScope.Complete,now).label)
        assertFalse(BusinessScope.Complete in reopened.active(false))
    }

    @Test fun v18BatchReplayNeedsOriginalChildAndLedgerWithoutRegeneratingAnyAward() {
        val access = BridgeAccess(dao,pair)
        val id = UUID.randomUUID().toString()
        val reference = "b".repeat(64)
        val child = org.json.JSONObject().put("ledger_id",id).put("task_ref",reference)
            .put("revision",4).put("completed",true)
        val saved = BridgeDraftReceipt(id,"key","","","start","end",now,device.toString(),deliveredAt=now,
            outcome="applied",earnedPoints=5,taskReportJson=child.toString())
        val items = org.json.JSONArray().put(child.put("expected_task_revision",3).put("status","applied")
            .put("earned_points",5)).put(org.json.JSONObject().put("status","failed").put("reason","task_unavailable"))
        val parent = BridgeDraftReceipt("batch-op","key2","","","start","end",now,device.toString(),
            requestDigest="batch:synthetic",outcome="applied",taskReportJson=org.json.JSONObject().put("batch",items).toString())
        assertFalse(access.ledgerMatches(parent))
        children[id] = saved
        assertFalse(access.ledgerMatches(parent))
        ledger[id] = 5
        assertTrue(BridgeAccess(dao,pair).ledgerMatches(parent))
        assertFalse(access.ledgerMatches(parent.copy(recordedAt=now+1)))
        children[id] = saved.copy(taskReportJson=child.put("task_ref","c".repeat(64)).toString())
        assertFalse(access.ledgerMatches(parent))
        assertEquals(mapOf(id to 5),ledger)
    }

    @Test fun onceAutomaticCompletionGrantCannotRepeatAndRevocationBlocksCommit() {
        val scope = BusinessScope.Complete
        val access = BridgeAccess(dao,pair)
        val grant = accessGrant(pair,scope,AccessMode.Auto,GrantTerm.Once,now)
        dao.saveBusinessRow(grant)
        val ticket = BusinessTicket(pair,grant.nonce,true)
        val command = input.copy(softwareCompletion=true,taskManagement=null,
            batch=listOf(BridgeTaskCompletionTarget("a".repeat(64),0)))
        assertTrue(access.accepts(command,ticket,now))
        dao.saveBusinessRow(grant.copy(id="call:${command.operationId}",result="Executing"))
        assertTrue(access.accepts(command,ticket,now))
        dao.saveBusinessRow(accessGrant(pair,scope,AccessMode.Deny,GrantTerm.Once,now))
        assertFalse(access.accepts(command,ticket,now))
        val replacement = accessGrant(pair,scope,AccessMode.Auto,GrantTerm.Once,now)
        dao.saveBusinessRow(replacement)
        val newTicket = ticket.copy(grant=replacement.nonce)
        assertFalse(access.accepts(command,newTicket,now))
        val fresh = command.copy(operationId=UUID.randomUUID())
        assertTrue(access.accepts(fresh,newTicket,now))
        access.record(fresh,newTicket,"Partial")
        assertFalse(BridgeAccess(dao,pair).accepts(fresh.copy(operationId=UUID.randomUUID()),newTicket,now))
    }

    @Test fun diagnosisMatchesSharedTaskSelectionWithoutExposingTaskText() {
        val base = DailyTask(id = "study-1",title = "日语阅读")
        val eligible = listOf(base,base.copy(id="daily",missionSource=com.roulete.chastity.MissionSource.Daily),
            base.copy(id="template",missionSource=com.roulete.chastity.MissionSource.Template,bridgeSchedule="once",completed=true),
            base.copy(id="custom",title="N1",bridgeCategory="study"))
        val excluded = listOf(base.copy(id="ai",missionSource=com.roulete.chastity.MissionSource.Ai),
            base.copy(id="unclear",title="明日计划"),base.copy(id="private",title="私密记录"))
        assertTrue(eligible.all { taskExclusionLabel(it).startsWith("可查") })
        assertTrue(excluded.none { taskExclusionLabel(it).startsWith("可查") })
        val preview = softwareTaskReadPreview(eligible + excluded, input.taskManagement!!, device)
        assertEquals(eligible.toSet(),preview.toSet())
        assertTrue((eligible + excluded).none { taskExclusionLabel(it).contains(it.title) })
    }

    @Test fun ledgerPairGenerationPersistsWhileModesChangeAndRotatesOnNewBinding() {
        val file = folder.newFile()
        val origin = BridgeOrigin.parse(BridgeSandboxOrigin)
        val first = JdbcBridgeSql(file).use { db ->
            BridgeLedger(db).run { initialize(); bind(origin); businessPair() }
        }
        JdbcBridgeSql(file).use { db ->
            val ledger = BridgeLedger(db).apply { initialize() }
            for (mode in BridgeMode.entries) {
                ledger.configure(BridgeSyncSettings(mode))
                assertEquals(first,ledger.businessPair())
            }
            ledger.bind(origin)
            assertNotEquals(first, ledger.businessPair())
        }
    }
}
