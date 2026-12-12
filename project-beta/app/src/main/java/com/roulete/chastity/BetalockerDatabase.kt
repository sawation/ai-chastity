package com.roulete.chastity

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.roulete.chastity.bridge.BridgeLocalBalanceSql
import com.roulete.chastity.bridge.BridgeLocalTasksSql
import com.roulete.chastity.bridge.BridgeTaskExcerpt
import com.roulete.chastity.bridge.BridgeDraftReceipt
import com.roulete.chastity.bridge.ClearLegacyMissionsSql
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "app_meta")
data class AppMetaEntity(
    @PrimaryKey val id: String = "state",
    val lockedUntilMillis: Long,
    val betaTokens: Int,
    val discreetMode: Boolean,
    val lastResetDay: String,
    val onboardingComplete: Boolean,
    val tutorialComplete: Boolean,
    val strictMode: Boolean,
    val geminiModel: String,
    val proofChecksEnabled: Boolean,
    val proofCheckJson: String?,
    val proofChancePercentPerHour: Int,
    val proofQuietStartHour: Int,
    val proofQuietEndHour: Int,
    val proofFailurePenaltyMinutes: Int,
    val selectedCase: String,
    val prejacLockedUntilMillis: Long,
    val prejacMediaUri: String?,
    val prejacMediaType: String?,
    val prejacRoundMinutes: Int,
    val prejacFailures: Int,
    @ColumnInfo(defaultValue = "''") val chatPointsBudgetDay: String = "",
    @ColumnInfo(defaultValue = "0") val chatPointsBudgetUsed: Int = 0,
)

@Entity(tableName = "missions")
data class MissionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val rewardTokens: Int,
    val completed: Boolean,
    val rewardClaimedDay: String?,
    val validationStatus: String,
    val difficulty: String?,
    val validationReason: String?,
    val missionSource: String,
    val bridgeCategory: String? = null,
    val bridgeDetails: String? = null,
    val bridgeSchedule: String? = null,
    val bridgeDueAt: String? = null,
)

@Entity(tableName = "history_entries")
data class HistoryEntity(
    @PrimaryKey val id: String,
    val title: String,
    val detail: String,
    val minutesDelta: Int,
    val kind: String,
    val rarity: String?,
    val timestampMillis: Long,
    @ColumnInfo(defaultValue = "0") val pointsDelta: Int = 0,
)

@Entity(tableName = "proof_logs")
data class ProofLogEntity(
    @PrimaryKey val id: String,
    val code: String,
    val passed: Boolean,
    val confidence: Double,
    val reason: String,
    val penaltyMinutes: Int,
    val timestampMillis: Long,
)

@Entity(tableName = "token_transactions")
data class TokenTransactionEntity(
    @PrimaryKey val id: String,
    val label: String,
    val delta: Int,
    val source: String,
    val timestampMillis: Long,
)

@Entity(tableName = "chat_messages", indices = [Index(value = ["messageId"], unique = true), Index(value = ["contextOwner", "sequence"])])
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val messageId: String,
    val role: String,
    val text: String,
    val at: Long,
    val imagePath: String?,
    val expressionProvider: String? = null,
    val expressionModel: String? = null,
    val legacyOriginalId: String? = null,
    val replyVersions: String? = null,
    val contextOwner: String? = null,
)

@Entity(tableName = "chat_memory")
data class ChatMemoryEntity(
    @PrimaryKey val id: Int = 1,
    val important: String = "",
    val summary: String = "",
    val summarizedThrough: Long = 0,
    val summaryRevision: Long = 0,
    @ColumnInfo(defaultValue = "0") val suggestionsThrough: Long = 0,
)

@Entity(tableName = "chat_memory_suggestions")
data class ChatMemorySuggestionEntity(
    @PrimaryKey val key: String,
    val text: String,
    val quote: String,
    val sourceAt: Long,
    val createdAt: Long,
    val status: String = "pending",
)

@Dao
interface BetalockerDao {
    @Query("SELECT * FROM app_meta WHERE id = 'state' LIMIT 1")
    fun getMeta(): AppMetaEntity?

    @Query("SELECT * FROM missions")
    fun getMissions(): List<MissionEntity>

    @Query(BridgeLocalBalanceSql)
    fun getBridgeBalance(): Int?

    @Query(BridgeLocalTasksSql)
    fun getBridgeTaskExcerpts(titles: List<String>): List<BridgeTaskExcerpt>

    @Query("SELECT * FROM missions WHERE id = :id AND id GLOB 'bridge-draft-*' AND missionSource='Custom' AND validationStatus='Draft' AND rewardTokens=0 AND difficulty IS NULL AND rewardClaimedDay IS NULL AND validationReason IS NULL")
    fun bridgeDraft(id: String): MissionEntity?

    @Query("SELECT * FROM bridge_draft_receipts WHERE operationId=:operation OR idempotencyKey=:key")
    fun bridgeDraftReceipts(operation: String, key: String): List<BridgeDraftReceipt>

    @Query("SELECT * FROM bridge_draft_receipts WHERE sandboxDevice = :device AND deliveredAt IS NULL ORDER BY recordedAt, operationId")
    fun pendingBridgeDraftReceipts(device: String): List<BridgeDraftReceipt>

    @Query("UPDATE bridge_draft_receipts SET deliveredAt = :at WHERE operationId = :id AND sandboxDevice = :device AND deliveredAt IS NULL")
    fun acknowledgeBridgeDraftReceipt(id: String, device: String, at: Long)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertBridgeDraft(task: MissionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertBridgeDraftReceipt(receipt: BridgeDraftReceipt)


    @Query("SELECT * FROM history_entries ORDER BY timestampMillis DESC")
    fun getHistory(): List<HistoryEntity>

    @Query("SELECT * FROM proof_logs ORDER BY timestampMillis DESC")
    fun getProofLogs(): List<ProofLogEntity>

    @Query("SELECT * FROM token_transactions ORDER BY timestampMillis DESC")
    fun getTokenTransactions(): List<TokenTransactionEntity>

    @Query("SELECT * FROM chat_messages ORDER BY sequence DESC LIMIT :limit")
    fun getRecentChat(limit: Int): List<ChatMessageEntity>

    @Query("""
        SELECT * FROM chat_messages
        WHERE contextOwner IS NULL AND role IN ('user', 'assistant') AND (:beforeSequence IS NULL OR sequence < :beforeSequence)
        ORDER BY sequence DESC LIMIT :limit
    """)
    fun getLegacyConversationPage(beforeSequence: Long?, limit: Int): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE contextOwner = :owner ORDER BY sequence DESC LIMIT :limit")
    fun getOwnedChat(owner: String, limit: Int): List<ChatMessageEntity>

    @Query("SELECT messageId FROM chat_messages ORDER BY sequence DESC LIMIT 1")
    fun getLatestChatId(): String?

    @Query("SELECT * FROM chat_messages WHERE messageId = :id AND role = 'assistant'")
    fun findChatReply(id: String): ChatMessageEntity?

    @Query("UPDATE chat_messages SET replyVersions = :next WHERE messageId = :id AND role = 'assistant' AND replyVersions IS :expected")
    fun setChatReplyVersions(id: String, expected: String?, next: String): Int

    @Query("""
        SELECT * FROM chat_messages WHERE sequence > :after AND
        sequence < (SELECT sequence FROM chat_messages WHERE messageId = :beforeId)
        ORDER BY sequence LIMIT :limit
    """)
    fun getOlderChat(after: Long, beforeId: String, limit: Int): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertChatMessages(messages: List<ChatMessageEntity>)

    @Query("SELECT * FROM chat_memory WHERE id = 1")
    fun getChatMemory(): ChatMemoryEntity?

    @Query("SELECT * FROM chat_memory WHERE id = 1")
    fun observeChatMemory(): Flow<ChatMemoryEntity?>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertChatMemory(memory: ChatMemoryEntity)

    @Query("UPDATE chat_memory SET important = :text WHERE id = 1")
    fun setImportantChatMemory(text: String)

    @Query("""
        UPDATE chat_memory SET summary = :text, summaryRevision = summaryRevision + 1,
        summarizedThrough = COALESCE((SELECT MAX(sequence) FROM chat_messages), 0)
        WHERE id = 1
    """)
    fun editChatSummary(text: String)

    @Query("""
        UPDATE chat_memory SET summary = :text, summarizedThrough = :through
        WHERE id = 1 AND summaryRevision = :revision AND summarizedThrough = :previousThrough
    """)
    fun applyChatSummary(text: String, through: Long, revision: Long, previousThrough: Long)

    @Query("SELECT * FROM chat_memory_suggestions WHERE status = 'pending' ORDER BY createdAt DESC, `key`")
    fun observeMemorySuggestions(): Flow<List<ChatMemorySuggestionEntity>>

    @Query("SELECT * FROM chat_memory_suggestions WHERE `key` = :key AND status = 'pending'")
    fun getPendingMemorySuggestion(key: String): ChatMemorySuggestionEntity?

    @Query("SELECT * FROM chat_memory_suggestions WHERE status = 'accepted' AND text = :wording ORDER BY createdAt, `key` LIMIT 1")
    fun findAcceptedMemoryWording(wording: String): ChatMemorySuggestionEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertMemorySuggestions(suggestions: List<ChatMemorySuggestionEntity>): List<Long>

    @Query("UPDATE chat_memory_suggestions SET status = :status WHERE `key` = :key AND status = 'pending'")
    fun reviewMemorySuggestion(key: String, status: String)

    @Query("UPDATE chat_memory SET suggestionsThrough = :through WHERE id = 1 AND suggestionsThrough = :previousThrough")
    fun advanceMemorySuggestionReview(through: Long, previousThrough: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertMeta(meta: AppMetaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertMissions(missions: List<MissionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertHistory(history: List<HistoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertProofLogs(logs: List<ProofLogEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertTokenTransactions(transactions: List<TokenTransactionEntity>)

    @Query(ClearLegacyMissionsSql)
    fun clearLegacyMissions()

    @Query("DELETE FROM history_entries")
    fun clearHistory()

    @Query("DELETE FROM proof_logs")
    fun clearProofLogs()

    @Query("DELETE FROM token_transactions")
    fun clearTokenTransactions()
}

@Database(
    entities = [
        AppMetaEntity::class,
        MissionEntity::class,
        HistoryEntity::class,
        ProofLogEntity::class,
        TokenTransactionEntity::class,
        ChatMessageEntity::class,
        PromptJournalRow::class,
        ChatMemoryEntity::class,
        ChatMemorySuggestionEntity::class,
        ExpressionFeedbackEntity::class,
        ExpressionLabelEntity::class,
        ExpressionPreferenceEntity::class,
        BridgeDraftReceipt::class,
    ],
    version = 12,
    exportSchema = false,
)
abstract class BetalockerDatabase : RoomDatabase() {
    abstract fun dao(): BetalockerDao
    abstract fun expressionFeedback(): ExpressionFeedbackDao
    abstract fun promptJournal(): PromptJournalDao

    companion object {
        @Volatile private var instance: BetalockerDatabase? = null
        private val addChatPoints = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_meta ADD COLUMN chatPointsBudgetDay TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE app_meta ADD COLUMN chatPointsBudgetUsed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE history_entries ADD COLUMN pointsDelta INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val addChatMemory = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS chat_messages (sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, messageId TEXT NOT NULL, role TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL, imagePath TEXT)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_chat_messages_messageId ON chat_messages (messageId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS chat_memory (id INTEGER NOT NULL, important TEXT NOT NULL, summary TEXT NOT NULL, summarizedThrough INTEGER NOT NULL, summaryRevision INTEGER NOT NULL, PRIMARY KEY(id))")
            }
        }
        private val addMemorySuggestions = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_memory ADD COLUMN suggestionsThrough INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS chat_memory_suggestions (`key` TEXT NOT NULL, text TEXT NOT NULL, quote TEXT NOT NULL, sourceAt INTEGER NOT NULL, createdAt INTEGER NOT NULL, status TEXT NOT NULL, PRIMARY KEY(`key`))")
            }
        }

        private val addOwnedChatContext = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN contextOwner TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chat_messages_contextOwner_sequence ON chat_messages (contextOwner, sequence)")
                db.execSQL("CREATE TABLE IF NOT EXISTS reply_prompt_journal (requestId TEXT NOT NULL PRIMARY KEY, owner TEXT NOT NULL, conversation TEXT NOT NULL, message TEXT NOT NULL, version INTEGER NOT NULL, capturedAt INTEGER NOT NULL, attached INTEGER NOT NULL, projection TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_reply_prompt_journal_owner_conversation_message_version_capturedAt ON reply_prompt_journal (owner, conversation, message, version, capturedAt)")
            }
        }

        private val addBridgeDraftReceipts = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS bridge_draft_receipts (
                        operationId TEXT NOT NULL PRIMARY KEY, idempotencyKey TEXT NOT NULL,
                        title TEXT NOT NULL, taskId TEXT NOT NULL, issuedAt TEXT NOT NULL,
                        expiresAt TEXT NOT NULL, recordedAt INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_bridge_draft_receipts_idempotencyKey ON bridge_draft_receipts (idempotencyKey)")
            }
        }

        private val addSandboxTaskDrafts = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE missions ADD COLUMN bridgeCategory TEXT")
                db.execSQL("ALTER TABLE missions ADD COLUMN bridgeDetails TEXT")
                db.execSQL("ALTER TABLE missions ADD COLUMN bridgeSchedule TEXT")
                db.execSQL("ALTER TABLE missions ADD COLUMN bridgeDueAt TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN sandboxDevice TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN deliveredAt INTEGER")
            }
        }

        fun get(context: Context): BetalockerDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BetalockerDatabase::class.java,
                    "betalocker.db",
                )
                    .addMigrations(
                        addChatPoints, addChatMemory, addMemorySuggestions, addExpressionFeedback,
                        addExpressionLibrary, addExpressionPreferenceScene,
                        addOriginalLegacyMessageId,
                        addChatReplyVersions, addOwnedChatContext, addBridgeDraftReceipts, addSandboxTaskDrafts,
                    )
                    .allowMainThreadQueries()
                    .build()
                    .also { instance = it }
            }
    }
}
