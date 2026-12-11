package com.roulete.chastity

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import org.json.JSONObject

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

    @Query("SELECT projection FROM reply_prompt_journal WHERE owner = :owner AND conversation = :conversation AND message = :message AND version = :version AND attached = 1 ORDER BY capturedAt DESC, rowid DESC LIMIT 1")
    fun forReply(owner: String, conversation: String, message: String, version: Int): String?

    @Query("SELECT projection FROM reply_prompt_journal WHERE owner = :owner AND conversation = :conversation ORDER BY capturedAt DESC, rowid DESC LIMIT 1")
    fun latest(owner: String, conversation: String): String?

    @Query("DELETE FROM reply_prompt_journal WHERE owner = :owner AND conversation = :conversation")
    fun clear(owner: String, conversation: String)
}

internal class PersistentPromptJournal(
    private val dao: PromptJournalDao,
    private val owner: String,
    private val conversation: String,
) {
    init { require(validChatScope(owner)) }

    fun capture(message: String, version: Int): PromptRequestCapture = PromptRequestCapture(
        beforeRequest = { record ->
            dao.insert(PromptJournalRow(record.requestId.toString(), owner, conversation, message, version,
                record.sentAt, false, record.encodePromptSnapshot().toString()))
        },
        afterRequest = { record ->
            check(dao.finish(owner, conversation, record.requestId.toString(), record.encodePromptSnapshot().toString()) == 1)
        },
    )

    fun attach(record: ReplyPromptSnapshot) = dao.attach(owner, conversation, record.requestId.toString())

    fun forReply(message: String, version: Int): ReplyPromptSnapshot? =
        dao.forReply(owner, conversation, message, version)?.let { JSONObject(it).decodePromptSnapshot() }

    fun latest(): ReplyPromptSnapshot? =
        dao.latest(owner, conversation)?.let { JSONObject(it).decodePromptSnapshot() }

    fun clear() = dao.clear(owner, conversation)
}

internal class PromptJournalException : IllegalStateException("Cannot save request snapshot before transport.")
