package com.roulete.chastity

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

internal val addChatReplyVersions = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE chat_messages ADD COLUMN replyVersions TEXT")
    }
}

internal data class ChatReplyVersion(val text: String, val provider: String?, val model: String?)

internal data class ChatReplyVersions(val alternatives: List<ChatReplyVersion> = emptyList(), val selected: Int = 0) {
    init {
        require(alternatives.size < DialogueV2VersionLimit && selected in 0..alternatives.size)
    }

    fun added(original: String, alternative: ChatReplyVersion): ChatReplyVersions? {
        if (alternatives.size + 1 == DialogueV2VersionLimit) return null
        val fingerprint = DialogueAntiSlop.fingerprint(alternative.text)
        if ((alternatives.map { it.text } + original).any { DialogueAntiSlop.fingerprint(it) == fingerprint }) return null
        return copy(alternatives = alternatives + alternative)
    }

    fun choosing(index: Int): ChatReplyVersions? =
        if (index in 0..alternatives.size) copy(selected = index) else null

    fun encode(): String = JSONObject().put("selected", selected).put(
        "alternatives",
        JSONArray(alternatives.map {
            JSONObject().put("text", it.text).put("provider", it.provider).put("model", it.model)
        }),
    ).toString()

    companion object {
        fun decode(raw: String?): ChatReplyVersions {
            if (raw == null) return ChatReplyVersions()
            val json = JSONObject(raw)
            val replies = json.getJSONArray("alternatives")
            require(replies.length() < DialogueV2VersionLimit)
            val alternatives = List(replies.length()) { index ->
                val reply = replies.getJSONObject(index)
                val text = reply.getString("text")
                require(text.length <= DialogueV2ReplyLimit && DialogueTextBoundary.acceptsReply(text))
                ChatReplyVersion(text, reply.opt("provider") as? String, reply.opt("model") as? String)
            }
            return ChatReplyVersions(alternatives, json.getInt("selected"))
        }
    }
}

internal fun ChatLine.versions(): ChatReplyVersions =
    runCatching { ChatReplyVersions.decode(replyVersions) }.getOrDefault(ChatReplyVersions())

internal fun ChatLine.chosenReply(): ChatReplyVersion =
    versions().let { it.alternatives.getOrNull(it.selected - 1) ?: ChatReplyVersion(text, expressionProvider, expressionModel) }

internal fun archiveVersionList(turn: DialogueV2Turn): ChatReplyVersions =
    ChatReplyVersions(turn.versions.drop(1).map { ChatReplyVersion(it, null, null) }, turn.selectedVersion)
