package com.roulete.chastity.bridge

import java.time.Instant
import java.util.UUID

internal data class BridgeBackgroundState(
    val lease: UUID?,
    val lastAttempt: Instant?,
    val lastIssue: BridgeIssue?,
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

    fun enableBackground() {
        db.execute("UPDATE background_sync SET lease=?,last_attempt=NULL,last_issue=NULL WHERE singleton=1 AND lease IS NULL",
            UUID.randomUUID().toString())
    }

    fun disableBackground() = db.execute("UPDATE background_sync SET lease=NULL WHERE singleton=1")

    fun pauseAll() = db.transaction {
        setEnabled(false)
        disableBackground()
    }

    fun recordBackground(lease: UUID, now: Instant, issue: BridgeIssue?, stop: Boolean) {
        db.execute("UPDATE background_sync SET lease=?,last_attempt=?,last_issue=? WHERE singleton=1 AND lease=?",
            if (stop) null else lease.toString(), now.toString(), issue?.name, lease.toString())
    }

    fun bind(origin: BridgeOrigin) = db.transaction {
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
        requireForegroundConsent: Boolean = false,
    ): BridgeReceipt = db.transaction {
        if (lease != null && background().lease != lease) throw BridgeException(BridgeIssue.BackgroundDisabled)
        if (requireForegroundConsent && !enabled()) throw BridgeException(BridgeIssue.Foreground)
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
