package com.roulete.chastity

import org.json.JSONArray
import java.util.Locale

internal const val MemorySuggestionLimit = 240
private const val MaxSuggestionsPerReply = 2
private const val MemoryQuoteLimit = 180
internal const val ArchivedMessageExcerptLimit = 420

private fun memoryKey(text: String): String =
    text.trim().trimEnd('。', '.', '！', '!').replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

internal fun ChatMemoryContext.readSuggestions(
    raw: JSONArray,
    userText: String,
    sentAt: Long,
): List<ChatMemorySuggestionEntity> {
    val alreadySaved = saved.important.lineSequence().map { memoryKey(it.trimStart('-', '•', ' ')) }.toSet()
    val suggestions = linkedMapOf<String, ChatMemorySuggestionEntity>()
    for (index in 0 until minOf(raw.length(), MaxSuggestionsPerReply)) {
        val suggestion = raw.optJSONObject(index) ?: continue
        val text = (suggestion.opt("text") as? String)?.trim() ?: continue
        val quote = (suggestion.opt("quote") as? String)?.trim() ?: continue
        if (text.isEmpty() || text.length > MemorySuggestionLimit || quote.length !in 2..MemoryQuoteLimit) continue
        val source = suggestion.optString("source")
        val (sourceText, sourceAt) = if (source == "current") {
            userText to sentAt
        } else {
            val archived = reviewBatch.firstOrNull { it.sequence.toString() == source && it.role == "user" } ?: continue
            archived.text.take(ArchivedMessageExcerptLimit) to archived.at
        }
        if (quote !in sourceText) continue
        val key = memoryKey(text)
        if (key.isEmpty() || key in alreadySaved) continue
        suggestions.putIfAbsent(key, ChatMemorySuggestionEntity(key, text, quote, sourceAt, sentAt))
    }
    return suggestions.values.toList()
}

internal fun appendApprovedMemory(current: String, reviewed: String): String {
    val note = reviewed.trim()
    require(note.isNotEmpty()) { "请填写要收录的记忆。" }
    require(note.length <= MemorySuggestionLimit) { "这条记忆太长，请缩短后再收录。" }
    val key = memoryKey(note)
    require(key.isNotEmpty()) { "请填写要收录的记忆。" }
    if (current.lineSequence().any { memoryKey(it.trimStart('-', '•', ' ')) == key }) return current
    val updated = listOf(current.trimEnd(), note).filter(String::isNotBlank).joinToString("\n")
    require(updated.length <= ChatMemorySection.Important.limit) { "重要记忆空间已满。编辑现有记忆后再收录。" }
    return updated
}
