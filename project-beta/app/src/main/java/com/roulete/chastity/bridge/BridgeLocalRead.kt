package com.roulete.chastity.bridge

import com.roulete.chastity.BetalockerDatabase
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicReference

internal const val BridgeLocalBalanceSql = "SELECT betaTokens FROM app_meta WHERE id='state' LIMIT 1"
internal const val BridgeLocalTasksSql = """
    SELECT title,completed FROM missions
    WHERE title COLLATE BINARY IN (:titles)
        AND missionSource='Custom' AND validationStatus='Draft'
        AND rewardTokens=0 AND difficulty IS NULL
        AND rewardClaimedDay IS NULL AND validationReason IS NULL
    ORDER BY title COLLATE BINARY,id LIMIT 50
"""

/** Only the two fields projected by the DAO. No task identifier is read from Room. */
data class BridgeTaskExcerpt(val title: String, val completed: Boolean)

internal enum class BridgeOrdinaryCategory(val label: String) { Study("学习"), Exercise("运动") }

internal val BridgeOrdinaryTitles = mapOf(
    "日语词汇复习" to BridgeOrdinaryCategory.Study,
    "日语听力练习" to BridgeOrdinaryCategory.Study,
    "日语语法练习" to BridgeOrdinaryCategory.Study,
    "英语单词复习" to BridgeOrdinaryCategory.Study,
    "散步" to BridgeOrdinaryCategory.Exercise,
    "拉伸练习" to BridgeOrdinaryCategory.Exercise,
)

internal data class BridgeLocalTask(
    val alias: UUID,
    val title: String,
    val category: BridgeOrdinaryCategory,
    val completed: Boolean,
)

internal enum class BridgeLocalTransactions { IndependentProvenanceUnavailable }

internal data class BridgeLocalSnapshot(
    val observedAt: Instant,
    private val observedElapsedMillis: Long,
    private val points: Int?,
    private val tasks: List<BridgeLocalTask>,
) {
    fun isFresh(elapsedMillis: Long): Boolean = elapsedMillis - observedElapsedMillis in 0 until 30_000L

    fun getPoints(): Int? = points
    fun listPointTransactions(): BridgeLocalTransactions = BridgeLocalTransactions.IndependentProvenanceUnavailable
    fun listTasks(): List<BridgeLocalTask> = tasks
    fun getTask(alias: UUID): BridgeLocalTask? = tasks.firstOrNull { it.alias == alias }
}

internal class BridgeLocalReadGrant {
    private val owner = AtomicReference<Any?>(null)

    fun allow(): Any = Any().also(owner::set)
    fun revoke() { owner.set(null) }

    fun <T> read(ticket: Any, query: () -> T): T? {
        if (owner.get() !== ticket) return null
        val sampled = query()
        return sampled.takeIf { owner.get() === ticket }
    }
}

/** The caller supplies an already selected Room database. This adapter has SELECT queries only. */
internal class BridgeLocalReader(private val database: BetalockerDatabase) {
    fun read(now: () -> Instant, elapsedMillis: () -> Long): BridgeLocalSnapshot = database.runInTransaction(Callable {
        val dao = database.dao()
        bridgeLocalSnapshot(dao.getBridgeBalance(), dao.getBridgeTaskExcerpts(BridgeOrdinaryTitles.keys.toList()),
            now(), elapsedMillis())
    })
}

internal fun bridgeLocalSnapshot(
    balance: Int?,
    excerpts: List<BridgeTaskExcerpt>,
    now: Instant,
    elapsedMillis: Long,
): BridgeLocalSnapshot = BridgeLocalSnapshot(now, elapsedMillis, balance?.takeIf { it >= 0 },
    excerpts.mapNotNull { excerpt ->
        BridgeOrdinaryTitles[excerpt.title]?.let { category ->
            BridgeLocalTask(UUID.randomUUID(), excerpt.title, category, excerpt.completed)
        }
    })
