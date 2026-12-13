package com.roulete.chastity.bridge

import java.time.Instant
import java.util.UUID

internal data class BridgeBackgroundState(
    val lease: UUID?,
    val lastAttempt: Instant?,
    val lastIssue: BridgeIssue?,
)

internal data class BridgeRun(
    val checked: Instant? = null, val lastActivity: Instant? = null,
    val success: Instant? = null, val failure: Instant? = null,
    val lastError: BridgeIssue? = null, val seconds: Long? = null,
    val businessStatus: String = "尚未同步业务",
)

internal interface BridgeSql {
    fun <T> transaction(block: () -> T): T
    fun execute(sql: String, vararg args: Any?)
    fun query(sql: String, vararg args: String): List<List<String?>>
}

/** All writes target the simulator schema. The device balance and durable receipt share one transaction. */
internal class BridgeLedger(private val db: BridgeSql) {
    fun initialize() = db.transaction {
        db.execute("""
            CREATE TABLE IF NOT EXISTS simulator (singleton INTEGER PRIMARY KEY CHECK(singleton=1),
                device_id TEXT NOT NULL, points INTEGER NOT NULL CHECK(points BETWEEN 0 AND 1000000),
                version INTEGER NOT NULL CHECK(version>=0), origin TEXT, enabled INTEGER NOT NULL CHECK(enabled IN (0,1)),
                repair_required INTEGER NOT NULL DEFAULT 0 CHECK(repair_required IN (0,1)))
        """.trimIndent())
        db.execute("""
            CREATE TABLE IF NOT EXISTS operation_record (position INTEGER PRIMARY KEY AUTOINCREMENT, origin TEXT NOT NULL,
                operation_id TEXT NOT NULL, idem_key TEXT NOT NULL, operation_type TEXT NOT NULL, delta INTEGER NOT NULL,
                expected_version INTEGER NOT NULL, created TEXT NOT NULL, expires TEXT NOT NULL, status TEXT NOT NULL,
                before_points INTEGER NOT NULL, after_points INTEGER NOT NULL, resulting_version INTEGER NOT NULL,
                reason TEXT, UNIQUE(origin,operation_id), UNIQUE(origin,idem_key))
        """.trimIndent())
        db.execute("""
            CREATE TABLE IF NOT EXISTS delivered_receipt (origin TEXT NOT NULL, operation_id TEXT NOT NULL,
                acknowledged_at TEXT NOT NULL, PRIMARY KEY(origin,operation_id),
                FOREIGN KEY(origin,operation_id) REFERENCES operation_record(origin,operation_id))
        """.trimIndent())
        db.execute("""
            CREATE TABLE IF NOT EXISTS background_sync (singleton INTEGER PRIMARY KEY CHECK(singleton=1),
                lease TEXT, last_attempt TEXT, last_issue TEXT)
        """.trimIndent())
        db.execute("INSERT OR IGNORE INTO background_sync(singleton) VALUES(1)")
        db.execute("""
            CREATE TABLE IF NOT EXISTS sync_settings (singleton INTEGER PRIMARY KEY CHECK(singleton=1),
                mode TEXT NOT NULL, seconds INTEGER NOT NULL, adaptive INTEGER NOT NULL, idle_seconds INTEGER NOT NULL,
                low_battery INTEGER NOT NULL, slow_seconds INTEGER NOT NULL, retry_at TEXT)
        """.trimIndent())
        db.execute("""
            INSERT OR IGNORE INTO sync_settings(singleton,mode,seconds,adaptive,idle_seconds,low_battery,slow_seconds)
            SELECT 1, CASE WHEN lease IS NULL THEN 'Manual' ELSE 'Saving' END,
                CASE WHEN lease IS NULL THEN 0 ELSE 900 END, 1,180,25,600 FROM background_sync WHERE singleton=1
        """.trimIndent())
        db.execute("""
            CREATE TABLE IF NOT EXISTS sync_stats (result TEXT PRIMARY KEY, attempts INTEGER NOT NULL,
                elapsed_ms INTEGER NOT NULL, http_calls INTEGER NOT NULL, body_bytes INTEGER NOT NULL)
        """.trimIndent())
        db.execute("""CREATE TABLE IF NOT EXISTS business_run (id INTEGER PRIMARY KEY, checked TEXT, activity TEXT,
            success TEXT, failure TEXT, error TEXT, seconds INTEGER, status TEXT)""")
        db.execute("INSERT OR IGNORE INTO business_run(id) VALUES(1)")
        db.execute("CREATE TABLE IF NOT EXISTS business_pair (id INTEGER PRIMARY KEY, generation TEXT NOT NULL)")
        db.execute("INSERT OR IGNORE INTO business_pair VALUES (1,'legacy')")
        if (db.query("SELECT singleton FROM simulator WHERE singleton=1").isEmpty()) {
            db.execute("INSERT INTO simulator(singleton,device_id,points,version,enabled) VALUES(1,?,?,0,0)",
                UUID.randomUUID().toString(), BridgeInitialPoints)
        }
    }

    fun state(): BridgeDeviceState {
        val row = db.query("SELECT device_id,points,version,origin FROM simulator WHERE singleton=1").single()
        return BridgeDeviceState(UUID.fromString(row[0]), checkNotNull(row[1]).toInt(),
            checkNotNull(row[2]).toLong(), row[3]?.let(BridgeOrigin::parse))
    }

    fun enabled() = db.query("SELECT enabled FROM simulator WHERE singleton=1").single()[0] == "1"
    fun setEnabled(enabled: Boolean) = db.execute("UPDATE simulator SET enabled=? WHERE singleton=1", if (enabled) 1 else 0)

    fun pageAutomationAllowed(serviceRunning: (UUID?) -> Boolean): Boolean {
        val row = db.query("""
            SELECT enabled,mode,lease FROM simulator JOIN sync_settings USING(singleton)
            JOIN background_sync USING(singleton) WHERE singleton=1
        """.trimIndent()).single()
        if (row[0] != "1") return false
        val lease = row[2]?.let(UUID::fromString) ?: return true
        return when (BridgeMode.valueOf(row[1]!!)) {
            BridgeMode.Saving -> false
            BridgeMode.Live, BridgeMode.Balanced -> !serviceRunning(lease)
            BridgeMode.Manual -> true
        }
    }
    fun repairRequired() = db.query("SELECT repair_required FROM simulator WHERE singleton=1").single()[0] == "1"
    fun requireRepair() = db.transaction {
        db.execute("UPDATE simulator SET enabled=0,repair_required=1 WHERE singleton=1")
        disableBackground()
    }

    fun background(): BridgeBackgroundState {
        val row = db.query("SELECT lease,last_attempt,last_issue FROM background_sync WHERE singleton=1").single()
        return BridgeBackgroundState(row[0]?.let(UUID::fromString), row[1]?.let(Instant::parse),
            row[2]?.let(BridgeIssue::valueOf))
    }

    fun enableBackground(replaceExisting: Boolean = false) {
        db.execute("""
            UPDATE background_sync SET lease=?,last_attempt=NULL,last_issue=NULL
            WHERE singleton=1 AND (lease IS NULL OR ?=1)
        """.trimIndent(), UUID.randomUUID().toString(), if (replaceExisting) 1 else 0)
    }

    fun disableBackground(lease: UUID? = null) {
        if (lease == null) db.execute("UPDATE background_sync SET lease=NULL WHERE singleton=1")
        else db.execute("UPDATE background_sync SET lease=NULL WHERE singleton=1 AND lease=?", lease.toString())
    }

    fun settings(): BridgeSyncSettings {
        val row = db.query("SELECT mode,seconds,adaptive,idle_seconds,low_battery,slow_seconds FROM sync_settings").single()
        return BridgeSyncSettings(BridgeMode.valueOf(row[0]!!), row[1]!!.toInt(), row[2] == "1",
            row[3]!!.toInt(), row[4]!!.toInt(), row[5]!!.toInt())
    }

    fun configure(settings: BridgeSyncSettings) = db.transaction {
        disableBackground()
        db.execute("""
            UPDATE sync_settings SET mode=?,seconds=?,adaptive=?,idle_seconds=?,low_battery=?,slow_seconds=? WHERE singleton=1
        """.trimIndent(), settings.mode.name, settings.seconds, if (settings.adaptive) 1 else 0, settings.idleSeconds,
            settings.lowBattery, settings.slowSeconds)
        if (settings.mode == BridgeMode.Saving) enableBackground()
    }

    fun scheduledJob(): BridgeScheduledJob? {
        val row = db.query("""
            SELECT lease,seconds FROM background_sync JOIN sync_settings USING(singleton)
            WHERE mode='Saving' AND lease IS NOT NULL
        """.trimIndent()).singleOrNull() ?: return null
        return BridgeScheduledJob(UUID.fromString(row[0]), row[1]!!.toLong() / 60)
    }

    fun retryAt(): Instant? = db.query("SELECT retry_at FROM sync_settings").single()[0]?.let(Instant::parse)

    fun deferNetworkUntil(at: Instant) {
        if (retryAt()?.isAfter(at) != true) db.execute("UPDATE sync_settings SET retry_at=? WHERE singleton=1", at.toString())
    }

    fun recordSync(issue: BridgeIssue?, elapsedMillis: Long, traffic: BridgeTraffic) {
        val result = issue?.name ?: "success"
        db.transaction {
            db.execute("INSERT OR IGNORE INTO sync_stats(result,attempts,elapsed_ms,http_calls,body_bytes) VALUES(?,0,0,0,0)", result)
            db.execute("""
                UPDATE sync_stats SET attempts=attempts+1,elapsed_ms=elapsed_ms+?,
                    http_calls=http_calls+?,body_bytes=body_bytes+? WHERE result=?
            """.trimIndent(), elapsedMillis, traffic.requests, traffic.bodyBytes, result)
        }
    }

    fun stats(): BridgeSyncStats {
        val rows = db.query("SELECT result,attempts,elapsed_ms,http_calls,body_bytes FROM sync_stats")
        val attempts = rows.sumOf { it[1]!!.toLong() }
        val successes = rows.firstOrNull { it[0] == "success" }?.get(1)?.toLong() ?: 0L
        val mean = if (attempts == 0L) 0L else rows.sumOf { it[2]!!.toLong() } / attempts
        return BridgeSyncStats(attempts, successes, mean, rows.sumOf { it[3]!!.toLong() }, rows.sumOf { it[4]!!.toLong() },
            rows.filter { it[0] != "success" }.associate { BridgeIssue.valueOf(it[0]!!) to it[1]!!.toLong() })
    }

    fun pauseAll() = db.transaction {
        setEnabled(false)
        disableBackground()
    }

    fun recordBackground(lease: UUID, now: Instant, issue: BridgeIssue?, stop: Boolean) {
        db.execute("UPDATE background_sync SET lease=?,last_attempt=?,last_issue=? WHERE singleton=1 AND lease=?",
            if (stop) null else lease.toString(), now.toString(), issue?.name, lease.toString())
    }

    fun runStatus(): BridgeRun {
        val row = db.query("SELECT checked,activity,success,failure,error,seconds,status FROM business_run WHERE id=1").single()
        return BridgeRun(row[0]?.let(Instant::parse), row[1]?.let(Instant::parse), row[2]?.let(Instant::parse),
            row[3]?.let(Instant::parse), row[4]?.let(BridgeIssue::valueOf), row[5]?.toLong(), row[6] ?: "尚未同步业务")
    }

    fun cadence(seconds: Long?) = db.execute("UPDATE business_run SET seconds=? WHERE id=1",seconds)

    fun checkedBusiness(at: Instant, activity: Boolean, status: String) = db.execute(
        "UPDATE business_run SET checked=?,activity=COALESCE(?,activity),status=? WHERE id=1",
        at.toString(),at.toString().takeIf { activity },status)

    fun businessStatus(status: String) = db.execute("UPDATE business_run SET status=? WHERE id=1",status)

    fun finished(at: Instant, issue: BridgeIssue?) {
        if (issue == null) db.execute("UPDATE business_run SET success=? WHERE id=1",at.toString())
        else db.execute("UPDATE business_run SET failure=?,error=? WHERE id=1",at.toString(),issue.name)
    }

    fun businessPair() = state().id.toString() + ":" + db.query("SELECT generation FROM business_pair WHERE id=1").single().single()!!

    fun bind(origin: BridgeOrigin) = db.transaction {
        db.execute("INSERT OR REPLACE INTO business_run(id) VALUES(1)")
        db.execute("UPDATE business_pair SET generation=? WHERE id=1", UUID.randomUUID().toString())
        ensureOrigin(origin)
        disableBackground()
        db.execute("UPDATE simulator SET origin=?,enabled=0,repair_required=0 WHERE singleton=1", origin.value)
    }

    fun ensureOrigin(origin: BridgeOrigin) {
        val current = state().origin
        if (current != null && current != origin && pendingCount() > 0) throw BridgeException(BridgeIssue.OriginPinned)
    }

    fun pendingCount(): Int = db.query("""
        SELECT COUNT(*) FROM operation_record r LEFT JOIN delivered_receipt d
        ON d.origin=r.origin AND d.operation_id=r.operation_id WHERE d.operation_id IS NULL
    """.trimIndent()).single()[0]!!.toInt()

    fun pending(origin: BridgeOrigin): List<BridgeReceipt> = db.query("""
        SELECT r.operation_id,r.status,r.before_points,r.after_points,r.resulting_version,r.reason
        FROM operation_record r LEFT JOIN delivered_receipt d ON d.origin=r.origin AND d.operation_id=r.operation_id
        WHERE r.origin=? AND d.operation_id IS NULL ORDER BY r.position LIMIT 32
    """.trimIndent(), origin.value).map { it.asReceipt() }

    fun last(): BridgeLocalRecord? = db.query("""
        SELECT r.operation_id,r.status,r.before_points,r.after_points,r.resulting_version,r.reason,d.acknowledged_at,r.expires
        FROM operation_record r LEFT JOIN delivered_receipt d ON d.origin=r.origin AND d.operation_id=r.operation_id
        WHERE r.origin=(SELECT origin FROM simulator WHERE singleton=1)
        ORDER BY r.position DESC LIMIT 1
    """.trimIndent()).singleOrNull()?.let { BridgeLocalRecord(it.asReceipt(), it[6] == null, Instant.parse(it[7])) }

    fun apply(
        origin: BridgeOrigin,
        operation: BridgeOperation,
        now: Instant,
        lease: UUID? = null,
        permitted: () -> Boolean = { true },
    ): BridgeReceipt = db.transaction {
        if (!permitted()) throw BridgeException(BridgeIssue.Foreground)
        if (lease != null && background().lease != lease) throw BridgeException(BridgeIssue.BackgroundDisabled)
        val current = state()
        if (current.origin != origin) throw BridgeException(BridgeIssue.OriginPinned)
        val found = db.query("""
            SELECT operation_id,status,before_points,after_points,resulting_version,reason,
                idem_key,operation_type,delta,expected_version,created,expires
            FROM operation_record WHERE origin=? AND (operation_id=? OR idem_key=?)
        """.trimIndent(), origin.value, operation.id.toString(), operation.key)
        if (found.isNotEmpty()) {
            val record = found.singleOrNull() ?: throw BridgeException(BridgeIssue.Conflict)
            if (record[0] != operation.id.toString() || record[6] != operation.key || record[7] != operation.type ||
                record[8] != operation.delta.toString() || record[9] != operation.expected.toString() ||
                record[10] != operation.created.toString() || record[11] != operation.expires.toString()
            ) throw BridgeException(BridgeIssue.Conflict)
            return@transaction record.asReceipt()
        }

        val status = when {
            now >= operation.expires -> BridgeReceiptStatus.Expired to BridgeReason.Expired
            now.isBefore(operation.created.minusSeconds(300)) -> BridgeReceiptStatus.Failed to BridgeReason.Clock
            operation.type != "adjust_points" -> BridgeReceiptStatus.Rejected to BridgeReason.Unsupported
            operation.delta !in setOf(-1, 1) -> BridgeReceiptStatus.Rejected to BridgeReason.Delta
            operation.expected != current.version -> BridgeReceiptStatus.Rejected to BridgeReason.Version
            current.points + operation.delta !in 0..BridgeMaxPoints -> BridgeReceiptStatus.Rejected to BridgeReason.Range
            current.version == Long.MAX_VALUE -> BridgeReceiptStatus.Failed to BridgeReason.Limit
            else -> BridgeReceiptStatus.Applied to null
        }
        val applies = status.first == BridgeReceiptStatus.Applied
        val receipt = BridgeReceipt(operation.id, status.first, current.points,
            if (applies) current.points + operation.delta else current.points,
            if (applies) current.version + 1 else current.version, status.second)
        if (applies) db.execute("UPDATE simulator SET points=?, version=? WHERE singleton=1", receipt.after, receipt.version)
        db.execute("""
            INSERT INTO operation_record(origin,operation_id,idem_key,operation_type,delta,expected_version,created,expires,
                status,before_points,after_points,resulting_version,reason) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
        """.trimIndent(), origin.value, operation.id.toString(), operation.key, operation.type, operation.delta, operation.expected,
            operation.created.toString(), operation.expires.toString(), receipt.status.wire, receipt.before, receipt.after, receipt.version,
            receipt.reason?.wire)
        receipt
    }

    fun acknowledge(origin: BridgeOrigin, expected: BridgeReceipt, ack: BridgeAck, now: Instant) = db.transaction {
        if (!expected.matches(ack)) throw BridgeException(BridgeIssue.Conflict)
        val recorded = db.query("""
            SELECT operation_id,status,before_points,after_points,resulting_version,reason
            FROM operation_record WHERE origin=? AND operation_id=?
        """.trimIndent(), origin.value, expected.operation.toString()).singleOrNull()?.asReceipt()
        if (expected != recorded) throw BridgeException(BridgeIssue.Conflict)
        db.execute("INSERT OR IGNORE INTO delivered_receipt(origin,operation_id,acknowledged_at) VALUES(?,?,?)",
            origin.value, expected.operation.toString(), now.toString())
    }

    private fun List<String?>.asReceipt() = BridgeReceipt(UUID.fromString(this[0]),
        BridgeReceiptStatus.from(this[1]!!), this[2]!!.toInt(), this[3]!!.toInt(),
        this[4]!!.toLong(), this[5]?.let(BridgeReason::from))
}
