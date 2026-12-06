package com.roulete.chastity

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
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

@Entity(tableName = "expression_labels", primaryKeys = ["tone", "label"])
data class ExpressionLabelEntity(val tone: String, val label: String)

@Entity(tableName = "expression_preferences")
data class ExpressionPreferenceEntity(
    @PrimaryKey val id: String,
    val status: String,
    val revision: Int,
    val sourceIds: String,
    val evidenceTotal: Int,
    val updatedAt: Long,
    val dialogueScene: String? = null,
)

@Dao
interface ExpressionFeedbackDao {
    @Query("SELECT * FROM expression_feedback WHERE messageId = :messageId")
    suspend fun find(messageId: String): ExpressionFeedbackEntity?

    @Query("SELECT messageId FROM expression_feedback WHERE messageId IN (:messageIds)")
    fun observeRatedIds(messageIds: List<String>): Flow<List<String>>

    @Query("SELECT * FROM expression_feedback ORDER BY updatedAt DESC, messageId ASC")
    fun observeLibrary(): Flow<List<ExpressionFeedbackEntity>>

    @Query("SELECT * FROM expression_feedback ORDER BY messageId ASC")
    suspend fun allRecords(): List<ExpressionFeedbackEntity>

    @Upsert
    suspend fun save(record: ExpressionFeedbackEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun mergeRecords(records: List<ExpressionFeedbackEntity>): List<Long>

    @Query("UPDATE expression_feedback SET enabled = :enabled WHERE messageId = :messageId")
    suspend fun setEnabled(messageId: String, enabled: Boolean)

    @Query("UPDATE expression_feedback SET weight = :weight WHERE messageId = :messageId")
    suspend fun setWeight(messageId: String, weight: Double)

    @Query("DELETE FROM expression_feedback WHERE messageId = :messageId")
    suspend fun withdraw(messageId: String)

    @Query("DELETE FROM expression_feedback")
    suspend fun clearFeedback()

    @Query("SELECT * FROM expression_labels ORDER BY tone, label")
    fun observeLabels(): Flow<List<ExpressionLabelEntity>>

    @Query("SELECT * FROM expression_labels ORDER BY tone, label")
    suspend fun allLabels(): List<ExpressionLabelEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addLabels(labels: List<ExpressionLabelEntity>)

    @Query("DELETE FROM expression_labels WHERE tone = :tone AND label = :label")
    suspend fun removeLabel(tone: String, label: String)

    @Query("DELETE FROM expression_labels")
    suspend fun clearLabels()

    @Query("SELECT * FROM expression_preferences ORDER BY id")
    fun observePreferences(): Flow<List<ExpressionPreferenceEntity>>

    @Query("SELECT * FROM expression_preferences WHERE status = 'Approved'")
    suspend fun approvedPreferences(): List<ExpressionPreferenceEntity>

    @Query("SELECT * FROM expression_preferences WHERE id = :id")
    suspend fun preference(id: String): ExpressionPreferenceEntity?

    @Upsert
    suspend fun savePreference(preference: ExpressionPreferenceEntity)

    @Query("DELETE FROM expression_preferences")
    suspend fun clearPreferences()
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

internal val addExpressionLibrary = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE expression_labels (tone TEXT NOT NULL, label TEXT NOT NULL, PRIMARY KEY(tone, label))")
        db.execSQL(
            "CREATE TABLE expression_preferences (id TEXT NOT NULL PRIMARY KEY, status TEXT NOT NULL, " +
                "revision INTEGER NOT NULL, sourceIds TEXT NOT NULL, evidenceTotal INTEGER NOT NULL, updatedAt INTEGER NOT NULL)",
        )
    }
}

internal val addExpressionPreferenceScene = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE expression_preferences ADD COLUMN dialogueScene TEXT")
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
    val selected = reply.versions().selected
    val chosen = reply.chosenReply()
    val feedbackId = if (selected == 0) reply.id else "${reply.id}:candidate:$selected"
    return ExpressionTurn(feedbackId, user.text, chosen.text, chosen.provider, chosen.model)
}

internal class ExpressionFeedbackStore(context: Context) : ExpressionFeedbackEditor {
    private val database = BetalockerDatabase.get(context)
    private val dao = database.expressionFeedback()

    fun observeRatedIds(messageIds: List<String>): Flow<List<String>> = dao.observeRatedIds(messageIds)
    fun observeLibrary(): Flow<List<ExpressionFeedbackEntity>> = dao.observeLibrary()
    override fun observeLabels(): Flow<List<ExpressionLabelEntity>> = dao.observeLabels()
    fun observePreferences(): Flow<List<ExpressionPreferenceEntity>> = dao.observePreferences()

    override suspend fun load(turn: ExpressionTurn): ExpressionFeedback? = dao.find(turn.messageId)?.let { record ->
        check(record.originalReply == turn.reply)
        record.feedback().validatedFor(turn.reply)
    }

    override suspend fun save(
        turn: ExpressionTurn,
        previousTurn: ExpressionTurn?,
        draft: ExpressionFeedback,
        existingOnly: Boolean,
    ) {
        val feedback = draft.validatedFor(turn.reply)
        check(feedback.hasFeedback()) { "请填写至少一项评价。" }
        database.withTransaction {
            val now = System.currentTimeMillis()
            val existing = dao.find(turn.messageId)
            check(!existingOnly || existing != null)
            check(existing == null || existing.originalReply == turn.reply)
            val labels = dao.allLabels()
            val savedFeedback = existing?.feedback()
            check(ExpressionTone.entries.all { tone ->
                val allowed = tone.builtInTags() + labels.forTone(tone) + savedFeedback?.tags(tone).orEmpty()
                feedback.tags(tone).all { it in allowed }
            }) { "有标签已移除，请重新选择。" }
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

    override suspend fun withdraw(messageId: String) = dao.withdraw(messageId)

    suspend fun addLabel(tone: ExpressionTone, name: String) {
        val label = ExpressionLabelEntity(tone.name, name.trim())
        check(isCustomExpressionLabel(label.label)) { "标签须为 1 至 $ExpressionLabelLimit 个字符，并且与内置标签不同。" }
        database.withTransaction {
            val labels = dao.allLabels()
            check(label !in labels) { "该标签已存在。" }
            check(labels.forTone(tone).size < ExpressionCustomLabelLimit) { "这一组的自定义标签已满。" }
            dao.addLabels(listOf(label))
        }
    }

    suspend fun removeLabel(label: ExpressionLabelEntity) = dao.removeLabel(label.tone, label.label)

    suspend fun setEnabled(messageId: String, enabled: Boolean) = dao.setEnabled(messageId, enabled)

    suspend fun setWeight(messageId: String, weight: Double) {
        check(weight in 0.0..ExpressionMaxWeight)
        dao.setWeight(messageId, weight)
    }

    suspend fun reviewPreference(id: String, decision: ExpressionPreferenceStatus) {
        database.withTransaction {
            val previous = dao.preference(id)
            val proposal = expressionPreferenceProposals(dao.allRecords()).firstOrNull { it.spec.id == id }
            check(proposal != null || (decision == ExpressionPreferenceStatus.Pending && previous != null)) {
                "该偏好当前没有足够的评价依据。"
            }
            dao.savePreference(ExpressionPreferenceEntity(
                id = id,
                status = decision.name,
                revision = (previous?.revision ?: 0) + 1,
                sourceIds = proposal?.let { JSONArray(it.sourceIds).toString() } ?: checkNotNull(previous).sourceIds,
                evidenceTotal = proposal?.evidenceTotal ?: checkNotNull(previous).evidenceTotal,
                updatedAt = System.currentTimeMillis(),
                dialogueScene = previous?.dialogueScene,
            ))
        }
    }

    suspend fun changePreferenceScene(id: String, expectedRevision: Int, scene: DialogueScene?) {
        database.withTransaction {
            val previous = checkNotNull(dao.preference(id))
            check(previous.revision == expectedRevision) { "偏好已经更新，请重开编辑。" }
            val edited = previous.withDialogueScene(scene, System.currentTimeMillis())
            if (edited != previous) dao.savePreference(edited)
        }
    }

    suspend fun readBackup(): ExpressionBackup = database.withTransaction {
        ExpressionBackup(dao.allRecords(), dao.allLabels())
    }

    suspend fun dialogueReference(query: String): DialogueReference {
        val (records, decisions) = database.withTransaction { dao.allRecords() to dao.approvedPreferences() }
        return withContext(Dispatchers.Default) {
            deriveDialogueReference(query, records, decisions, System.currentTimeMillis())
        }
    }

    suspend fun importBackup(backup: ExpressionBackup): Int = database.withTransaction {
        val labels = (dao.allLabels() + backup.labels).distinct()
        check(ExpressionTone.entries.all { labels.forTone(it).size <= ExpressionCustomLabelLimit }) {
            "导入后自定义标签会超过上限。"
        }
        dao.addLabels(backup.labels)
        dao.mergeRecords(backup.records).count { it != -1L }
    }

    suspend fun resetLibrary() = database.withTransaction {
        dao.clearPreferences()
        dao.clearLabels()
        dao.clearFeedback()
    }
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
