package com.roulete.chastity

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

private const val OwnedConversationLimit = 10
private const val OwnedTurnLimit = 120
private const val OwnedTranscriptByteLimit = 192 * 1024
private const val MaxAdditionalTurnBytes = (DialogueV2InputLimit + DialogueV2ReplyLimit) * 6 + 128
private const val ConversationsField = "ordinaryConversations"

internal data class OwnedConversationInfo(val id: UUID, val title: String)

/** Separate session records within the authenticated profile, rewritten atomically with the profile. */
internal class OwnedConversations(private val document: DialogueV2History.SealedDocument) {
    fun list(): List<OwnedConversationInfo> = document.read { root ->
        val sessions = root.sessions()
        List(sessions.length()) { index -> sessions.getJSONObject(index).info() }
    }

    fun create(title: String): OwnedConversationInfo {
        val name = title.trim()
        require(DialogueV2History.validName(name))
        val added = OwnedConversationInfo(UUID.randomUUID(), name)
        document.update { root ->
            val sessions = root.sessions()
            check(sessions.length() < OwnedConversationLimit) { "已到普通会话数上限。" }
            check((0 until sessions.length()).none { sessions.getJSONObject(it).getString("title") == name }) {
                "会话名称已存在。"
            }
            sessions.put(JSONObject().put("id", added.id.toString()).put("title", added.title)
                .put("revision", UUID.randomUUID().toString()).put("turns", JSONArray()))
            root.put(ConversationsField, sessions)
            true
        }
        return added
    }

    fun open(id: UUID): EncryptedChatHistory = document.read { root ->
        checkNotNull(root.sessions().find(id))
        Session(document, id)
    }

    fun delete(id: UUID): Boolean {
        var removed = false
        document.update { root ->
            val sessions = root.sessions()
            val index = (0 until sessions.length()).firstOrNull { sessions.getJSONObject(it).info().id == id }
                ?: return@update false
            sessions.remove(index)
            removed = true
            true
        }
        return removed
    }

    private class Session(
        private val document: DialogueV2History.SealedDocument,
        private val id: UUID,
    ) : EncryptedChatHistory {
        override val kind = EncryptedChatKind.NamedOrdinary
        override fun promptBodyProtection(): PromptBodyProtection = document.promptBodyProtection()
        override fun allowsMemory(source: RoleMemorySource): Boolean = source is MemoryRepository && source.owns(document)

        override fun conversationId(): String = "ordinary-vault:$id"

        override fun load(): DialogueHistorySnapshot = document.read { root ->
            val row = checkNotNull(root.sessions().find(id))
            row.snapshot()
        }

        override fun canAppend(snapshot: DialogueHistorySnapshot): Boolean =
            snapshot.turns.size < OwnedTurnLimit &&
                plainTranscriptBytes(snapshot.turns) + MaxAdditionalTurnBytes <= OwnedTranscriptByteLimit

        override fun save(expectedRevision: UUID?, turns: List<DialogueV2Turn>): DialogueHistorySnapshot? {
            var saved: DialogueHistorySnapshot? = null
            document.update { root ->
                val row = root.sessions().find(id) ?: return@update false
                if (row.revision() != expectedRevision) return@update false
                saved = row.replaceTurns(turns)
                true
            }
            return saved
        }

        override fun readTurn(target: ArchiveReplyTarget): DialogueV2Turn? {
            val snapshot = load()
            return if (snapshot.revision == target.revision) snapshot.turns.getOrNull(target.turnIndex) else null
        }

        override fun updateTurn(target: ArchiveReplyTarget, change: (DialogueV2Turn) -> DialogueV2Turn?): Boolean {
            var accepted = false
            document.update { root ->
                val row = root.sessions().find(id) ?: return@update false
                if (row.revision() != target.revision) return@update false
                val snapshot = row.snapshot()
                val current = snapshot.turns.getOrNull(target.turnIndex) ?: return@update false
                val updated = change(current) ?: return@update false
                accepted = true
                if (updated == current) return@update false
                row.replaceTurns(snapshot.turns.toMutableList().apply { set(target.turnIndex, updated) })
                true
            }
            return accepted
        }
    }
}

private fun JSONObject.sessions(): JSONArray = (if (has(ConversationsField)) getJSONArray(ConversationsField) else JSONArray()).also {
    check(it.length() <= OwnedConversationLimit)
}

private fun JSONObject.info(): OwnedConversationInfo = OwnedConversationInfo(UUID.fromString(getString("id")), getString("title"))

private fun JSONArray.find(id: UUID): JSONObject? =
    (0 until length()).asSequence().map(::getJSONObject).firstOrNull { it.info().id == id }

private fun JSONObject.revision(): UUID = UUID.fromString(getString("revision"))

private fun JSONObject.snapshot(): DialogueHistorySnapshot =
    DialogueHistorySnapshot(revision(), readSealedTurns(getJSONArray("turns"), OwnedTurnLimit))

private fun JSONObject.replaceTurns(turns: List<DialogueV2Turn>): DialogueHistorySnapshot {
    val pruned = turns.retainPromptSnapshots()
    val rows = writeSealedTurns(pruned, OwnedTurnLimit)
    check(plainTranscriptBytes(pruned) <= OwnedTranscriptByteLimit)
    check(rows.byteSize() <= OwnedTranscriptByteLimit + PromptSnapshotMaxBytes + 1024) { "普通会话空间已满。" }
    val next = UUID.randomUUID()
    put("revision", next.toString()).put("turns", rows)
    return DialogueHistorySnapshot(next, pruned)
}

private fun JSONArray.byteSize(): Int = toString().toByteArray(Charsets.UTF_8).size

private fun plainTranscriptBytes(turns: List<DialogueV2Turn>): Int =
    writeSealedTurns(turns.map { it.copy(promptSnapshots = emptyMap()) }, OwnedTurnLimit).byteSize()
