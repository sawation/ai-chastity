package com.roulete.chastity

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMemoryTest {
    @Test
    fun oldLocalMessagesKeepTheirTextOrderAndImageReferences() {
        val old = JSONArray(
            """[
                {"role":"user","text":"我想学习日语","at":123,"imagePath":""},
                {"role":"assistant","text":"已经记下。","at":123,"imagePath":"stored-picture.jpg"}
            ]""".trimIndent(),
        )
        val imported = chatLinesFrom(old)
        assertEquals(listOf("我想学习日语", "已经记下。"), imported.map { it.text })
        assertNull(imported[0].imagePath)
        assertEquals("stored-picture.jpg", imported[1].imagePath)
        assertEquals(listOf(123L, 123L), imported.map { it.at })
        assertNotEquals(imported[0].id, imported[1].id)
        assertEquals(imported, imported.map { it.toChatEntity().toChatLine() })
    }

    @Test
    fun decodesMemoryWithoutShowingTheModelPayloadInChat() {
        val reply = decodeCompanionReply(
            """
            好的，明天继续。
            ```json
            {"actions":[{"type":"adjust_points","delta":2,"reason":"完成晨练"}],"memory_summary":"偏好在早上训练。"}
            ```
            """.trimIndent(),
        )
        assertEquals("好的，明天继续。", reply.speech)
        assertEquals("adjust_points", reply.actions.getJSONObject(0).getString("type"))
        assertEquals("偏好在早上训练。", reply.memorySummary)
    }

    @Test
    fun stillDecodesAnInlineActionWithoutMemory() {
        val reply = decodeCompanionReply("""明白。 {"actions":[{"type":"adjust_points","delta":2}]}""")
        assertEquals("明白。", reply.speech)
        assertEquals(1, reply.actions.length())
        assertNull(reply.memorySummary)
    }

    @Test
    fun manualMemoryAndSummaryAreIncludedEvenWithoutAnArchiveBatch() {
        val memory = ChatMemoryContext(ChatMemoryEntity(important = "练习日语", summary = "习惯在早上训练"), emptyList())
        val prompt = memory.background()
        assertTrue(prompt.contains("练习日语"))
        assertTrue(prompt.contains("习惯在早上训练"))
        assertFalse(prompt.contains("memory_summary"))
        assertNull(memory.acceptedSummary("未要求的新摘要"))
    }

    @Test
    fun onlyAcceptsABoundedSummaryForARequestedBatch() {
        val batch = listOf(ChatMessageEntity(sequence = 1, messageId = "m1", role = "user", text = "练习日语", at = 42L, imagePath = null))
        val memory = ChatMemoryContext(ChatMemoryEntity(summary = "已有记录"), batch)
        val prompt = memory.background()
        assertTrue(prompt.contains("练习日语"))
        assertTrue(prompt.contains("memory_summary"))
        assertNull(memory.acceptedSummary(null))
        assertNull(memory.acceptedSummary("   "))
        assertNull(memory.acceptedSummary("字".repeat(ChatMemorySection.Summary.limit + 1)))
        assertEquals("新的摘要", memory.acceptedSummary(" 新的摘要 "))
        assertEquals("", memory.copy(saved = ChatMemoryEntity()).acceptedSummary(""))
    }
}
