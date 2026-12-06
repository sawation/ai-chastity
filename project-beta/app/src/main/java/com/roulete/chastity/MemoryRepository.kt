package com.roulete.chastity

import java.io.File
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val RurikoMemoryRole = "ruriko"
private const val MemoryEntryLimit = 64
internal const val RoleMemoryPromptBudget = 220

/** Fixed, user-selected facts are the only shareable projection of this local memory. */
internal enum class RoleMemoryFact(val label: String, val wording: String, val topics: List<String>) {
    ShortPractice("偏好 · 短练习", "用户偏好把日语练习拆成短步骤。", listOf("日语", "练习", "复习", "japanese")),
    ExampleFirst("偏好 · 先看例句", "用户偏好先看例句再看语法说明。", listOf("例句", "语法", "文法", "grammar")),
    ReviewVocabulary("约定 · 复习词汇", "用户确认过以复习词汇作为学习约定。", listOf("词汇", "单词", "词语", "vocabulary")),
    ConversationPractice("摘要 · 日常会话", "用户目前在练习日语日常会话。", listOf("日语", "会话", "口语", "conversation")),
    ReadingPractice("摘要 · 短文阅读", "用户目前在练习日语短文阅读。", listOf("阅读", "短文", "读解", "reading")),
}

internal data class ReviewedMemoryOrigin(val key: String, val sourceAt: Long, val createdAt: Long)

internal fun reviewedLegacyOrigin(
    current: ChatMemoryEntity?,
    source: ChatMemorySuggestionEntity?,
    wording: String,
): ReviewedMemoryOrigin? {
    if (source?.status != "accepted" || source.text != wording) return null
    if (current?.important?.lineSequence()?.none { it.trim() == wording } != false) return null
    return ReviewedMemoryOrigin(source.key, source.sourceAt, source.createdAt)
}

internal data class RoleMemoryEntry(
    val id: String,
    val note: String,
    val fact: RoleMemoryFact,
    val approvedAt: Long,
    val revokedAt: Long? = null,
    val origin: ReviewedMemoryOrigin? = null,
)

internal fun interface RoleMemorySource {
    fun relevantFacts(requestRole: String, query: String): List<RoleMemoryFact>
}

internal class MemoryRepository private constructor(
    private val document: DialogueV2History.SealedDocument,
    private val roleId: String,
) : AutoCloseable, RoleMemorySource {
    val conversations = OwnedConversations(document)
    internal fun owns(storage: DialogueV2History.SealedDocument): Boolean = document === storage
    fun entries(): List<RoleMemoryEntry> = document.read(::decode)

    fun approve(note: String, fact: RoleMemoryFact, origin: ReviewedMemoryOrigin? = null, now: Long = System.currentTimeMillis()) {
        val reviewed = note.trim()
        require(reviewed.length <= MemorySuggestionLimit)
        require(reviewed.none { it.isISOControl() && it != '\n' })
        document.update { root ->
            val entries = decode(root)
            val previous = entries.indexOfFirst { it.note == reviewed && it.fact == fact && it.origin == origin }
            if (previous >= 0 && entries[previous].revokedAt == null) return@update false
            val updated = entries.toMutableList()
            if (previous >= 0) {
                updated[previous] = entries[previous].copy(approvedAt = now, revokedAt = null)
            } else {
                require(entries.size < MemoryEntryLimit) { "该角色记忆档案已满。" }
                updated += RoleMemoryEntry(UUID.randomUUID().toString(), reviewed, fact, now, origin = origin)
            }
            encode(root, updated)
            true
        }
    }

    fun revoke(id: String, now: Long = System.currentTimeMillis()) {
        document.update { root ->
            val entries = decode(root)
            if (entries.none { it.id == id && it.revokedAt == null }) return@update false
            encode(root, entries.map { if (it.id == id) it.copy(revokedAt = now) else it })
            true
        }
    }

    override fun relevantFacts(requestRole: String, query: String): List<RoleMemoryFact> {
        if (requestRole != roleId || query.isBlank()) return emptyList()
        val topic = query.lowercase(Locale.ROOT)
        return entries().asSequence().filter { it.revokedAt == null }
            .map { it.fact to it.fact.topics.count(topic::contains) }
            .filter { it.second > 0 }
            .distinctBy { it.first }
            .sortedWith(compareByDescending<Pair<RoleMemoryFact, Int>> { it.second }.thenBy { it.first.ordinal })
            .take(2)
            .map { it.first }
            .toList()
    }

    override fun close() = document.close()

    fun reviewedFactsFor(requestRole: String): List<RoleMemoryFact> {
        if (requestRole != roleId) return emptyList()
        return entries().filter { it.revokedAt == null }.map(RoleMemoryEntry::fact).distinct()
    }

    companion object {
        fun open(root: File, roleId: String, profile: String, passphrase: CharArray, create: Boolean): MemoryRepository {
            val document = DialogueV2History.openMemoryDocument(File(root, "role-memory"), roleId, profile, passphrase, create)
            val repository = MemoryRepository(document, roleId)
            try {
                repository.entries()
                return repository
            } catch (failure: Exception) {
                repository.close()
                throw failure
            }
        }

        private fun decode(root: JSONObject): List<RoleMemoryEntry> {
            check(root.getString("format") == "role-memory-v1")
            val rows = root.getJSONArray("entries")
            check(rows.length() <= MemoryEntryLimit)
            return List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                RoleMemoryEntry(
                    id = row.getString("id"),
                    note = row.getString("note"),
                    fact = RoleMemoryFact.valueOf(row.getString("fact")),
                    approvedAt = row.getLong("approvedAt"),
                    revokedAt = if (row.has("revokedAt")) row.getLong("revokedAt") else null,
                    origin = row.optJSONObject("origin")?.let {
                        ReviewedMemoryOrigin(it.getString("key"), it.getLong("sourceAt"), it.getLong("createdAt"))
                    },
                )
            }
        }

        private fun encode(root: JSONObject, entries: List<RoleMemoryEntry>) {
            root.put("entries", JSONArray(entries.map { entry ->
                JSONObject()
                    .put("id", entry.id).put("note", entry.note).put("fact", entry.fact.name)
                    .put("approvedAt", entry.approvedAt).put("revokedAt", entry.revokedAt)
                    .apply {
                        entry.origin?.let { origin ->
                            put("origin", JSONObject().put("key", origin.key).put("sourceAt", origin.sourceAt)
                                .put("createdAt", origin.createdAt))
                        }
                    }
            }))
        }
    }
}
