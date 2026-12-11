package com.roulete.chastity

import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal enum class LabVerdict(val label: String) { Best("最佳"), Mixed("混合"), Unsatisfied("全部不满"), Skip("跳过") }
internal enum class LabMark(val label: String) { Like("赞"), Dislike("踩"), Neutral("中立") }
internal data class LabHumanReview(
    val scene: String, val turn: Int?, val verdict: LabVerdict,
    val best: Int?, val notes: String, val rewrite: String, val marks: Map<String, LabMark>,
) {
    fun validate(run: LabExperiment) {
        val item = run.scenes.single { it.id == scene }
        require(turn == null || turn in item.turns.indices)
        val variants = run.blind(item, turn)
        require(variants.size == run.roles.size && variants.all { it.replies.size == (if (turn == null) item.turns.size else 1) })
        require(if (verdict == LabVerdict.Best) best in variants.map { it.number } else best == null)
        require(notes.length <= 2000 && rewrite.length <= 4000 && LabText.accepts(notes) && LabText.accepts(rewrite))
        require(marks.size <= 1000 && marks.keys.all { key -> variants.any { variant -> variant.sentences().any { it.first == key } } })
    }
    fun json() = JSONObject().put("scene", scene).put("turn", turn ?: JSONObject.NULL).put("verdict", verdict.name)
        .put("best", best ?: JSONObject.NULL).put("notes", notes).put("rewrite", rewrite)
        .put("marks", JSONObject(marks.mapValues { it.value.name }))
    companion object {
        fun from(row: JSONObject): LabHumanReview {
            val marks = row.getJSONObject("marks")
            return LabHumanReview(row.getString("scene"), (row.opt("turn") as? Number)?.toInt(), LabVerdict.valueOf(row.getString("verdict")),
                (row.opt("best") as? Number)?.toInt(), row.getString("notes"), row.getString("rewrite"),
                marks.keys().asSequence().associateWith { LabMark.valueOf(marks.getString(it)) })
        }
    }
}

internal data class LabBlindVariant(val number: Int, val role: UUID, val replies: List<Pair<Int, String>>) {
    fun sentences(): List<Pair<String, String>> = replies.flatMap { (turn, reply) ->
        reply.split(Regex("(?<=[。！？.!?])|\\n")).filter(String::isNotBlank).mapIndexed { index, word -> "$number:$turn:$index" to word }
    }
}

internal fun LabExperiment.blind(scene: LabScene, turn: Int?): List<LabBlindVariant> = roles
    .sortedBy { dialogueFingerprint("$id:${scene.id}:${it.id}") }.mapIndexed { i, role ->
        LabBlindVariant(i + 1, role.id, completedRounds.filter { row -> row.slot.role == role.id && row.slot.scene == scene.id && row.slot.repeat == 0 &&
            (turn == null || row.slot.turn == turn) }.sortedBy { it.slot.turn }.map { it.slot.turn to checkNotNull(it.reply) })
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
