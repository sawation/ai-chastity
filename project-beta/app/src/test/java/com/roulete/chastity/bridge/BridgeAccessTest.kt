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
    private val dao = Proxy.newProxyInstance(BetalockerDao::class.java.classLoader, arrayOf(BetalockerDao::class.java)) { _, method, args ->
        when (method.name) {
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

    @Test fun automaticReviewAndCompletionNeedLocalEvidenceForExactRevisionAndDate() {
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
        assertFalse(automaticEvidence(command,listOf(valid)) { false })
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
