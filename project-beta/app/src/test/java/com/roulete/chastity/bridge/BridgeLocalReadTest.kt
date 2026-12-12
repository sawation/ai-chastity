package com.roulete.chastity.bridge

import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeLocalReadTest {
    @get:Rule val folders = TemporaryFolder()
    private val now = Instant.parse("2026-01-01T01:02:03Z")

    @Test
    fun queriesProjectOnlyTheBalanceAndIndependentOrdinaryDraftExcerpts() {
        JdbcBridgeSql(folders.newFile()).use { sql ->
            sql.execute("CREATE TABLE app_meta(id TEXT PRIMARY KEY, betaTokens INTEGER, private_field TEXT)")
            sql.execute("INSERT INTO app_meta VALUES('state',77,'fixture-never-projected')")
            sql.execute("""
                CREATE TABLE missions(id TEXT PRIMARY KEY, title TEXT, completed INTEGER, missionSource TEXT, validationStatus TEXT,
                    rewardTokens INTEGER, difficulty TEXT, rewardClaimedDay TEXT, validationReason TEXT)
            """.trimIndent())
            listOf(
                listOf("arbitrary-id-1", "日语词汇复习", 1, "Custom", "Draft", 0, null, null, null),
                listOf("arbitrary-id-2", "拉伸练习", 0, "Custom", "Draft", 0, null, null, null),
                listOf("wrong-title", "日语词汇复习 合成额外内容", 0, "Custom", "Draft", 0, null, null, null),
                listOf("rewarded", "日语词汇复习", 0, "Custom", "Draft", 5, null, null, null),
                listOf("validated", "日语词汇复习", 0, "Custom", "Validated", 0, null, null, null),
                listOf("template", "日语词汇复习", 0, "Template", "Draft", 0, null, null, null),
                listOf("review-note", "拉伸练习", 0, "Custom", "Draft", 0, null, null, "fixture review"),
                listOf("past-reward", "拉伸练习", 0, "Custom", "Draft", 0, null, "2026-01-01", null),
                listOf("reviewed-difficulty", "散步", 0, "Custom", "Draft", 0, "Easy", null, null),
            ).forEach { sql.execute("INSERT INTO missions VALUES(?,?,?,?,?,?,?,?,?)", *it.toTypedArray()) }
            val priorWrites = sql.query("SELECT total_changes()")
            val titleArgs = BridgeOrdinaryTitles.keys.toTypedArray()
            val query = BridgeLocalTasksSql.replace(":titles", titleArgs.joinToString { "?" })
            val excerpts = sql.query(query, *titleArgs).map { BridgeTaskExcerpt(it[0]!!, it[1] == "1") }
            val sampledBalance = sql.query(BridgeLocalBalanceSql).single().single()?.toInt()
            val result = bridgeLocalSnapshot(sampledBalance, excerpts, now, 50L)
            assertEquals(77, result.getPoints())
            assertEquals(setOf("日语词汇复习", "拉伸练习"), result.listTasks().map { it.title }.toSet())
            val first = result.listTasks().single { it.category == BridgeOrdinaryCategory.Study }
            assertTrue(first.completed)
            assertEquals(first, result.getTask(first.alias))
            assertFalse(result.toString().contains("arbitrary-id"))
            assertEquals(BridgeLocalTransactions.IndependentProvenanceUnavailable, result.listPointTransactions())
            assertEquals(priorWrites, sql.query("SELECT total_changes()"))
        }
    }

    @Test
    fun consentIsDefaultOffAndRevocationDiscardsAnInFlightResultEvenAfterNewConsent() {
        val grant = BridgeLocalReadGrant()
        assertNull(grant.read(Any()) { error("unauthorized read") })
        val old = grant.allow()
        lateinit var new: Any
        val stale = grant.read(old) {
            grant.revoke()
            new = grant.allow()
            "old result"
        }
        assertNull(stale)
        assertNull(grant.read(old) { error("stale permit") })
        assertEquals("new result", grant.read(new) { "new result" })
        grant.revoke()
        assertNull(grant.read(new) { error("revoked permit") })
        assertNull(BridgeLocalReadGrant().read(new) { error("permit crossed pages") })
    }

    @Test
    fun projectionFailsClosedOnUnexpectedRowsAndAliasesExpireWithTheSnapshot() {
        val excerpts = listOf(BridgeTaskExcerpt("散步", false), BridgeTaskExcerpt("untrusted arbitrary text", true))
        val sampled = bridgeLocalSnapshot(-1, excerpts, now, 1_000L)
        val alias = sampled.listTasks().single().alias
        assertEquals("散步", sampled.getTask(alias)?.title)
        assertNull(sampled.getPoints())
        assertTrue(sampled.isFresh(30_999L))
        assertFalse(sampled.isFresh(31_000L))
        assertFalse(sampled.isFresh(999L))
        val refreshed = bridgeLocalSnapshot(null, excerpts, now.plusSeconds(30), 31_000L)
        assertNull(refreshed.getTask(alias))
    }
}
