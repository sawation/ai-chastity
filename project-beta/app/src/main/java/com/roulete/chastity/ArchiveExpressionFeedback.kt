package com.roulete.chastity

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal interface ExpressionFeedbackEditor {
    fun observeLabels(): Flow<List<ExpressionLabelEntity>> = flowOf(emptyList())
    suspend fun load(turn: ExpressionTurn): ExpressionFeedback?
    suspend fun save(turn: ExpressionTurn, previousTurn: ExpressionTurn?, draft: ExpressionFeedback, existingOnly: Boolean = false)
    suspend fun withdraw(messageId: String)
}

/** Receives only a revision-bound encrypted handle, with no Room or model dependency. */
internal class ArchiveExpressionEditor(
    private val archive: EncryptedChatHistory,
    private val target: ArchiveReplyTarget,
    private val version: Int,
    private val messageId: String,
) : ExpressionFeedbackEditor {
    override suspend fun load(turn: ExpressionTurn): ExpressionFeedback? = withContext(Dispatchers.IO) {
        check(turn.messageId == messageId)
        val stored = checkNotNull(archive.readTurn(target))
        check(stored.user == turn.userMessage && stored.versions.getOrNull(version) == turn.reply)
        stored.feedback[version]
    }

    override suspend fun save(turn: ExpressionTurn, previousTurn: ExpressionTurn?, draft: ExpressionFeedback, existingOnly: Boolean) {
        check(turn.messageId == messageId && previousTurn == null)
        val result = draft.copy(includePreviousTurn = false).validatedFor(turn.reply)
        check(result.hasFeedback())
        withContext(Dispatchers.IO) {
            check(archive.updateTurn(target) { stored ->
                check(stored.user == turn.userMessage && stored.versions.getOrNull(version) == turn.reply)
                check(!existingOnly || version in stored.feedback)
                stored.copy(feedback = stored.feedback + (version to result))
            })
        }
    }

    override suspend fun withdraw(messageId: String) {
        check(messageId == this.messageId)
        withContext(Dispatchers.IO) {
            check(archive.updateTurn(target) { it.copy(feedback = it.feedback - version) })
        }
    }
}

internal fun JSONArray?.readArchiveFeedback(): Map<Int, ExpressionFeedback> {
    val rows = this ?: return emptyMap()
    check(rows.length() <= DialogueV2VersionLimit)
    return buildMap {
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            fun tags(key: String): Set<String> = row.getJSONArray(key).let { array ->
                check(array.length() <= 48)
                List(array.length(), array::getString).toSet()
            }
            val ranges = row.getJSONArray("fragments")
            check(ranges.length() <= ExpressionFragmentLimit)
            val version = row.getInt("version")
            check(version !in this)
            put(
                version,
                ExpressionFeedback(
                    rating = (row.opt("rating") as? Number)?.toInt(),
                    vote = (row.opt("vote") as? String)?.let(ExpressionTone::valueOf),
                    positiveTags = tags("positive"),
                    negativeTags = tags("negative"),
                    note = row.getString("note"),
                    rewrite = row.getString("rewrite"),
                    fragments = List(ranges.length()) { at ->
                        val range = ranges.getJSONObject(at)
                        ExpressionFragment(range.getInt("start"), range.getInt("end"), ExpressionTone.valueOf(range.getString("tone")))
                    },
                ),
            )
        }
    }
}

internal fun Map<Int, ExpressionFeedback>.encodeArchiveFeedback(): JSONArray = JSONArray(map { (version, feedback) ->
    JSONObject().put("version", version).put("rating", feedback.rating).put("vote", feedback.vote?.name)
        .put("positive", JSONArray(feedback.positiveTags)).put("negative", JSONArray(feedback.negativeTags))
        .put("note", feedback.note).put("rewrite", feedback.rewrite)
        .put("fragments", JSONArray(feedback.fragments.map {
            JSONObject().put("start", it.start).put("end", it.end).put("tone", it.tone.name)
        }))
})
