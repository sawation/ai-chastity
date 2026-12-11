package com.roulete.chastity

import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal enum class LabVerdict(val label: String) { Best("最佳"), Mixed("混合"), Unsatisfied("全部不满"), Skip("跳过"), Unrated("未评分") }
internal enum class LabMark(val label: String) { Like("赞"), Dislike("踩"), Neutral("中立") }
internal val LabProblemTags = listOf("助手腔", "不符合人设", "口语生硬", "接梗失败", "关系不连贯", "主动性不足", "过度安慰", "说教", "话题中断", "忽略前文", "措辞重复", "回复过长", "事实错误")

internal data class LabHumanReview(
    val scene: String, val turn: Int?, val verdict: LabVerdict,
    val best: Int?, val notes: String, val rewrite: String, val marks: Map<String, LabMark>,
    val repeat: Int = 0, val tags: Set<String> = emptySet(), val customLabels: Set<String> = emptySet(),
    val at: Long? = null, val updated: Long? = null, val attempts: List<UUID> = emptyList(),
    val source: PreferenceSource = PreferenceSource.LiveHuman,
) {
    fun sameAnnotations(other: LabHumanReview?): Boolean =
        other != null && copy(at = null, updated = null, attempts = emptyList()) ==
            other.copy(at = null, updated = null, attempts = emptyList())

    fun validate(run: LabExperiment) {
        require(source == PreferenceSource.LiveHuman && tags.all(LabProblemTags::contains) && customLabels.size <= 12 &&
            customLabels.all { it.isNotBlank() && it.length <= 40 && LabText.accepts(it) })
        val variants = run.blindReview(scene, turn, repeat)
        require(variants.isNotEmpty() && variants.all { it.replies.size == run.reviewTurns(scene, repeat, turn).size })
        require(attempts.isEmpty() || attempts == variants.flatMap { it.attempts })
        require(if (verdict == LabVerdict.Best) best in variants.map { it.number } else best == null)
        require(notes.length <= 2000 && rewrite.length <= 4000 && LabText.accepts(notes) && LabText.accepts(rewrite))
        require(marks.size <= 1000 && marks.keys.all { key -> variants.any { variant -> variant.sentences().any { it.first == key } } })
    }
    fun json() = JSONObject().put("scene", scene).put("turn", turn ?: JSONObject.NULL).put("verdict", verdict.name)
        .put("best", best ?: JSONObject.NULL).put("notes", notes).put("rewrite", rewrite)
        .put("marks", JSONObject(marks.mapValues { it.value.name }))
        .apply {
            if (repeat != 0) put("repeat", repeat)
            if (tags.isNotEmpty()) put("tags", JSONArray(tags))
            if (customLabels.isNotEmpty()) put("labels", JSONArray(customLabels))
            put("at", at).put("updated", updated)
            if (attempts.isNotEmpty()) put("attempts", JSONArray(attempts.map(UUID::toString)))
            if (at != null || source != PreferenceSource.LiveHuman) put("source", source.name)
        }
    companion object {
        fun from(row: JSONObject): LabHumanReview {
            val marks = row.getJSONObject("marks")
            return LabHumanReview(row.getString("scene"), (row.opt("turn") as? Number)?.toInt(), LabVerdict.valueOf(row.getString("verdict")),
                (row.opt("best") as? Number)?.toInt(), row.getString("notes"), row.getString("rewrite"),
                marks.keys().asSequence().associateWith { LabMark.valueOf(marks.getString(it)) }, row.optInt("repeat"),
                row.reviewKeys("tags").toSet(), row.reviewKeys("labels").toSet(), (row.opt("at") as? Number)?.toLong(),
                (row.opt("updated") as? Number)?.toLong(), row.reviewKeys("attempts").map(UUID::fromString),
                (row.opt("source") as? String)?.let(PreferenceSource::valueOf) ?: PreferenceSource.LiveHuman)
        }
    }
}

private fun JSONObject.reviewKeys(key: String) = optJSONArray(key)?.let { list -> List(list.length()) { list.getString(it) } }.orEmpty()

internal data class LabBlindVariant(val number: Int, val role: UUID, val replies: List<Pair<Int, String>>, val attempts: List<UUID> = emptyList()) {
    fun sentences(): List<Pair<String, String>> = replies.flatMap { (turn, reply) ->
        reply.split(Regex("(?<=[。！？.!?])|\\n")).filter(String::isNotBlank).mapIndexed { index, word -> "$number:$turn:$index" to word }
    }
}

internal fun LabExperiment.blind(scene: LabScene, turn: Int?): List<LabBlindVariant> = roles
    .sortedBy { dialogueFingerprint("$id:${scene.id}:${it.id}") }.mapIndexed { i, role ->
        LabBlindVariant(i + 1, role.id, completedRounds.filter { row -> row.slot.role == role.id && row.slot.scene == scene.id && row.slot.repeat == 0 &&
            (turn == null || row.slot.turn == turn) }.sortedBy { it.slot.turn }.map { it.slot.turn to checkNotNull(it.reply) })
    }

internal fun LabExperiment.reviewTurns(scene: String, repeat: Int, turn: Int?): List<Int> =
    allowedSlots.filter { it.scene == scene && it.repeat == repeat && (turn == null || it.turn == turn) }.map(LabSlot::turn).distinct().sorted()

internal fun LabExperiment.blindReview(scene: String, turn: Int?, repeat: Int): List<LabBlindVariant> {
    val turns = reviewTurns(scene, repeat, turn)
    if (turns.isEmpty()) return emptyList()
    val eligible = roles.filter { role ->
        turns.all { number -> allowedSlots.any { it.scene == scene && it.turn == number && it.repeat == repeat && it.role == role.id } }
    }
    val seed = if (repeat == 0) "$id:$scene" else "$id:$scene:$repeat"
    return eligible.sortedBy { dialogueFingerprint("$seed:${it.id}") }.mapIndexed { index, role ->
        val answers = completedRounds.filter { it.slot.scene == scene && it.slot.repeat == repeat && it.slot.role == role.id &&
            it.slot.turn in turns }.sortedBy { it.slot.turn }
        LabBlindVariant(index + 1, role.id, answers.map { it.slot.turn to checkNotNull(it.reply) }, answers.map(LabAttempt::id))
    }
}

internal fun LabExperiment.humanReviewsJson() = JSONObject().put("experiment", id.toString())
    .put("origin", "human").put("reviews", JSONArray(reviews.map(LabHumanReview::json)))

internal fun LabExperiment.writeZip(output: OutputStream) = ZipOutputStream(output).use { zip ->
    fun add(name: String, body: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(body.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
    val metadata = json().apply { remove("attempts"); remove("humanReviews") }
        .put("requestPolicy", "foreground-explicit-single-turn").put("aiReviews", "disabled").put("remainingQuota", JSONObject.NULL)
    add("experiment.json", metadata.toString(2))
    add("scenes.json", JSONArray(scenes.map(LabScene::json)).toString(2))
    add("attempts.json", JSONArray(attempts.map(LabAttempt::json)).toString(2))
    add("human-review.json", humanReviewsJson().toString(2))
    add("blind-map.json", JSONObject(scenes.associate { scene -> scene.id to JSONArray(blind(scene, null).map {
        JSONObject().put("number", it.number).put("role", it.role.toString())
    }) }).toString(2))
    add("role-differences.json", JSONArray(roles.drop(1).map { target ->
        JSONObject().put("base", roles.first().id.toString()).put("target", target.id.toString()).put("modules", JSONObject().apply {
            target.pack.diffFrom(roles.first().pack).forEach { (module, diff) ->
                put(module.file, JSONObject().put("before", JSONArray(diff.before)).put("after", JSONArray(diff.after)))
            }
        })
    }).toString(2))
    add("stats.json", JSONObject().put("planned", allSlots.size).put("completed", completedRounds.size).put("attempts", attempts.size)
        .put("completedRegenerations", completed.size - completedRounds.size)
        .put("serialized", attempts.count { it.request != null })
        .put("knownInputTokens", attempts.mapNotNull { it.snapshot?.usage?.input }.sumOf { it.toLong() })
        .put("knownOutputTokens", attempts.mapNotNull { it.snapshot?.usage?.output }.sumOf { it.toLong() })
        .put("usageRecords", attempts.count { it.snapshot?.usage != null })
        .put("remainingQuota", JSONObject.NULL).toString(2))
}
