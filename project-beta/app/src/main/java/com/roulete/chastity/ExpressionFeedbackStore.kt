package com.roulete.chastity

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "expression_feedback")
data class ExpressionFeedbackEntity(
    @PrimaryKey val messageId: String,
    val personaId: String,
    val userMessage: String,
    val recentContext: String,
    val originalReply: String,
    val provider: String?,
    val model: String?,
    val rating: Int?,
    val vote: String?,
    val positiveTags: String,
    val negativeTags: String,
    val note: String,
    val fragments: String,
    val rewrite: String,
    val createdAt: Long,
    val updatedAt: Long,
    val enabled: Boolean,
    val useCount: Int,
    val weight: Double,
)

@Dao
interface ExpressionFeedbackDao {
    @Query("SELECT * FROM expression_feedback WHERE messageId = :messageId")
    suspend fun find(messageId: String): ExpressionFeedbackEntity?

    @Query("SELECT messageId FROM expression_feedback WHERE messageId IN (:messageIds)")
    fun observeRatedIds(messageIds: List<String>): Flow<List<String>>

    @Upsert
    suspend fun save(record: ExpressionFeedbackEntity)

    @Query("DELETE FROM expression_feedback WHERE messageId = :messageId")
    suspend fun withdraw(messageId: String)
}

internal val addExpressionFeedback = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE chat_messages ADD COLUMN expressionProvider TEXT")
        db.execSQL("ALTER TABLE chat_messages ADD COLUMN expressionModel TEXT")
        db.execSQL(
            """
            CREATE TABLE expression_feedback (
                messageId TEXT NOT NULL PRIMARY KEY, personaId TEXT NOT NULL,
                userMessage TEXT NOT NULL, recentContext TEXT NOT NULL, originalReply TEXT NOT NULL,
                provider TEXT, model TEXT, rating INTEGER, vote TEXT,
                positiveTags TEXT NOT NULL, negativeTags TEXT NOT NULL, note TEXT NOT NULL,
                fragments TEXT NOT NULL, rewrite TEXT NOT NULL, createdAt INTEGER NOT NULL,
                updatedAt INTEGER NOT NULL, enabled INTEGER NOT NULL, useCount INTEGER NOT NULL,
                weight REAL NOT NULL
            )
            """.trimIndent(),
        )
    }
}

internal data class ExpressionTurn(
    val messageId: String,
    val userMessage: String,
    val reply: String,
    val provider: String?,
    val model: String?,
)

internal fun expressionTurnAt(messages: List<ChatLine>, index: Int): ExpressionTurn? {
    val reply = messages.getOrNull(index) ?: return null
    val user = messages.getOrNull(index - 1) ?: return null
    if (reply.role != "assistant" || user.role != "user" || reply.at != user.at) return null
    if (reply.imagePath != null || user.imagePath != null || reply.text.isBlank() || user.text.isBlank()) return null
    // Existing history stores attached photos as a marker on the user line.
    if (user.text.endsWith(" 张照片）") &&
        (user.text.startsWith("（发了 ") || user.text.contains("\n（附了 "))) return null
    return ExpressionTurn(reply.id, user.text, reply.text, reply.expressionProvider, reply.expressionModel)
}

internal class ExpressionFeedbackStore(context: Context) {
    private val database = BetalockerDatabase.get(context)
    private val dao = database.expressionFeedback()

    fun observeRatedIds(messageIds: List<String>): Flow<List<String>> = dao.observeRatedIds(messageIds)

    suspend fun load(turn: ExpressionTurn): ExpressionFeedback? = dao.find(turn.messageId)?.let { record ->
        check(record.originalReply == turn.reply)
        record.feedback().validatedFor(turn.reply)
    }

    suspend fun save(turn: ExpressionTurn, previousTurn: ExpressionTurn?, draft: ExpressionFeedback) {
        val feedback = draft.validatedFor(turn.reply)
        check(feedback.hasFeedback()) { "请填写至少一项评价。" }
        database.withTransaction {
            val now = System.currentTimeMillis()
            val existing = dao.find(turn.messageId)
            check(existing == null || existing.originalReply == turn.reply)
            val record = existing ?: ExpressionFeedbackEntity(
                messageId = turn.messageId,
                personaId = "ruriko",
                userMessage = turn.userMessage,
                recentContext = "[]",
                originalReply = turn.reply,
                provider = turn.provider,
                model = turn.model,
                rating = null,
                vote = null,
                positiveTags = "[]",
                negativeTags = "[]",
                note = "",
                fragments = "[]",
                rewrite = "",
                createdAt = now,
                updatedAt = now,
                enabled = true,
                useCount = 0,
                weight = 1.0,
            )
            dao.save(record.copy(
                recentContext = when {
                    !feedback.includePreviousTurn -> "[]"
                    previousTurn != null -> JSONArray()
                        .put(previousTurn.userMessage.expressionExcerpt())
                        .put(previousTurn.reply.expressionExcerpt()).toString()
                    else -> record.recentContext
                },
                rating = feedback.rating,
                vote = feedback.vote?.name,
                positiveTags = JSONArray(feedback.positiveTags.toList()).toString(),
                negativeTags = JSONArray(feedback.negativeTags.toList()).toString(),
                note = feedback.note,
                fragments = JSONArray().apply {
                    feedback.fragments.forEach { fragment ->
                        put(JSONObject().put("start", fragment.start).put("end", fragment.end).put("tone", fragment.tone.name))
                    }
                }.toString(),
                rewrite = feedback.rewrite,
                updatedAt = maxOf(now, record.updatedAt),
            ))
        }
    }

    suspend fun withdraw(messageId: String) = dao.withdraw(messageId)
}

internal fun ExpressionFeedbackEntity.feedback(): ExpressionFeedback {
    val ranges = JSONArray(fragments)
    return ExpressionFeedback(
        rating = rating,
        vote = vote?.let(ExpressionTone::valueOf),
        positiveTags = readExpressionTags(positiveTags),
        negativeTags = readExpressionTags(negativeTags),
        note = note,
        rewrite = rewrite,
        includePreviousTurn = JSONArray(recentContext).length() > 0,
        fragments = List(ranges.length()) { index ->
            val range = ranges.getJSONObject(index)
            ExpressionFragment(range.getInt("start"), range.getInt("end"), ExpressionTone.valueOf(range.getString("tone")))
        },
    )
}

private fun String.expressionExcerpt(): String {
    val end = if (getOrNull(ExpressionExcerptLimit)?.isLowSurrogate() == true) {
        ExpressionExcerptLimit - 1
    } else {
        ExpressionExcerptLimit
    }
    return take(end)
}

private fun readExpressionTags(json: String): Set<String> {
    val array = JSONArray(json)
    return (0 until array.length()).mapTo(mutableSetOf(), array::getString)
}
