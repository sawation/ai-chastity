package com.roulete.chastity.bridge

import com.roulete.chastity.AesPromptBodyProtection
import java.io.Closeable
import java.io.File
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgePhaseOneTest {
    @get:Rule val files = TemporaryFolder()
    private val origin = BridgeOrigin.parse(BridgeSandboxOrigin)
    private val clock = Instant.parse("2026-01-01T12:00:00Z")
    private val demoSite = "synthetic-site-fixture"
    private val demoDevice = "synthetic-device-fixture"
    private val code = "fixture-pair"

    @Test
    fun sqliteCommitsBalanceAndOutboxOnceAndPreservesAcrossRestart() {
        val file = files.newFile()
        val operation = operation(delta = 1, expected = 0)
        var id: UUID? = null
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize(); bind(origin) }
            id = ledger.state().id
            val receipt = ledger.apply(origin, operation, clock)
            assertEquals(BridgeReceiptStatus.Applied, receipt.status)
            assertEquals(101, ledger.state().points)
            assertEquals(1L, ledger.state().version)
            assertEquals(receipt, ledger.apply(origin, operation, clock.plusSeconds(600)))
            assertEquals(1, ledger.pendingCount())
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            assertEquals(id, ledger.state().id)
            assertEquals(101, ledger.state().points)
            val previous = ledger.pending(origin).single()
            assertEquals(previous, ledger.apply(origin, operation, clock))
            assertThrows(BridgeException::class.java) { ledger.apply(origin, operation.copy(delta = -1), clock) }
            assertThrows(BridgeException::class.java) { ledger.apply(origin, operation.copy(id = UUID.randomUUID()), clock) }
            assertThrows(BridgeException::class.java) {
                ledger.acknowledge(origin, previous, BridgeAck(previous.operation, previous.status, previous.version, 100), clock)
            }
            assertEquals(1, ledger.pendingCount())
            ledger.acknowledge(origin, previous, BridgeAck(previous.operation, previous.status, previous.version, previous.after), clock)
            assertEquals(0, ledger.pendingCount())
            assertFalse(ledger.last()!!.pending)
            assertEquals(101, ledger.state().points)
        }
    }

    @Test
    fun sqliteRollsBackAnInterruptedInsertAndRejectsExpiredUnsupportedOrStaleOperations() {
        val file = files.newFile()
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize(); bind(origin) }
            sql.execute("CREATE TRIGGER synthetic_failure BEFORE INSERT ON operation_record BEGIN SELECT RAISE(ABORT,'fixture'); END")
            assertThrows(SQLException::class.java) { ledger.apply(origin, operation(1, 0), clock) }
            assertEquals(100, ledger.state().points)
            assertEquals(0L, ledger.state().version)
            assertEquals(0, ledger.pendingCount())
            sql.execute("DROP TRIGGER synthetic_failure")
            val distinct = listOf(
                operation(1, 0).copy(created = clock.minusSeconds(90), expires = clock) to BridgeReceiptStatus.Expired,
                operation(2, 0) to BridgeReceiptStatus.Rejected,
                operation(1, 1) to BridgeReceiptStatus.Rejected,
                operation(1, 0).copy(type = "unsupported_fixture") to BridgeReceiptStatus.Rejected,
                operation(1, 0).copy(created = clock.plusSeconds(301), expires = clock.plusSeconds(400)) to BridgeReceiptStatus.Failed,
            )
            distinct.forEach { (item, status) ->
                val receipt = ledger.apply(origin, item, clock)
                assertEquals(status, receipt.status)
                assertEquals(100, receipt.before)
                assertEquals(100, receipt.after)
                assertEquals(0L, receipt.version)
            }
            sql.execute("UPDATE simulator SET points=0 WHERE singleton=1")
            val underflow = ledger.apply(origin, operation(-1, 0), clock)
            assertEquals(BridgeReason.Range, underflow.reason)
            assertEquals(0, ledger.state().points)
        }
    }

    @Test
    fun foregroundOutboxReplaysBeforePublishingOrClaimingAndNeverUsesRemoteBalance() : Unit = runBlocking {
        val file = files.newFile()
        val vault = MemoryVault()
        val peer = SimulatedPeer()
        var foreground = true
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = engine(ledger, vault, peer) { foreground }
            assertEquals(100, engine.view().local.points)
            assertTrue(peer.calls.isEmpty())
            assertTrue(engine.pair(origin, demoSite, code).paired)
            assertFalse(engine.view().enabled)
            engine.syncOnce()
            assertEquals(listOf("pair"), peer.calls)
            engine.allowConnection(true)
            peer.operation = operation(1, 0)
            peer.lostAck = true
            val first = engine.syncOnce()
            assertEquals(BridgeIssue.Temporary, first.issue)
            assertEquals(1, first.pending)
            assertEquals(101, first.local.points)
            assertEquals(listOf("pair", "state", "publish", "claim", "receipt"), peer.calls)
            assertEquals(1, peer.delivered.size)
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = engine(ledger, vault, peer) { foreground }
            peer.calls.clear()
            foreground = false
            assertEquals(BridgeIssue.Foreground, engine.syncOnce().issue)
            assertTrue(peer.calls.isEmpty())
            foreground = true
            val repaired = engine.syncOnce()
            assertEquals(listOf("receipt", "state", "claim"), peer.calls)
            assertEquals(0, repaired.pending)
            assertEquals(101, repaired.local.points)
            assertEquals(1, peer.delivered.size)
            peer.state = peer.state!!.copy(points = 950, version = 2)
            val conflict = engine.syncOnce()
            assertEquals(BridgeIssue.Conflict, conflict.issue)
            assertEquals(101, conflict.local.points)
            assertEquals(1L, conflict.local.version)
            assertFalse(conflict.enabled)
        }
    }

    @Test
    fun authorizationExpiryOriginPinRotationAndRevocationRespectLocalState() : Unit = runBlocking {
        val file = files.newFile()
        val vault = MemoryVault()
        val peer = SimulatedPeer()
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = engine(ledger, vault, peer) { true }
            val initial = engine.pair(origin, demoSite, code)
            engine.allowConnection(true)
            peer.authDenied = true
            val denied = engine.syncOnce()
            assertEquals(BridgeIssue.Authorization, denied.issue)
            assertFalse(denied.enabled)
            assertEquals(BridgeIssue.Authorization, engine.allowConnection(true).issue)
            peer.authDenied = false
            engine.pair(origin, demoSite, code)
            assertTrue(engine.allowConnection(true).enabled)
            val prior = vault.read()
            vault.failSave = true
            assertEquals(BridgeIssue.CredentialStore, engine.rotate().issue)
            assertSame(prior, vault.read())
            vault.failSave = false
            assertTrue(engine.rotate().paired)
            assertNotSame(prior, vault.read())
            vault.save(BridgePairing(origin, demoSite, demoDevice, clock.minusSeconds(1)))
            assertEquals(BridgeIssue.Expired, engine.allowConnection(true).issue)
            engine.pair(origin, demoSite, code)
            assertEquals(BridgeIssue.OriginPinned,
                engine.pair(BridgeOrigin.parse("https://different.invalid"), demoSite, code).issue)
            val revoked = engine.revoke()
            assertFalse(revoked.paired)
            assertFalse(revoked.enabled)
            assertEquals(initial.local.id, revoked.local.id)
            assertEquals(100, revoked.local.points)
            assertNull(vault.read())
            assertTrue("rotate" in peer.calls && "revoke" in peer.calls)
        }
    }

    @Test
    fun encryptedVaultSeparatesCredentialsFromLocalDisplayAndRejectsCorruptEnvelope() {
        val file = File(files.newFolder(), "pairing.encrypted")
        val factory = AesPromptBodyProtection { SecretKeySpec(ByteArray(32) { 13 }, "AES") }
        val vault = LocalBridgeVault(file, factory)
        val pairing = BridgePairing(origin, demoSite, demoDevice, clock)
        vault.save(pairing)
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains(demoSite))
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains(demoDevice))
        assertEquals(origin, LocalBridgeVault(file, factory).read()!!.origin)
        assertFalse(pairing.toString().contains(demoSite))
        val damaged = file.readBytes().also { it[it.lastIndex] = it.last() xorByte 1 }
        file.writeBytes(damaged)
        assertEquals(BridgeIssue.CredentialStore, assertThrows(BridgeException::class.java) { vault.read() }.issue)
    }

    @Test
    fun httpsContractUsesExactPrivateHeadersAndRejectsUnsafeOriginsRedirectsAndStatusFailures() : Unit = runBlocking {
        listOf("http://test.invalid", "https://fake@test.invalid", "https://test.invalid/path",
            "https://test.invalid?key=x", "https://test.invalid#part", "https://test.invalid\\unsafe").forEach {
            assertThrows(BridgeException::class.java) { BridgeOrigin.parse(it) }
        }
        val uuid = UUID.randomUUID()
        val op = UUID.randomUUID()
        val paths = mutableListOf<String>()
        var responseCode: Int? = null
        var visible = true
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertTrue(origin.owns(req.url))
            assertEquals("Bearer $demoSite", req.header("OAI-Sites-Authorization"))
            assertNull(req.header("Authorization"))
            assertNull(req.header("Cookie"))
            val path = req.url.encodedPath
            paths += path
            if (path.endsWith("/pair")) {
                assertEquals("POST", req.method)
                assertNull(req.header("X-ProjectBeta-Device"))
                val bytes = okio.Buffer().also { req.body!!.writeTo(it) }
                val json = JSONObject(bytes.readUtf8())
                assertEquals(setOf("code", "device_id"), json.keySetSafe())
                assertEquals(uuid.toString(), json.getString("device_id"))
            } else assertEquals(demoDevice, req.header("X-ProjectBeta-Device"))
            if (req.method == "PUT") {
                val bytes = okio.Buffer().also { req.body!!.writeTo(it) }
                assertEquals(setOf("points", "state_version"), JSONObject(bytes.readUtf8()).keySetSafe())
            }
            val grant = """{"device_id":"$uuid","device_token":"$demoDevice","expires_at":"${clock.plusSeconds(3600)}","scopes":["sync"]}"""
            val body = when (path.substringAfterLast('/')) {
                "pair", "rotate" -> grant
                "state" -> """{"protocol":1,"device_id":"$uuid","state_version":0,"points":100,"updated_at":"$clock","online":true}"""
                "claim" -> """{"operation":{"operation_id":"$op","idempotency_key":"fixture","type":"adjust_points","delta":1,"expected_state_version":0,"created_at":"$clock","expires_at":"${clock.plusSeconds(60)}","status":"processing"}}"""
                "receipt" -> """{"operation_id":"$op","status":"applied","state_version":1,"points":101}"""
                "revoke" -> """{"revoked":true}"""
                else -> """{"operation_id":"$op","status":"applied","expected_state_version":0,"delta":1}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(responseCode ?: if (path.endsWith("/pair")) 201 else 200)
                .message("Fixture").header("Location", "https://other.invalid/bridge/v1/state")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = BridgeApi(http) { visible }
        val auth = api.pair(origin, demoSite, uuid, code).credentials(origin, demoSite)
        assertEquals(100, api.state(auth)!!.points)
        assertEquals(0L, api.publish(auth, BridgeDeviceState(uuid, 100, 0, origin)).version)
        assertEquals(op, api.claim(auth)!!.id)
        assertTrue(BridgeReceipt(op, BridgeReceiptStatus.Applied, 100, 101, 1).matches(
            api.receipt(auth, BridgeReceipt(op, BridgeReceiptStatus.Applied, 100, 101, 1)),
        ))
        assertEquals(op, api.operation(auth, op).id)
        assertEquals(uuid, api.rotate(auth).device)
        api.revoke(auth)
        responseCode = 404
        assertNull(api.state(auth))
        for ((status, issue) in listOf(302 to BridgeIssue.Origin, 401 to BridgeIssue.Authorization, 403 to BridgeIssue.Authorization,
            409 to BridgeIssue.Conflict, 429 to BridgeIssue.Temporary, 503 to BridgeIssue.Temporary)) {
            responseCode = status
            val before = paths.size
            assertEquals(issue, (runCatching { api.state(auth) }.exceptionOrNull() as BridgeException).issue)
            assertEquals(before + 1, paths.size)
        }
        visible = false
        val before = paths.size
        assertEquals(BridgeIssue.Foreground, (runCatching { api.state(auth) }.exceptionOrNull() as BridgeException).issue)
        assertEquals(before, paths.size)
    }

    private fun JSONObject.keySetSafe() = keys().asSequence().toSet()
    private infix fun Byte.xorByte(mask: Int) = (toInt() xor mask).toByte()

    private fun operation(delta: Int, expected: Long) = BridgeOperation(UUID.randomUUID(), UUID.randomUUID().toString(),
        "adjust_points", delta, expected, clock.minusSeconds(1), clock.plusSeconds(60))

    private fun engine(ledger: BridgeLedger, vault: MemoryVault, peer: SimulatedPeer, foreground: () -> Boolean) =
        BridgeEngine(ledger, vault, peer, foreground, now = { clock })

    private class MemoryVault : BridgeVault {
        private var data: BridgePairing? = null
        var failSave = false
        override fun read() = data
        override fun save(pairing: BridgePairing) {
            if (failSave) throw BridgeException(BridgeIssue.CredentialStore)
            data = pairing
        }
        override fun clear() { data = null }
    }

    private inner class SimulatedPeer : BridgePeer {
        val calls = mutableListOf<String>()
        val delivered = linkedMapOf<UUID, BridgeReceipt>()
        var state: BridgeRemoteState? = null
        var operation: BridgeOperation? = null
        var lostAck = false
        var authDenied = false
        private var owner: UUID? = null

        override suspend fun pair(origin: BridgeOrigin, siteToken: String, device: UUID, code: String): BridgeDeviceGrant {
            calls += "pair"
            owner = device
            return BridgeDeviceGrant(device, clock.plusSeconds(1800), demoDevice)
        }
        override suspend fun state(auth: BridgePairing): BridgeRemoteState? {
            calls += "state"
            if (authDenied) throw BridgeException(BridgeIssue.Authorization)
            return state
        }
        override suspend fun publish(auth: BridgePairing, state: BridgeDeviceState): BridgeRemoteState {
            calls += "publish"
            return BridgeRemoteState(state.id, state.points, state.version, clock, true).also { this.state = it }
        }
        override suspend fun claim(auth: BridgePairing): BridgeOperation? {
            calls += "claim"
            return operation
        }
        override suspend fun receipt(auth: BridgePairing, receipt: BridgeReceipt): BridgeAck {
            calls += "receipt"
            val previous = delivered.putIfAbsent(receipt.operation, receipt)
            check(previous == null || previous == receipt)
            state = BridgeRemoteState(checkNotNull(owner), receipt.after, receipt.version, clock, true)
            operation = null
            if (lostAck) { lostAck = false; throw BridgeException(BridgeIssue.Temporary) }
            return BridgeAck(receipt.operation, receipt.status, receipt.version, receipt.after)
        }
        override suspend fun operation(auth: BridgePairing, id: UUID) = BridgeOperationStatus(id, "applied", 1, 0)
        override suspend fun rotate(auth: BridgePairing): BridgeDeviceGrant {
            calls += "rotate"
            return BridgeDeviceGrant(checkNotNull(owner), clock.plusSeconds(3600), "synthetic-rotated-fixture")
        }
        override suspend fun revoke(auth: BridgePairing) { calls += "revoke" }
    }
}

internal class JdbcBridgeSql(file: File) : BridgeSql, Closeable {
    private val connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").apply {
        createStatement().use { it.execute("PRAGMA foreign_keys=ON") }
    }
    override fun <T> transaction(block: () -> T): T {
        connection.autoCommit = false
        try {
            val result = block()
            connection.commit()
            return result
        } catch (failure: Throwable) {
            connection.rollback()
            throw failure
        } finally { connection.autoCommit = true }
    }
    override fun execute(sql: String, vararg args: Any?) {
        connection.prepareStatement(sql).use { query ->
            args.forEachIndexed { index, arg -> query.setObject(index + 1, arg) }
            query.executeUpdate()
        }
    }
    override fun query(sql: String, vararg args: String): List<List<String?>> =
        connection.prepareStatement(sql).use { query ->
            args.forEachIndexed { index, arg -> query.setString(index + 1, arg) }
            query.executeQuery().use { result ->
                buildList { while (result.next()) add(List(result.metaData.columnCount) { result.getString(it + 1) }) }
            }
        }
    override fun close() = connection.close()
}
