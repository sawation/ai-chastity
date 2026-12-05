package com.roulete.chastity

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMemorySuggestionsTest {
    @Test
    fun candidatesCanUseThisMessageAndAnOlderUserMessage() {
        val older = ChatMessageEntity(5L, "old", "user", "我打算长期学日语。", 10L, null)
        val memory = ChatMemoryContext(ChatMemoryEntity(summarizedThrough = 20L), emptyList(), listOf(older))
        val reply = decodeCompanionReply(
            """
            挺好。
            ```json
            {"actions":[],"memory_suggestions":[{"text":"偏好早上跑步","source":"current","quote":"我喜欢早上跑步"},{"text":"长期学日语","source":"5","quote":"长期学日语"}]}
            ```
            """.trimIndent(),
        )
        assertEquals("挺好。", reply.speech)
        assertEquals(0, reply.actions.length())
        val candidates = memory.readSuggestions(checkNotNull(reply.memorySuggestions), "我喜欢早上跑步，最近也开始做记录。", 20L)
        assertEquals(listOf("偏好早上跑步", "长期学日语"), candidates.map { it.text })
        assertEquals(listOf("我喜欢早上跑步", "长期学日语"), candidates.map { it.quote })
        assertEquals(listOf(20L, 10L), candidates.map { it.sourceAt })
        assertTrue(candidates.all { it.status == "pending" })
        assertTrue(memory.background().contains("\"source\":\"5\""))
        assertFalse(memory.background().contains("memory_summary"))
    }

    @Test
    fun inventedQuotesAndAssistantMessagesAreNotEvidence() {
        val older = ChatMessageEntity(5L, "old", "assistant", "长期学日语。", 10L, null)
        val memory = ChatMemoryContext(ChatMemoryEntity(), emptyList(), listOf(older))
        val candidates = memory.readSuggestions(
            JSONArray("""[
                {"text":"偏好早上跑步","source":"current","quote":"不存在的原话"},
                {"text":"长期学日语","source":"5","quote":"长期学日语"}
            ]"""),
            "想做些运动。",
            20L,
        )
        assertTrue(candidates.isEmpty())
    }

    @Test
    fun skipsAnAlreadyConfirmedMemoryAndOnlyKeepsDistinctSuggestions() {
        val memory = ChatMemoryContext(ChatMemoryEntity(important = "- 长期学日语"), emptyList())
        val saved = JSONArray("""[{"text":"长期学日语。","source":"current","quote":"长期学日语"}]""")
        assertTrue(memory.readSuggestions(saved, "我想长期学日语。", 20L).isEmpty())
        val repeated = JSONArray("""[
            {"text":"偏好早上跑步","source":"current","quote":"早上跑步"},
            {"text":"偏好早上跑步。","source":"current","quote":"早上跑步"}
        ]""")
        assertEquals(1, memory.readSuggestions(repeated, "喜欢早上跑步。", 20L).size)
    }

    @Test
    fun confirmationAppendsUserEditedTextAndPreservesExistingNotes() {
        val existing = "每天记录阅读"
        assertEquals("每天记录阅读\n想长期学日语", appendApprovedMemory(existing, " 想长期学日语 "))
        assertEquals(existing, appendApprovedMemory(existing, "每天记录阅读。"))
        assertThrows(IllegalArgumentException::class.java) { appendApprovedMemory(existing, " ") }
        assertThrows(IllegalArgumentException::class.java) {
            appendApprovedMemory("字".repeat(ChatMemorySection.Important.limit), "留着核对")
        }
    }
}
