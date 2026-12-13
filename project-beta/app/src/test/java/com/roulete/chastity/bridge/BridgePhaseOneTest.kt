package com.roulete.chastity.bridge

import com.roulete.chastity.AesPromptBodyProtection
import java.io.Closeable
import java.io.File
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.yield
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
                .header("Retry-After", "120")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val meter = BridgeTrafficMeter()
        val api = BridgeApi(http, meter, now = { clock }) { visible }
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
            409 to BridgeIssue.Conflict, 429 to BridgeIssue.RateLimited, 503 to BridgeIssue.Temporary)) {
            responseCode = status
            val before = paths.size
            val failure = runCatching { api.state(auth) }.exceptionOrNull() as BridgeException
            assertEquals(issue, failure.issue)
            if (status == 429) assertEquals(clock.plusSeconds(120), failure.retryAt)
            assertEquals(before + 1, paths.size)
        }
        visible = false
        val before = paths.size
        assertEquals(BridgeIssue.Foreground, (runCatching { api.state(auth) }.exceptionOrNull() as BridgeException).issue)
        assertEquals(before, paths.size)
        val counted = meter.drain()
        assertEquals(paths.size.toLong(), counted.requests)
        assertTrue(counted.bodyBytes > 0)
        assertEquals(BridgeTraffic(), meter.drain())
    }

    @Test
    fun phaseOneUpgradeLeavesExistingBalanceAndReceiptIntactAndStartsWithNoBackgroundLease() = runBlocking {
        val file = files.newFile()
        val recorded = operation(1, 0)
        var originalId: UUID? = null
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize(); bind(origin); setEnabled(true) }
            originalId = ledger.state().id
            ledger.apply(origin, recorded, clock)
            sql.execute("DROP TABLE background_sync")
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize(); initialize() }
            val peer = SimulatedPeer()
            val view = engine(ledger, MemoryVault(), peer) { true }.view()
            assertEquals(originalId, view.local.id)
            assertEquals(101, view.local.points)
            assertEquals(1L, view.local.version)
            assertTrue(ledger.enabled())
            assertEquals(recorded.id, view.last?.receipt?.operation)
            assertEquals(recorded.expires, view.last?.expires)
            assertEquals(1, view.pending)
            assertNull(view.background.lease)
            assertTrue(peer.calls.isEmpty())
        }
    }

    @Test
    fun consentPersistsAndReceiptReplaysAfterLostAcknowledgementAndReopenBeforeAnyNewClaim() = runBlocking {
        val file = files.newFile()
        val peer = SimulatedPeer()
        val vault = MemoryVault()
        val serial = Mutex()
        var lease: UUID? = null
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val front = engine(ledger, vault, peer) { true }
            front.pair(origin, demoSite, code)
            val worker = BridgeEngine(ledger, vault, peer, { ledger.background().lease == lease }, { clock }, serial)
            assertEquals(BridgeBackgroundResult.Stopped, worker.syncInBackground(UUID.randomUUID()))
            assertEquals(listOf("pair"), peer.calls)
            val consent = front.allowBackground(true)
            assertFalse(consent.enabled)
            lease = checkNotNull(consent.background.lease)
            peer.operation = operation(1, 0)
            peer.lostAck = true
            assertEquals(BridgeBackgroundResult.Retry, worker.syncInBackground(checkNotNull(lease)))
            assertEquals(1, ledger.pendingCount())
            assertEquals(101, ledger.state().points)
            assertEquals(BridgeIssue.Temporary, ledger.background().lastIssue)
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            assertEquals(lease, ledger.background().lease)
            val worker = BridgeEngine(ledger, vault, peer, { ledger.background().lease == lease }, { clock }, serial)
            peer.calls.clear()
            assertEquals(BridgeBackgroundResult.Completed, worker.syncInBackground(checkNotNull(lease)))
            assertEquals(listOf("receipt", "state", "claim"), peer.calls)
            assertEquals(1, peer.delivered.size)
            assertEquals(1L, ledger.state().version)
            assertEquals(0, ledger.pendingCount())
            assertNull(ledger.background().lastIssue)
            assertEquals(clock, ledger.background().lastAttempt)
        }
    }

    @Test
    fun closeConsentWhileClaimIsOutstandingRejectsLateLocalWriteAndInvalidatesOldWorker() = runBlocking {
        val file = files.newFile()
        val vault = MemoryVault()
        val peer = SimulatedPeer()
        val serial = Mutex()
        val claimStarted = CompletableDeferred<Unit>()
        val claimResponse = CompletableDeferred<Unit>()
        val delayedPeer = object : BridgePeer by peer {
            override suspend fun claim(auth: BridgePairing): BridgeOperation? {
                claimStarted.complete(Unit)
                claimResponse.await()
                return peer.claim(auth)
            }
        }
        JdbcBridgeSql(file).use { frontSql ->
            JdbcBridgeSql(file).use { workerSql ->
                val frontLedger = BridgeLedger(frontSql).apply { initialize() }
                val workerLedger = BridgeLedger(workerSql).apply { initialize() }
                val front = BridgeEngine(frontLedger, vault, peer, { true }, { clock }, serial)
                front.pair(origin, demoSite, code)
                val lease = checkNotNull(front.allowBackground(true).background.lease)
                // Keep the injected request gate open to exercise the additional SQLite guard.
                val worker = BridgeEngine(workerLedger, vault, delayedPeer, { true }, { clock }, serial)
                peer.operation = operation(1, 0)
                val running = async { worker.syncInBackground(lease) }
                claimStarted.await()
                val closing = async { front.allowBackground(false) }
                yield()
                assertNull(frontLedger.background().lease)
                assertFalse(closing.isCompleted)
                claimResponse.complete(Unit)
                assertEquals(BridgeBackgroundResult.Stopped, running.await())
                assertEquals(100, closing.await().local.points)
                assertEquals(0, frontLedger.pendingCount())
                assertTrue(peer.delivered.isEmpty())
                val newer = checkNotNull(front.allowBackground(true).background.lease)
                assertNotEquals(lease, newer)
                val calls = peer.calls.toList()
                assertEquals(BridgeBackgroundResult.Stopped, worker.syncInBackground(lease))
                assertEquals(calls, peer.calls)
            }
        }
    }

    @Test
    fun foregroundAndBackgroundShareOneCriticalSectionAndOnlyCommitAnOperationOnce() = runBlocking {
        val file = files.newFile()
        val serial = Mutex()
        val peer = SimulatedPeer()
        val vault = MemoryVault()
        val inClaim = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Unit>()
        val delayed = object : BridgePeer by peer {
            override suspend fun claim(auth: BridgePairing): BridgeOperation? {
                inClaim.complete(Unit)
                reply.await()
                return peer.claim(auth)
            }
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val front = BridgeEngine(ledger, vault, peer, { true }, { clock }, serial)
            front.pair(origin, demoSite, code)
            front.allowConnection(true)
            val lease = checkNotNull(front.allowBackground(true).background.lease)
            val worker = BridgeEngine(ledger, vault, delayed, { ledger.background().lease == lease }, { clock }, serial)
            peer.operation = operation(1, 0)
            val background = async { worker.syncInBackground(lease) }
            inClaim.await()
            val foreground = async { front.syncOnce(explicit = true) }
            yield()
            assertFalse(foreground.isCompleted)
            assertEquals(listOf("pair", "state", "publish"), peer.calls)
            reply.complete(Unit)
            assertEquals(BridgeBackgroundResult.Completed, background.await())
            assertEquals(101, foreground.await().local.points)
            assertEquals(listOf("pair", "state", "publish", "claim", "receipt", "state", "claim"), peer.calls)
            assertEquals(1, peer.delivered.size)
        }
    }

    @Test
    fun authorizationFailureAndGrantExpirationStopSchedulingWithoutCallingRotate() = runBlocking {
        JdbcBridgeSql(files.newFile()).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val vault = MemoryVault()
            val peer = SimulatedPeer()
            var current = clock
            val front = BridgeEngine(ledger, vault, peer, { true }, { current })
            front.pair(origin, demoSite, code)
            front.allowConnection(true)
            val first = checkNotNull(front.allowBackground(true).background.lease)
            peer.authDenied = true
            assertEquals(BridgeBackgroundResult.Stopped, front.syncInBackground(first))
            assertNull(ledger.background().lease)
            assertEquals(BridgeIssue.Authorization, ledger.background().lastIssue)
            assertFalse(ledger.enabled())
            peer.authDenied = false
            front.pair(origin, demoSite, code)
            val second = checkNotNull(front.allowBackground(true).background.lease)
            current = clock.plusSeconds(1800)
            val before = peer.calls.toList()
            assertEquals(BridgeBackgroundResult.Stopped, front.syncInBackground(second))
            assertEquals(before, peer.calls)
            assertEquals(BridgeIssue.Expired, ledger.background().lastIssue)
            assertNull(ledger.background().lease)
            assertEquals(clock.plusSeconds(1800), front.view().expires)
            assertFalse(peer.calls.contains("rotate"))
        }
    }

    @Test
    fun aFailedRemoteRevokeStillPausesBothLocalSyncModesAndPreservesLedger() = runBlocking {
        val firstPeer = SimulatedPeer()
        val unavailable = object : BridgePeer by firstPeer {
            override suspend fun revoke(auth: BridgePairing) {
                throw BridgeException(BridgeIssue.Temporary)
            }
        }
        JdbcBridgeSql(files.newFile()).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val front = BridgeEngine(ledger, MemoryVault(), unavailable, { true }, { clock })
            front.pair(origin, demoSite, code)
            front.allowConnection(true)
            val lease = checkNotNull(front.allowBackground(true).background.lease)
            val paused = front.revoke()
            assertEquals(BridgeIssue.Temporary, paused.issue)
            assertTrue(paused.paired)
            assertFalse(paused.enabled)
            assertNull(paused.background.lease)
            val calls = firstPeer.calls.toList()
            assertEquals(BridgeBackgroundResult.Stopped, front.syncInBackground(lease))
            assertEquals(100, front.syncOnce().local.points)
            assertEquals(calls, firstPeer.calls)
        }
    }

    @Test
    fun legacyOptInBecomesSavingAndModesInvalidateThePreviousPermitWithoutLosingLedger() = runBlocking {
        val file = files.newFile()
        val vault = MemoryVault()
        val peer = SimulatedPeer()
        var oldLease: UUID? = null
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            engine(ledger, vault, peer) { true }.pair(origin, demoSite, code)
            ledger.enableBackground()
            oldLease = ledger.background().lease
            sql.execute("DROP TABLE sync_settings")
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = engine(ledger, vault, peer) { true }
            assertEquals(BridgeScheduledJob(checkNotNull(oldLease), 15), engine.scheduledJob())
            val live = engine.configure(BridgeSyncSettings(BridgeMode.Live, seconds = 3))
            assertNull(live.background.lease)
            assertNull(engine.scheduledJob())
            assertEquals(BridgeBackgroundResult.Stopped, engine.syncInBackground(checkNotNull(oldLease)))
            assertEquals(listOf("pair"), peer.calls)
            val first = checkNotNull(engine.authorizeLive().background.lease)
            assertNull(engine.scheduledJob())
            engine.stopAutomation(first)
            val second = checkNotNull(engine.authorizeLive().background.lease)
            assertNotEquals(first, second)
            engine.stopAutomation(first)
            assertEquals(second, engine.view().background.lease)
            val saving = engine.configure(BridgeSyncSettings(BridgeMode.Saving, seconds = 7200))
            assertEquals(BridgeScheduledJob(checkNotNull(saving.background.lease), 120), engine.scheduledJob())
            val manual = engine.configure(BridgeSyncSettings())
            assertNull(manual.background.lease)
            assertNull(engine.scheduledJob())
            assertEquals(100, manual.local.points)
            assertEquals(listOf("pair"), peer.calls)
            peer.operation = operation(1, 0)
            val completed = engine.syncOnce(explicit = true)
            assertFalse(completed.enabled)
            assertEquals(101, completed.local.points)
            assertEquals(1, completed.stats.successes)
        }
    }

    @Test
    fun aServerCooldownStopsBothManualAndAutomaticDispatchEvenAcrossReopen() = runBlocking {
        val file = files.newFile()
        val vault = MemoryVault()
        val peer = SimulatedPeer()
        var now = clock
        val retry = clock.plusSeconds(120)
        var shouldThrottle = true
        val throttled = object : BridgePeer by peer {
            override suspend fun state(auth: BridgePairing): BridgeRemoteState? {
                if (shouldThrottle) {
                    shouldThrottle = false
                    peer.calls += "rate-limited"
                    throw BridgeException(BridgeIssue.RateLimited, retry)
                }
                return peer.state(auth)
            }
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = BridgeEngine(ledger, vault, throttled, { true }, { now })
            engine.pair(origin, demoSite, code)
            val lease = checkNotNull(engine.configure(BridgeSyncSettings(BridgeMode.Saving)).background.lease)
            assertEquals(BridgeBackgroundResult.Retry, engine.syncInBackground(lease))
            assertEquals(retry, engine.view().retryAt)
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = BridgeEngine(ledger, vault, throttled, { true }, { now })
            val lease = checkNotNull(engine.scheduledJob()).lease
            now = retry.minusSeconds(1)
            assertEquals(BridgeIssue.RateLimited, engine.syncOnce(explicit = true).issue)
            assertEquals(BridgeBackgroundResult.Retry, engine.syncInBackground(lease))
            assertEquals(listOf("pair", "rate-limited"), peer.calls)
            assertEquals(1L, engine.view().stats.attempts)
            now = retry
            val manual = engine.syncOnce(explicit = true)
            assertNull(manual.issue)
            assertEquals(2L, manual.stats.attempts)
            assertEquals(1L, manual.stats.successes)
            assertEquals(1L, manual.stats.errors[BridgeIssue.RateLimited])
            assertEquals(listOf("pair", "rate-limited", "state", "publish", "claim"), peer.calls)
        }
    }

    @Test
    fun sandboxLongTtlUsesTheWireDeadlineIncludingTheExactExpiryBoundary() = runBlocking {
        JdbcBridgeSql(files.newFile()).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize(); bind(origin) }
            for ((index, seconds) in listOf(7_200L, 86_400L).withIndex()) {
                val expires = clock.plusSeconds(seconds)
                val item = operation(1, index.toLong()).copy(created = clock, expires = expires)
                val expired = ledger.apply(origin, item.copy(id = UUID.randomUUID(), key = "expired-$index"), expires)
                assertEquals(BridgeReceiptStatus.Expired, expired.status)
                assertEquals(index.toLong(), expired.version)
                val applied = ledger.apply(origin, item, expires.minusSeconds(1))
                assertEquals(BridgeReceiptStatus.Applied, applied.status)
                assertEquals(index + 1L, applied.version)
            }
        }
    }

    @Test
    fun appPagePreferenceSurvivesLegacyMigrationAndAutomaticModesTakePriority() = runBlocking {
        val file = files.newFile()
        val vault = MemoryVault()
        val peer = SimulatedPeer()
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = engine(ledger, vault, peer) { true }
            engine.pair(origin, demoSite, code)
            engine.allowConnection(true)
            ledger.enableBackground()
            sql.execute("DROP TABLE sync_settings")
        }
        JdbcBridgeSql(file).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = engine(ledger, vault, peer) { true }
            assertTrue(engine.view().enabled)
            assertEquals(15L, engine.scheduledJob()?.minutes)
            engine.syncOnce()
            assertEquals(listOf("pair"), peer.calls)
            engine.configure(BridgeSyncSettings(BridgeMode.Live))
            val service = checkNotNull(engine.authorizeLive().background.lease)
            engine.syncOnce(serviceRunning = { it == service })
            assertEquals(listOf("pair"), peer.calls)
            // A dormant service reservation does not suppress the visible page after system stop.
            engine.syncOnce(serviceRunning = { false })
            assertEquals(listOf("pair", "state", "publish", "claim"), peer.calls)
            assertTrue(engine.syncOnce(explicit = true).enabled)
            engine.configure(BridgeSyncSettings())
            engine.allowConnection(false)
            val before = peer.calls.toList()
            engine.syncOnce()
            assertEquals(before, peer.calls)
            assertFalse(engine.syncOnce(explicit = true).enabled)
            assertEquals(before + listOf("state", "claim"), peer.calls)
        }
    }

    @Test
    fun pausedAndResumedPageRejectsTheLateClaimFromItsPreviousVisit() = runBlocking {
        val vault = MemoryVault()
        val peer = SimulatedPeer()
        val page = BridgePageVisibility(resumed = true)
        val claimStarted = CompletableDeferred<Unit>()
        val claimResponse = CompletableDeferred<Unit>()
        val delayed = object : BridgePeer by peer {
            override suspend fun claim(auth: BridgePairing): BridgeOperation? {
                claimStarted.complete(Unit)
                claimResponse.await()
                return peer.claim(auth)
            }
        }
        JdbcBridgeSql(files.newFile()).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = BridgeEngine(ledger, vault, delayed, page::isResumed, { clock })
            engine.pair(origin, demoSite, code)
            engine.allowConnection(true)
            peer.operation = operation(1, 0)
            val visit = checkNotNull(page.current())
            val running = async { engine.syncOnce(pageResumed = { page.allows(visit) }) }
            claimStarted.await()
            page.pause()
            page.resume()
            claimResponse.complete(Unit)
            assertEquals(BridgeIssue.Foreground, running.await().issue)
            assertEquals(100, ledger.state().points)
            assertEquals(0, ledger.pendingCount())
            assertTrue(peer.delivered.isEmpty())
            val current = checkNotNull(page.current())
            assertEquals(101, engine.syncOnce(pageResumed = { page.allows(current) }).local.points)
        }
    }

    @Test
    fun appPageChecksPermissionAgainInsideTheBalanceTransaction() = runBlocking {
        val page = BridgePageVisibility(resumed = true)
        val peer = SimulatedPeer()
        val vault = MemoryVault()
        var claimReturned = false
        val wrapped = object : BridgePeer by peer {
            override suspend fun claim(auth: BridgePairing): BridgeOperation? =
                peer.claim(auth).also { claimReturned = true }
        }
        JdbcBridgeSql(files.newFile()).use { sql ->
            val pauseOnTransaction = object : BridgeSql by sql {
                override fun <T> transaction(block: () -> T): T = sql.transaction {
                    if (claimReturned) {
                        claimReturned = false
                        page.pause()
                        page.resume()
                    }
                    block()
                }
            }
            val ledger = BridgeLedger(pauseOnTransaction).apply { initialize() }
            val engine = BridgeEngine(ledger, vault, wrapped, page::isResumed, { clock })
            engine.pair(origin, demoSite, code)
            engine.allowConnection(true)
            peer.operation = operation(1, 0)
            val visit = checkNotNull(page.current())
            val result = engine.syncOnce(pageResumed = { page.allows(visit) })
            assertEquals(BridgeIssue.Foreground, result.issue)
            assertEquals(100, result.local.points)
            assertEquals(0, result.pending)
            assertTrue(peer.delivered.isEmpty())
        }
    }

    @Test
    fun appPageUsesTheSameRetryAfterAsAnExplicitSync() = runBlocking {
        val peer = SimulatedPeer()
        val vault = MemoryVault()
        var current = clock
        val retry = clock.plusSeconds(90)
        var observed = 0
        val throttled = object : BridgePeer by peer {
            override suspend fun state(auth: BridgePairing): BridgeRemoteState? {
                observed += 1
                if (observed == 1) throw BridgeException(BridgeIssue.RateLimited, retry)
                return peer.state(auth)
            }
        }
        JdbcBridgeSql(files.newFile()).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val engine = BridgeEngine(ledger, vault, throttled, { true }, { current })
            engine.pair(origin, demoSite, code)
            engine.allowConnection(true)
            assertEquals(BridgeIssue.RateLimited, engine.syncOnce(explicit = true).issue)
            assertTrue(engine.view().enabled)
            current = retry.minusSeconds(1)
            assertEquals(BridgeIssue.RateLimited, engine.syncOnce().issue)
            assertEquals(1, observed)
            current = retry
            assertNull(engine.syncOnce().issue)
            assertEquals(2, observed)
        }
    }

    private fun JSONObject.keySetSafe() = keys().asSequence().toSet()
    private infix fun Byte.xorByte(mask: Int) = (toInt() xor mask).toByte()

    private fun operation(delta: Int, expected: Long) = BridgeOperation(UUID.randomUUID(), UUID.randomUUID().toString(),
        "adjust_points", delta, expected, clock.minusSeconds(1), clock.plusSeconds(60))

    private fun engine(ledger: BridgeLedger, vault: MemoryVault, peer: SimulatedPeer, foreground: () -> Boolean) =
        BridgeEngine(ledger, vault, peer, foreground, now = { clock })

    @Test fun explicitPageForegroundServiceAndWorkerReachSameBusinessGate() = runBlocking {
        JdbcBridgeSql(files.newFile()).use { sql ->
            val ledger = BridgeLedger(sql).apply { initialize() }
            val simulated = SimulatedPeer()
            val peer = object : BridgePeer by simulated, BridgeSandboxDraftPeer by BridgeApi(foreground = { false }) {}
            val vault = MemoryVault()
            var calls = 0
            var stop = false
            val business = object : BridgeBusiness {
                override suspend fun exchange(device: UUID, generation: String, auto: Boolean, claim: Boolean, gate: () -> Boolean,
                    claimNext: suspend (Set<BusinessScope>, List<String>) -> BridgeDraftRequest?,
                    send: suspend (BridgeDraftReceipt, () -> Boolean) -> Unit): BridgeDraftRequest? {
                    assertEquals(ledger.businessPair(),generation)
                    assertTrue(auto && claim && gate())
                    if (stop) ledger.disableBackground()
                    if (gate()) calls++
                    return null
                }
            }
            val engine = BridgeEngine(ledger,vault,peer,{true},{clock},business = business)
            engine.pair(origin,demoSite,code)
            engine.allowConnection(true)
            engine.syncOnce(explicit = true)
            engine.syncOnce(pageResumed = { true })
            assertEquals(2,calls)
            engine.allowConnection(false)
            assertFalse(ledger.enabled())
            engine.syncOnce(explicit = true)
            assertEquals(3,calls)
            for (mode in listOf(BridgeMode.Live,BridgeMode.Balanced,BridgeMode.Saving)) {
                engine.configure(BridgeSyncSettings(mode))
                if (mode.usesService) engine.authorizeLive()
                assertEquals(BridgeBackgroundResult.Completed,engine.syncInBackground(ledger.background().lease!!))
            }
            assertEquals(6,calls)
            stop = true
            assertEquals(BridgeBackgroundResult.Stopped,engine.syncInBackground(ledger.background().lease!!))
            simulated.authDenied = true
            assertEquals(BridgeIssue.Authorization,engine.syncOnce(explicit = true).issue)
            assertEquals(6,calls)
        }
    }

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
