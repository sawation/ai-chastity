package com.roulete.chastity

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class EncryptedChatKind { Archive, NamedOrdinary }

/** Both active archive and owner-scoped conversation use the same sealed turn representation. */
internal interface EncryptedChatHistory {
    val kind: EncryptedChatKind
    fun conversationId(): String
    fun load(): DialogueHistorySnapshot
    fun save(expectedRevision: UUID?, turns: List<DialogueV2Turn>): DialogueHistorySnapshot?
    fun readTurn(target: ArchiveReplyTarget): DialogueV2Turn?
    fun updateTurn(target: ArchiveReplyTarget, change: (DialogueV2Turn) -> DialogueV2Turn?): Boolean
    fun canAppend(snapshot: DialogueHistorySnapshot): Boolean = true
    fun allowsMemory(source: RoleMemorySource): Boolean = true
}

internal fun readSealedTurns(rows: JSONArray, limit: Int): List<DialogueV2Turn> {
    check(rows.length() <= limit)
    return List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        val replies = row.getJSONArray("versions")
        check(replies.length() in 1..DialogueV2VersionLimit)
        DialogueV2Turn(
            user = row.get("user") as String,
            versions = List(replies.length()) { replies.get(it) as String },
            selectedVersion = row.getInt("selectedVersion"),
            feedback = row.optJSONArray("feedback").readArchiveFeedback(),
        ).also(::validateSealedTurn)
    }
}

internal fun writeSealedTurns(turns: List<DialogueV2Turn>, limit: Int): JSONArray {
    check(turns.size <= limit)
    return JSONArray(turns.map { turn ->
        validateSealedTurn(turn)
        JSONObject().put("user", turn.user)
            .put("versions", JSONArray(turn.versions))
            .put("selectedVersion", turn.selectedVersion)
            .apply { if (turn.feedback.isNotEmpty()) put("feedback", turn.feedback.encodeArchiveFeedback()) }
    })
}

private fun validateSealedTurn(turn: DialogueV2Turn) {
    check(turn.user.length <= DialogueV2InputLimit && DialogueTextBoundary.acceptsUserText(turn.user))
    check(turn.versions.size in 1..DialogueV2VersionLimit && turn.selectedVersion in turn.versions.indices)
    check(turn.versions.all { it.length <= DialogueV2ReplyLimit && DialogueTextBoundary.acceptsReply(it) })
    check(turn.versions.distinctBy(DialogueAntiSlop::fingerprint).size == turn.versions.size)
    turn.feedback.forEach { (index, feedback) ->
        check(index in turn.versions.indices && !feedback.includePreviousTurn)
        feedback.validatedFor(turn.versions[index])
    }
}
