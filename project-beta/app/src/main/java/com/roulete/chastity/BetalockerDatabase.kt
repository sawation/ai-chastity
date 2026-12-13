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
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.roulete.chastity.bridge.BridgeLocalBalanceSql
import com.roulete.chastity.bridge.BridgeLocalTasksSql
import com.roulete.chastity.bridge.BridgeTaskExcerpt
import com.roulete.chastity.bridge.BridgeDraftReceipt
import com.roulete.chastity.bridge.BridgeAccessRow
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
    @ColumnInfo(defaultValue = "0") val bridgeSettlementEpoch: Long = 0,
    @ColumnInfo(defaultValue = "0") val bridgeBalanceRevision: Long = 0,
    @ColumnInfo(defaultValue = "0") val bridgeTimerRevision: Long = 0,
    @ColumnInfo(defaultValue = "0") val bridgeTimerOwned: Boolean = false,
    @ColumnInfo(name = "bridgeTimerPositiveSeconds", defaultValue = "0") val bridgeTimerAdjustmentSeconds: Int = 0,
    val bridgeTimerStartedAtMillis: Long? = null,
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
    @ColumnInfo(defaultValue = "0") val bridgeRevision: Int = 0,
    @ColumnInfo(defaultValue = "0") val bridgeArchived: Boolean = false,
    val bridgeAcceptance: String? = null,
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
    @Query("SELECT * FROM bridge_access WHERE id=:id")
    fun businessRow(id: String): BridgeAccessRow?

    @Query("SELECT * FROM bridge_access WHERE pairing=:pair AND id LIKE 'inbox:%' ORDER BY issued")
    fun businessInbox(pair: String): List<BridgeAccessRow>

    @Query("DELETE FROM bridge_access WHERE id=:id AND id LIKE 'inbox:%'")
    fun removeInbox(id: String)


    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun saveBusinessRow(row: BridgeAccessRow)

    @Query("SELECT * FROM bridge_access WHERE pairing=:pair AND id LIKE 'call:%' ORDER BY issued DESC LIMIT 50")
    fun recentBusinessCalls(pair: String): List<BridgeAccessRow>

    @Query("DELETE FROM bridge_access WHERE pairing=:pair AND id NOT LIKE 'call:%' AND id NOT LIKE 'inbox:%'")
    fun revokeBusiness(pair: String)

    @Query("SELECT * FROM bridge_access WHERE pairing=:pair AND scope=:scope AND id LIKE 'call:%' ORDER BY issued DESC LIMIT 1")
    fun lastBusinessCall(pair: String, scope: String): BridgeAccessRow?

    @Query("SELECT * FROM bridge_draft_receipts WHERE operationId=:id")
    fun businessReceipt(id: String): BridgeDraftReceipt?

    @Query("""SELECT EXISTS(SELECT 1 FROM bridge_draft_receipts r JOIN token_transactions t ON t.id=r.operationId
        WHERE r.operationId=:id AND r.sandboxDevice=:device AND r.earnedPoints=:points AND r.completionClaim IS NOT NULL
        AND r.outcome='applied' AND t.delta=:points AND t.source='task' AND t.timestampMillis=r.recordedAt)""")
    fun verifiedBridgeAward(id: String, device: String, points: Int): Boolean

    @Query("DELETE FROM bridge_access WHERE id=:id AND id LIKE 'evidence:%'")
    fun removeBusinessEvidence(id: String)


    @Query("SELECT * FROM app_meta WHERE id = 'state' LIMIT 1")
    fun getMeta(): AppMetaEntity?

    @Query("SELECT * FROM missions")
    fun getMissions(): List<MissionEntity>

    @Query("SELECT * FROM missions WHERE missionSource IN ('Custom','Template','Daily') AND id NOT GLOB 'bridge-draft-*'")
    fun getOriginalCustomMissions(): List<MissionEntity>

    @Update
    fun writeOriginalCustomMission(task: MissionEntity): Int

    @Query("UPDATE app_meta SET bridgeSettlementEpoch=bridgeSettlementEpoch+1 WHERE id='state' AND bridgeSettlementEpoch=:epoch AND strictMode=0 AND proofCheckJson IS NULL")
    fun advanceSoftwareTaskEpoch(epoch: Long): Int

    @Query("SELECT * FROM missions WHERE id=:id LIMIT 1")
    fun getMission(id: String): MissionEntity?

    @Query("""
        UPDATE missions SET completed=1,rewardClaimedDay=:day,bridgeRevision=bridgeRevision+1
        WHERE id=:id AND id NOT GLOB 'bridge-draft-*' AND title=:title AND missionSource IN ('Custom','Template','Daily')
          AND completed=0 AND validationStatus='Validated' AND rewardTokens=:reward AND difficulty=:difficulty AND bridgeRevision=:taskRevision
          AND (rewardClaimedDay IS NULL OR rewardClaimedDay<>:day)
    """)
    fun completeSoftwareMission(id: String, title: String, day: String, reward: Int, difficulty: String, taskRevision: Int): Int

    @Query("""
        UPDATE app_meta SET betaTokens=:next,bridgeSettlementEpoch=bridgeSettlementEpoch+1,
            bridgeBalanceRevision=bridgeBalanceRevision+1
        WHERE id='state' AND betaTokens=:previous AND bridgeSettlementEpoch=:epoch AND bridgeBalanceRevision=:balanceRevision
          AND strictMode=0 AND proofCheckJson IS NULL
    """)
    fun settleSoftwareMission(previous: Int, next: Int, epoch: Long, balanceRevision: Long): Int

    @Query("""
        UPDATE app_meta SET lockedUntilMillis=:newEnd,bridgeTimerOwned=1,bridgeTimerPositiveSeconds=:usedSeconds,
            bridgeTimerRevision=bridgeTimerRevision+1,bridgeSettlementEpoch=bridgeSettlementEpoch+1,bridgeTimerStartedAtMillis=:started
        WHERE id='state' AND lockedUntilMillis=:oldEnd AND bridgeTimerRevision=:revision
            AND bridgeSettlementEpoch=:epoch AND bridgeTimerOwned=:owned
    """)
    fun writeSoftwareTimer(oldEnd: Long, newEnd: Long, revision: Long, epoch: Long, owned: Boolean, usedSeconds: Int, started: Long?): Int

    @Query("""
        SELECT receipt.* FROM bridge_draft_receipts AS receipt
        JOIN token_transactions AS token ON token.id=receipt.operationId
        WHERE receipt.sandboxDevice=:device AND (receipt.earnedPoints IS NOT NULL OR receipt.pointsDelta IS NOT NULL)
          AND (:cursor IS NULL OR EXISTS (
                SELECT 1 FROM bridge_draft_receipts AS anchor
                JOIN token_transactions AS anchor_token ON anchor_token.id=anchor.operationId
                WHERE anchor.operationId=:cursor AND anchor.sandboxDevice=:device
                  AND (anchor.earnedPoints IS NOT NULL OR anchor.pointsDelta IS NOT NULL)
                  AND (receipt.recordedAt<anchor.recordedAt OR
                       (receipt.recordedAt=anchor.recordedAt AND receipt.operationId>anchor.operationId))))
        ORDER BY receipt.recordedAt DESC,receipt.operationId LIMIT 13
    """)
    fun getSoftwarePointReceipts(device: String, cursor: String?): List<BridgeDraftReceipt>

    @Query("SELECT EXISTS(SELECT 1 FROM bridge_draft_receipts WHERE completionClaim=:claim)")
    fun hasSoftwareMissionClaim(claim: String): Boolean


    @Query(BridgeLocalBalanceSql)
    fun getBridgeBalance(): Int?

    @Query(BridgeLocalTasksSql)
    fun getBridgeTaskExcerpts(titles: List<String>): List<BridgeTaskExcerpt>

    @Query("SELECT * FROM missions WHERE id = :id AND id GLOB 'bridge-draft-*' AND missionSource='Custom' AND validationStatus='Draft' AND rewardTokens=0 AND difficulty IS NULL AND rewardClaimedDay IS NULL AND validationReason IS NULL")
    fun bridgeDraft(id: String): MissionEntity?

    @Query("""
        SELECT missions.title FROM missions JOIN bridge_draft_receipts AS creation ON creation.taskId=missions.id
        WHERE missions.id=:taskId AND missions.id GLOB 'bridge-draft-*' AND missions.bridgeCategory IN ('study','exercise')
          AND missions.missionSource='Custom' AND missions.validationStatus='Draft' AND missions.rewardTokens=0
          AND creation.operationId=:operation AND creation.sandboxDevice=:device AND creation.reason IS NULL
    """)
    fun sandboxDraftTitle(taskId: String, operation: String, device: String): String?

    @Query("""
        UPDATE missions SET title=:title, bridgeCategory=:category, bridgeDetails=:details,
            bridgeSchedule=:schedule, bridgeDueAt=:due, bridgeRevision=bridgeRevision+1, bridgeArchived=:archived
        WHERE id=:id AND id GLOB 'bridge-draft-*' AND missionSource='Custom' AND validationStatus='Draft'
          AND rewardTokens=0 AND completed=0 AND difficulty IS NULL
          AND rewardClaimedDay IS NULL AND validationReason IS NULL AND bridgeCategory IS NOT NULL
          AND bridgeArchived=0 AND bridgeRevision=:revision
    """)
    fun reviseSandboxDraft(id: String, revision: Int, title: String, category: String?, details: String?,
        schedule: String?, due: String?, archived: Boolean): Int

    @Query("UPDATE bridge_draft_receipts SET requestDigest=:digest WHERE operationId=:id AND requestDigest IS NULL")
    fun freezeSandboxDraftIdentity(id: String, digest: String)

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

    @Query("""
        DELETE FROM token_transactions
        WHERE NOT EXISTS (
            SELECT 1 FROM bridge_draft_receipts AS receipt
            WHERE receipt.operationId=token_transactions.id AND receipt.sandboxDevice IS NOT NULL
              AND (receipt.earnedPoints IS NOT NULL OR receipt.pointsDelta IS NOT NULL))
    """)
    fun clearUnretainedTokenTransactions()

    @Query("DELETE FROM token_transactions")
    fun clearTokenTransactions()
}

internal class SoftwareDatabaseRequired : IllegalStateException(
    "此数据库含纯软件结算，当前构建未打开它。请使用兼容的纯软件构建。",
)

internal fun requireCompatibleSoftwareDatabase(softwareBuild: Boolean, writeEpoch: Long) {
    if (!softwareBuild && writeEpoch > 0) throw SoftwareDatabaseRequired()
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
        BridgeDraftReceipt::class, BridgeAccessRow::class,
    ],
    version = 20,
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

        private val reviseSandboxTaskDrafts = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE missions ADD COLUMN bridgeRevision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE missions ADD COLUMN bridgeArchived INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN requestDigest TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN outcome TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN reason TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN taskRevision INTEGER")
            }
        }

        private val addSoftwareSettlements = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_meta ADD COLUMN bridgeSettlementEpoch INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN completionClaim TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN earnedPoints INTEGER")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_bridge_draft_receipts_completionClaim ON bridge_draft_receipts (completionClaim)")
            }
        }

        private val addSoftwarePointAdjustments = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_meta ADD COLUMN bridgeBalanceRevision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN pointsDelta INTEGER")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN balanceVersion INTEGER")
            }
        }

        private val addSoftwareTimer = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_meta ADD COLUMN bridgeTimerRevision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE app_meta ADD COLUMN bridgeTimerOwned INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE app_meta ADD COLUMN bridgeTimerPositiveSeconds INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN timerVersion INTEGER")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN timerBeforeEndMillis INTEGER")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN timerAfterEndMillis INTEGER")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN timerBeforeRemainingSeconds INTEGER")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN timerAfterRemainingSeconds INTEGER")
            }
        }

        private val addSoftwareTaskReports = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN taskReportJson TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN taskReportSharesText INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val addSoftwareStateReports = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_meta ADD COLUMN bridgeTimerStartedAtMillis INTEGER")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN stateReportJson TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN stateReportType TEXT")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN balanceBefore INTEGER")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN balanceAfter INTEGER")
                db.execSQL("ALTER TABLE bridge_draft_receipts ADD COLUMN softwareEntryReason TEXT")
            }
        }

        private val addTaskAcceptance = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE missions ADD COLUMN bridgeAcceptance TEXT")
            }
        }

        private val addBridgeAccess = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS bridge_access (id TEXT NOT NULL PRIMARY KEY, pairing TEXT NOT NULL, scope TEXT NOT NULL, mode TEXT NOT NULL, issued INTEGER NOT NULL, expiry INTEGER NOT NULL, singleUse INTEGER NOT NULL, nonce TEXT NOT NULL, result TEXT NOT NULL)")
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
                        addChatReplyVersions, addOwnedChatContext, addBridgeDraftReceipts, addSandboxTaskDrafts, reviseSandboxTaskDrafts, addSoftwareSettlements, addSoftwarePointAdjustments, addSoftwareTimer, addSoftwareTaskReports, addSoftwareStateReports, addTaskAcceptance, addBridgeAccess,
                    )
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME) return
                            val epoch = db.query("SELECT bridgeSettlementEpoch FROM app_meta WHERE id='state' LIMIT 1")
                                .use { if (it.moveToFirst()) it.getLong(0) else 0L }
                            requireCompatibleSoftwareDatabase(false, epoch)
                        }
                    })
                    .allowMainThreadQueries()
                    .build()
                    .also { instance = it }
            }
    }
}
