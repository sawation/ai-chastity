package com.roulete.chastity

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import org.json.JSONObject
import org.json.JSONArray

@Entity(tableName = "reply_prompt_journal", indices = [Index(value = ["owner", "conversation", "message", "version", "capturedAt"])])
data class PromptJournalRow(
    @PrimaryKey val requestId: String,
    val owner: String,
    val conversation: String,
    val message: String,
    val version: Int,
    val capturedAt: Long,
    val attached: Boolean,
    val projection: String,
)

@Dao
interface PromptJournalDao {
    @Insert fun insert(row: PromptJournalRow)

    @Query("UPDATE reply_prompt_journal SET projection = :projection WHERE requestId = :id AND owner = :owner AND conversation = :conversation")
    fun finish(owner: String, conversation: String, id: String, projection: String): Int

    @Query("UPDATE reply_prompt_journal SET attached = 1 WHERE requestId = :id AND owner = :owner AND conversation = :conversation")
    fun attach(owner: String, conversation: String, id: String): Int

    @Query("SELECT * FROM reply_prompt_journal WHERE owner = :owner AND conversation = :conversation AND message = :message AND version = :version AND attached = 1 ORDER BY capturedAt DESC, rowid DESC LIMIT 1")
    fun forReply(owner: String, conversation: String, message: String, version: Int): PromptJournalRow?

    @Query("SELECT * FROM reply_prompt_journal WHERE owner = :owner AND conversation = :conversation ORDER BY capturedAt DESC, rowid DESC LIMIT 1")
    fun latest(owner: String, conversation: String): PromptJournalRow?

    @Query("SELECT * FROM reply_prompt_journal WHERE owner = :owner AND conversation = :conversation AND requestId = :id")
    fun forRequest(owner: String, conversation: String, id: String): PromptJournalRow?

    @Query("DELETE FROM reply_prompt_journal WHERE owner = :owner AND conversation = :conversation")
    fun clear(owner: String, conversation: String)
}

internal class PersistentPromptJournal(
    private val dao: PromptJournalDao,
    private val owner: String,
    private val conversation: String,
    private val protection: PromptBodyProtection? = null,
) {
    init { require(validChatScope(owner)) }

    fun capture(message: String, version: Int, includeLocalText: Boolean = false): PromptRequestCapture {
        var envelope: String? = null
        return PromptRequestCapture(
            beforeRequest = { record ->
                val row = PromptJournalRow(record.requestId.toString(), owner, conversation, message, version,
                    record.sentAt, false, "")
                if (includeLocalText) envelope = row.sealLocal(record, checkNotNull(protection))
                dao.insert(row.copy(projection = record.encodePromptSnapshot().put(LocalEnvelope, envelope).toString()))
            },
            afterRequest = { record ->
                val projection = record.encodePromptSnapshot().put(LocalEnvelope, envelope).toString()
                check(dao.finish(owner, conversation, record.requestId.toString(), projection) == 1)
            },
            capturePrivateText = includeLocalText,
        )
    }

    fun attach(record: ReplyPromptSnapshot) = dao.attach(owner, conversation, record.requestId.toString())

    fun forReply(message: String, version: Int): ReplyPromptSnapshot? =
        dao.forReply(owner, conversation, message, version)?.decode()

    fun latest(): ReplyPromptSnapshot? =
        dao.latest(owner, conversation)?.decode()

    fun reveal(record: ReplyPromptSnapshot): ReplyPromptSnapshot =
        dao.forRequest(owner, conversation, record.requestId.toString())?.decode(protection) ?: record

    fun clear() = dao.clear(owner, conversation)
}

private const val LocalEnvelope = "protectedTextV1"

private fun PromptJournalRow.binding(): ByteArray = JSONArray(listOf(
    "project-beta-prompt-inspector-v1", owner, conversation, requestId, message, version,
)).toString().toByteArray(Charsets.UTF_8)

internal fun PromptJournalRow.sealLocal(snapshot: ReplyPromptSnapshot, protection: PromptBodyProtection): String {
    val bytes = snapshot.encodeLocalText().toString().toByteArray(Charsets.UTF_8)
    return try {
        protection.seal(bytes, binding()).joinToString("") { "%02x".format(it) }
    } finally {
        bytes.fill(0)
    }
}

internal fun PromptJournalRow.decode(protection: PromptBodyProtection? = null): ReplyPromptSnapshot {
    val stored = JSONObject(projection)
    val snapshot = stored.decodePromptSnapshot()
    check(snapshot.requestId.toString() == requestId)
    val envelope = stored.opt(LocalEnvelope) as? String ?: return snapshot
    if (protection == null) return snapshot
    require(envelope.length in 56..(2 * 1024 * 1024) && envelope.length % 2 == 0)
    val encrypted = ByteArray(envelope.length / 2) { index -> envelope.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    val bytes = protection.open(encrypted, binding())
    return try {
        snapshot.withLocalText(JSONArray(bytes.toString(Charsets.UTF_8)))
    } finally {
        bytes.fill(0)
    }
}

internal class PromptJournalException : IllegalStateException("Cannot save request snapshot before transport.")
