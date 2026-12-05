package com.roulete.chastity

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SiwcResponsesTest {
    @Test
    fun requestUsesStreamingAndStringImageUrls() {
        val url = "data:image/jpeg;base64,abcd"
        val content = JSONArray().put(SiwcResponses.text("测试")).put(SiwcResponses.image(url))
        val request = SiwcResponses.request("test-model", "low", content)
        assertTrue(request.getBoolean("stream"))
        assertFalse(request.getBoolean("store"))
        assertEquals("low", request.getJSONObject("reasoning").getString("effort"))
        val message = request.getJSONArray("input").getJSONObject(0)
        assertEquals("user", message.getString("role"))
        assertEquals("测试", message.getJSONArray("content").getJSONObject(0).getString("text"))
        assertEquals(url, message.getJSONArray("content").getJSONObject(1).get("image_url"))
    }

    @Test
    fun returnsReplyOnlyAfterCompletedEvent() {
        val events = """
            : keepalive

            event: response.output_text.delta
            data: {"type":"response.output_text.delta","delta":"你"}

            data: {"type":"response.output_text.delta","delta":"好"}

            event: response.completed
            data: {"type":"response.completed",
            data: "response":{"output":[]}}

        """.trimIndent() + "\n"
        assertEquals("你好", SiwcResponses.read(events.reader().buffered()))
    }

    @Test
    fun readsCompletedResponseText() {
        val events = "data: " +
            """{"type":"response.completed","response":{"output":[{"type":"message","content":[{"type":"output_text","text":"Pong"}]}]}}""" +
            "\n\n"
        assertEquals("Pong", SiwcResponses.read(events.reader().buffered()))
    }

    @Test
    fun reportsErrorsAndRejectsPartialReplies() {
        val partial = """data: {"type":"response.output_text.delta","delta":"partial"}""" + "\n\n"
        val failed = """data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}""" + "\n\n"
        val incomplete = """data: {"type":"response.incomplete","response":{}}""" + "\n\n"
        assertEquals("ChatGPT 额度不可用，或请求太频繁。", readError(partial + failed))
        assertEquals("ChatGPT 生成的回复未完成，请重试。", readError(partial + incomplete))
        assertEquals("ChatGPT 回复连接提前结束，请重试。", readError(partial))
    }

    private fun readError(events: String): String? =
        assertThrows(IllegalStateException::class.java) {
            SiwcResponses.read(events.reader().buffered())
        }.message
}
