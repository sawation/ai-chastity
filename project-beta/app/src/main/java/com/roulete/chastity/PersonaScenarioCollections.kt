package com.roulete.chastity

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class LabCollectionKind(val label: String) { Development("开发"), Regression("回归"), Holdout("留出") }

internal data class LabScenarioCollection(
    val id: UUID, val parent: UUID?, val created: Long, val label: String, val kind: LabCollectionKind, val scenes: List<LabScene>,
) {
    init {
        require(label.isNotBlank() && label.length <= 80 && LabText.accepts(label)) { "集合名称无效。" }
        require(scenes.size in 1..24 && scenes.distinctBy(LabScene::id).size == scenes.size) { "集合需要 1–24 个不同场景。" }
    }

    val revisionHash get() = dialogueFingerprint(canonicalPersonaJson(JSONArray(scenes.map(LabScene::json))))
    fun lockReference() = LabCollectionRef(id, parent, kind, revisionHash)
    fun json() = JSONObject().put("id", id.toString()).put("parent", parent?.toString()).put("created", created)
        .put("label", label).put("kind", kind.name).put("scenes", JSONArray(scenes.map(LabScene::json)))
    companion object {
        fun from(row: JSONObject): LabScenarioCollection {
            val scenes = row.getJSONArray("scenes")
            return LabScenarioCollection(UUID.fromString(row.getString("id")), (row.opt("parent") as? String)?.let(UUID::fromString),
                row.getLong("created"), row.getString("label"), LabCollectionKind.valueOf(row.getString("kind")),
                List(scenes.length()) { LabScene.from(scenes.getJSONObject(it)) })
        }
    }
}

internal data class LabCollectionRef(val id: UUID, val parent: UUID?, val kind: LabCollectionKind, val hash: String) {
    fun json() = JSONObject().put("id", id.toString()).put("parent", parent?.toString()).put("kind", kind.name).put("hash", hash)
    companion object {
        fun from(row: JSONObject) = LabCollectionRef(UUID.fromString(row.getString("id")), (row.opt("parent") as? String)?.let(UUID::fromString),
            LabCollectionKind.valueOf(row.getString("kind")), row.getString("hash"))
    }
}

internal fun scenarioSeal(turns: List<String>): String = dialogueFingerprint(canonicalPersonaJson(JSONArray(turns.map(DialogueAntiSlop::fingerprint))))

/** Compare exact normalized scenario or meaningful individual turns, without semantic inference. */
internal fun likelyReused(left: List<String>, right: List<String>): Boolean {
    if (scenarioSeal(left) == scenarioSeal(right)) return true
    val marks = left.map(DialogueAntiSlop::fingerprint).filter { it.length >= 6 }.toSet()
    return right.any { DialogueAntiSlop.fingerprint(it) in marks }
}

internal fun LabExperiment.hasSharedRegression(other: LabExperiment): Boolean =
    collection?.kind != LabCollectionKind.Holdout && other.collection?.kind != LabCollectionKind.Holdout &&
        scenes.any { a -> other.scenes.any { b -> a.turns == b.turns } }

internal fun LabExperiment.regressionOutcomes(other: LabExperiment): List<LabScenarioOutcome> = scenes.mapNotNull { scene ->
    val historical = other.scenes.firstOrNull { it.turns == scene.turns } ?: return@mapNotNull null
    fun LabExperiment.score(id: String) = LabOutcomeCount(
        allSlots.count { it.scene == id }, completedRounds.count { it.slot.scene == id },
        reviews.filter { it.scene == id && it.source == PreferenceSource.LiveHuman }
            .groupingBy(LabHumanReview::verdict).eachCount(),
    )
    LabScenarioOutcome(scene.id, other.score(historical.id), score(scene.id))
}

internal data class LabOutcomeCount(val planned: Int, val completed: Int, val verdicts: Map<LabVerdict, Int>)
internal data class LabScenarioOutcome(val scene: String, val prior: LabOutcomeCount, val current: LabOutcomeCount)
