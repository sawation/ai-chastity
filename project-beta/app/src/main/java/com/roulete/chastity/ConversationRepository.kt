package com.roulete.chastity

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import org.json.JSONArray

internal val addOriginalLegacyMessageId = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE chat_messages ADD COLUMN legacyOriginalId TEXT")
    }
}

internal enum class ConversationRole { User, Model }

internal enum class ConversationMessageKind {
    Text, Image, GeneratedImage, Voice, ToolCall, ToolReceipt, Feedback, Revision,
}

/** Conversation content is inert. A kind does not grant an execution capability. */
internal data class ConversationMessage(
    val id: String,
    val originalId: String?,
    val ordinal: Long,
    val atMillis: Long?,
    val role: ConversationRole,
    val kind: ConversationMessageKind,
    val text: String? = null,
    val attachmentRef: String? = null,
    val relatedMessageId: String? = null,
    val selected: Boolean = false,
    val provider: String? = null,
    val model: String? = null,
    val legacyRowId: String? = null,
    val replyVersions: String? = null,
    val promptMessageId: String? = null,
    val promptVersion: Int = 0,
)

internal data class ConversationSnapshot(val id: String, val messages: List<ConversationMessage>, val revision: java.util.UUID? = null)
internal data class LegacyConversationPage(val history: ConversationSnapshot, val olderBefore: Long?)

internal sealed interface ConversationHistorySource {
    data class Ordinary(val messages: MessageRepository, val limit: Int, val ratedIds: Set<String> = emptySet()) : ConversationHistorySource
    data class UnlockedArchive(val history: EncryptedChatHistory) : ConversationHistorySource
}

internal class MessageRepository(private val legacy: BetalockerDao) {
    fun recentLegacy(limit: Int): List<ChatLine> = legacy.getRecentChat(limit).asReversed().map { it.toChatLine() }

    /** Uses the original uniqueness and caller transaction, preserving sequence-based memory cursors. */
    fun appendLegacy(messages: List<ChatLine>) {
        if (messages.isEmpty()) return
        val last = legacy.getLatestChatId()
        val unsaved = messages.drop(messages.indexOfLast { it.id == last } + 1)
        if (unsaved.isNotEmpty()) legacy.insertChatMessages(unsaved.map { it.toChatEntity() })
    }

    /** Called only while the original Room conversation is empty and inside its transaction. */
    fun importLegacyPreferences(messages: JSONArray, backupDirectory: File) {
        if (messages.length() == 0 || legacy.getLatestChatId() != null) return
        val bytes = messages.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size.toLong() <= LegacyBackupMaxBytes)
        val source = dialogueFingerprint(bytes)
        // Preserve V1's original active window and leave older rows out of its existing memory cursor.
        val rows = buildList {
            for (index in messages.length() - 1 downTo 0) {
                val row = messages.optJSONObject(index) ?: continue
                val role = (row.opt("role") as? String).orEmpty()
                val text = (row.opt("text") as? String).orEmpty()
                val image = (row.opt("imagePath") as? String)?.takeIf(String::isNotBlank)
                if (role.isBlank() || (text.isBlank() && image == null)) continue
                add(ChatMessageEntity(
                    messageId = "$PreferenceIdPrefix$source:$index",
                    role = role,
                    text = text,
                    at = row.optLong("at", 0),
                    imagePath = image,
                    legacyOriginalId = (row.opt("messageId") as? String)?.takeIf(String::isNotBlank)
                        ?: (row.opt("id") as? String)?.takeIf(String::isNotBlank),
                ))
                if (size == ChatHistoryWindow) break
            }
        }.asReversed()
        if (rows.isEmpty()) return
        val backup = File(backupDirectory, "$source.json")
        if (backup.exists()) check(backup.length() == bytes.size.toLong() && backup.readBytes().contentEquals(bytes))
        else writeDialogueLocalFile(backup, bytes, LegacyBackupMaxBytes)
        legacy.insertChatMessages(rows)
        check(legacy.getLatestChatId() == rows.last().messageId)
    }

    fun legacyConversation(limit: Int, ratedMessageIds: Set<String> = emptySet()): ConversationSnapshot =
        ConversationSnapshot(
            LegacyConversationId,
            legacy.getRecentChat(limit).asReversed().flatMap { it.asConversationMessages(ratedMessageIds) },
        )

    fun legacyHistoryPage(beforeSequence: Long?): LegacyConversationPage {
        val rows = legacy.getLegacyConversationPage(beforeSequence, ChatHistoryWindow + 1)
        val displayed = rows.take(ChatHistoryWindow)
        return LegacyConversationPage(
            ConversationSnapshot(LegacyConversationId, displayed.asReversed().flatMap { it.asConversationMessages(emptySet()) }),
            displayed.lastOrNull()?.sequence.takeIf { rows.size > ChatHistoryWindow },
        )
    }

    fun hasReply(id: String, expectedVersions: String?): Boolean =
        legacy.findChatReply(id)?.let { it.replyVersions == expectedVersions } == true

    fun updateReplyVersions(id: String, expectedVersions: String?, updated: ChatReplyVersions): Boolean =
        legacy.setChatReplyVersions(id, expectedVersions, updated.encode()) == 1

    companion object {
        const val LegacyConversationId = "legacy-chat"
    }
}

private const val LegacyBackupMaxBytes = 32 * 1024 * 1024L
private const val PreferenceIdPrefix = "preferences-v1:"

internal class ConversationRepository(private val root: File) {
    val legacyArchives = File(root, "dialogue-v2-archives")
    private val importedArchives = File(root, "conversation-imports")
    private val archiveBackups = File(root, "conversation-import-backups")

    /** The caller obtains an unlocked store and explicit import approval before reaching this entry. */
    fun importArchive(source: DialogueV2History, destinationName: String): ArchiveImportResult =
        source.importSnapshot(legacyArchives, importedArchives, archiveBackups, destinationName)

    fun openImportedArchive(name: String, passphrase: CharArray): ConversationSnapshot =
        DialogueV2History.unlock(importedArchives, name, passphrase).use { archive ->
            val snapshot = archive.load()
            val provenance = checkNotNull(snapshot.importSource)
            snapshot.asConversation("import:${provenance.archiveId}:${snapshot.revision}")
        }

    fun loadHistory(source: ConversationHistorySource): ConversationSnapshot = when (source) {
        is ConversationHistorySource.Ordinary -> source.messages.legacyConversation(source.limit, source.ratedIds)
        is ConversationHistorySource.UnlockedArchive -> {
            val snapshot = source.history.load()
            val id = source.history.conversationId()
            snapshot.asConversation(id, "$id:${snapshot.revision}")
        }
    }
}

internal fun ChatMessageEntity.asConversationMessages(ratedMessageIds: Set<String>): List<ConversationMessage> {
    val dialogueRole = when (role) {
        "user" -> ConversationRole.User
        "assistant" -> ConversationRole.Model
        // Legacy operational events remain solely in the old viewer.
        else -> return emptyList()
    }
    val internalId = "legacy-message:$sequence"
    val kind = when {
        imagePath == null -> ConversationMessageKind.Text
        dialogueRole == ConversationRole.Model -> ConversationMessageKind.GeneratedImage
        else -> ConversationMessageKind.Image
    }
    val message = ConversationMessage(
        internalId, if (messageId.startsWith(PreferenceIdPrefix)) legacyOriginalId else messageId,
        sequence, at, dialogueRole, kind,
        text = text, attachmentRef = imagePath, provider = expressionProvider, model = expressionModel, legacyRowId = messageId,
        replyVersions = replyVersions,
    )
    return if (messageId in ratedMessageIds) listOf(
        message,
        ConversationMessage(
            "$internalId:feedback", messageId, sequence, null, ConversationRole.User,
            ConversationMessageKind.Feedback, relatedMessageId = internalId,
        ),
    ) else listOf(message)
}

private fun DialogueHistorySnapshot.asConversation(snapshotId: String, rowScope: String = snapshotId): ConversationSnapshot {
    val messages = turns.flatMapIndexed { index, turn ->
        val prefix = "$rowScope:$index"
        val prompt = ConversationMessage(
            "$prefix:user", null, index.toLong(), turn.atMillis, ConversationRole.User,
            ConversationMessageKind.Text, text = turn.user,
        )
        listOf(prompt) + turn.versions.mapIndexed { version, reply ->
            ConversationMessage(
                "$prefix:model:$version", null, index.toLong(), turn.atMillis, ConversationRole.Model,
                if (version == 0) ConversationMessageKind.Text else ConversationMessageKind.Revision,
                text = reply, relatedMessageId = if (version == 0) prompt.id else "$prefix:model:0",
                selected = version == turn.selectedVersion,
                promptMessageId = turn.promptMessageId?.toString(), promptVersion = version,
            )
        }
    }
    return ConversationSnapshot(snapshotId, messages, revision)
}
