package com.roulete.chastity

import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val DialogueV2HistoryLimit = 30

internal data class DialogueHistorySnapshot(val revision: UUID? = null, val turns: List<DialogueV2Turn> = emptyList())

internal class DialogueV2History private constructor(private val file: File) {
    fun load(): DialogueHistorySnapshot = synchronized(lock) { read() }

    fun save(expectedRevision: UUID?, turns: List<DialogueV2Turn>): DialogueHistorySnapshot? = synchronized(lock) {
        if (read().revision != expectedRevision) return@synchronized null
        write(turns)
    }

    // An empty snapshot retains a new revision, so a request opened before clearing cannot restore old text.
    fun clear(): DialogueHistorySnapshot = synchronized(lock) { write(emptyList()) }

    private fun read(): DialogueHistorySnapshot {
        if (!file.exists()) return DialogueHistorySnapshot()
        check(file.length() in 1..MaxBytes)
        val root = JSONObject(file.readText(Charsets.UTF_8))
        check(root.getInt("format") == 1)
        val rows = root.getJSONArray("turns")
        check(rows.length() <= DialogueV2HistoryLimit)
        val turns = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val replies = row.getJSONArray("versions")
            check(replies.length() in 1..DialogueV2VersionLimit)
            DialogueV2Turn(
                user = row.get("user") as String,
                versions = List(replies.length()) { replies.get(it) as String },
                selectedVersion = row.getInt("selectedVersion"),
            ).also(::validateTurn)
        }
        return DialogueHistorySnapshot(UUID.fromString(root.getString("revision")), turns)
    }

    private fun write(turns: List<DialogueV2Turn>): DialogueHistorySnapshot {
        check(turns.size <= DialogueV2HistoryLimit)
        val snapshot = DialogueHistorySnapshot(UUID.randomUUID(), turns)
        val rows = turns.map { turn ->
            validateTurn(turn)
            JSONObject().put("user", turn.user)
                .put("versions", JSONArray(turn.versions))
                .put("selectedVersion", turn.selectedVersion)
        }
        val json = JSONObject().put("format", 1).put("revision", snapshot.revision.toString()).put("turns", JSONArray(rows))
        writeDialogueLocalFile(file, json, MaxBytes)
        return snapshot
    }

    private fun validateTurn(turn: DialogueV2Turn) {
        check(turn.user.length <= DialogueV2InputLimit && DialogueTextBoundary.acceptsUserText(turn.user))
        check(turn.versions.size in 1..DialogueV2VersionLimit && turn.selectedVersion in turn.versions.indices)
        check(turn.versions.all { it.length <= DialogueV2ReplyLimit && DialogueTextBoundary.acceptsReply(it) })
        check(turn.versions.distinctBy(DialogueAntiSlop::fingerprint).size == turn.versions.size)
    }

    companion object {
        private const val MaxBytes = 3 * 1024 * 1024L
        private val lock = Any()

        fun forAccount(
            directory: File,
            provider: String,
            model: String,
            trustedAccountId: String?,
        ): DialogueV2History? {
            if (provider != "chatgpt" || model.isBlank() || trustedAccountId.isNullOrBlank()) return null
            if (trustedAccountId.length > 256 || trustedAccountId.any(Char::isISOControl)) return null
            val scope = dialogueFingerprint("$provider\u0000$trustedAccountId\u0000$model")
            // Model-only archives have no verifiable owner. Never open or migrate them into this scope.
            return DialogueV2History(File(directory, "account-$scope.json"))
        }
    }
}
