package com.roulete.chastity

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatContinuityTest {
    @get:Rule val root = TemporaryFolder()

    private val options = ChatContinuity()

    @Test
    fun actualSiwcPathCarriesShortFollowUpAndKeepsCurrentMessageLast(): Unit = runBlocking {
        val pipeline = UnifiedChat(testRurikoPersona())
        val rows = listOf(
            ChatLine("user", "晚上好", at = 1),
            ChatLine("assistant", "合成回复甲", at = 1),
            ChatLine("user", "还行吧", at = 2),
            ChatLine("assistant", "合成回复乙", at = 2),
        )
        val capture = PromptRequestCapture()
        lateinit var syntheticWire: JSONObject
        val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "", capture = capture) { bytes ->
            val request = JSONObject(bytes.toString(Charsets.UTF_8))
            syntheticWire = request
            val items = request.getJSONArray("input")
            assertEquals(listOf("user", "assistant", "user", "assistant", "user"),
                (0 until items.length()).map { items.getJSONObject(it).getString("role") })
            assertEquals("晚上好", items.getJSONObject(0).getString("content"))
            assertEquals("合成回复乙", items.getJSONObject(3).getString("content"))
            assertEquals("你呢", items.getJSONObject(4).getJSONArray("content").getJSONObject(0).getString("text"))
            assertFalse(request.getString("instructions").contains("合成回复乙"))
            assertFalse(request.has("tools"))
            capture.bodyWritten()
            "第三条合成回复"
        }
        val result = pipeline.send(UnifiedConversationMode.Temporary, "你呢", 0, false, true,
            RoleMemorySource { _, _ -> error("Temporary chat must not read approved memory") }, endpoint,
            approvedRecentTurns = DialogueContextBuilder.turns(rows, options.rounds), continuity = options)
        assertTrue(result is UnifiedChatResult.Sent)
        val record = requireNotNull(capture.snapshot)
        assertEquals(listOf(1L, 1L, 2L, 2L), record.messages.drop(1).dropLast(1).map { it.atMillis })
        assertEquals(PromptWireRole.Assistant, record.messages[2].role)
        assertFalse(record.encodePromptSnapshot().toString().contains("合成回复乙"))
        System.getenv("BETA_CONTINUITY_FIXTURE_OUT")?.let { file ->
            File(file).writeText(JSONObject().put("network", "synthetic fixture")
                .put("request", syntheticWire).put("inspector", record.encodePromptSnapshot()).toString(2))
        }
    }

    @Test
    fun archiveReopensOnlySameVerifiedScopeHistoryAndOptOutSendsOneItem(): Unit = runBlocking {
        val directory = root.newFolder()
        val pass = "synthetic-local-passphrase"
        val owner = verifiedSiwcChatScope("synthetic-owner-a")
        val other = verifiedSiwcChatScope("synthetic-owner-b")
        val pipeline = UnifiedChat(testRurikoPersona())
        fun endpoint(read: (JSONObject) -> Unit) = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "") {
            read(JSONObject(it.toString(Charsets.UTF_8)))
            "本地合成回复"
        }
        DialogueV2History.create(directory, "合成对话", pass.toCharArray()).use { archive ->
            assertTrue(pipeline.send(UnifiedConversationMode.Archive, "我刚养了一盆薄荷", 0, false, false, null,
                endpoint { assertEquals(1, it.getJSONArray("input").length()) }, archive = archive,
                continuity = options, accountScope = owner, at = 12) is UnifiedChatResult.Sent)
        }
        DialogueV2History.unlock(directory, "合成对话", pass.toCharArray()).use { archive ->
            fun storedCount(expected: Int) = endpoint { assertEquals(expected, it.getJSONArray("input").length()) }
            assertTrue(pipeline.send(UnifiedConversationMode.Archive, "它怎么样呢", 0, false, false, null,
                endpoint {
                    assertEquals(3, it.getJSONArray("input").length())
                    assertTrue(it.getJSONArray("input").getJSONObject(0).getString("content").contains("薄荷"))
                }, archive = archive, continuity = options, accountScope = owner, at = 13) is UnifiedChatResult.Sent)
            assertTrue(pipeline.send(UnifiedConversationMode.Archive, "换个话题", 0, false, false, null,
                storedCount(1), archive = archive, continuity = options, accountScope = other) is UnifiedChatResult.Sent)
            assertTrue(pipeline.send(UnifiedConversationMode.Archive, "关闭历史", 0, false, false, null,
                storedCount(1), archive = archive, continuity = options.copy(enabled = false), accountScope = owner) is UnifiedChatResult.Sent)
        }
    }

    @Test
    fun nativeWindowKeepsNewestCompletePairsAndAllowsThreeAlternatives(): Unit = runBlocking {
        val turns = List(23) { i -> DialogueV2Turn("第${i}轮" + "春风".repeat(180), "街景".repeat(180)) }
        val pipeline = UnifiedChat(testRurikoPersona())
        val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "") { bytes ->
            val items = JSONObject(bytes.toString(Charsets.UTF_8)).getJSONArray("input")
            assertTrue(items.length() in 3..39)
            assertTrue(items.getJSONObject(items.length() - 3).getString("content").startsWith("第22轮"))
            "合成回复"
        }
        assertTrue(pipeline.send(UnifiedConversationMode.Ordinary, "然后呢？", 0, false, false, null, endpoint,
            approvedRecentTurns = turns, continuity = options) is UnifiedChatResult.Sent)
        var versions = ChatReplyVersions()
        repeat(3) { i -> versions = requireNotNull(versions.added("原回复", ChatReplyVersion("候选$i", null, null))) }
        assertEquals(3, ChatReplyVersions.decode(versions.encode()).alternatives.size)
        assertNull(versions.added("原回复", ChatReplyVersion("另一条", null, null)))
    }

    @Test
    fun snapshotJournalRecordsBeforeTransportAndLinksOnlyCompletedVersion(): Unit = runBlocking {
        val fake = MemoryJournal()
        val owner = verifiedSiwcChatScope("synthetic-owner-a")
        val journal = PersistentPromptJournal(fake, owner, "room-a")
        val capture = journal.capture("reply", 2)
        val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "", capture = capture) { bytes ->
            assertTrue(bytes.toString(Charsets.UTF_8).contains("SYNTHETIC_PRIVATE_MARKER"))
            assertEquals(PromptWireOutcome.Pending, journal.latest()?.outcome)
            assertNull(journal.forReply("reply", 2))
            capture.bodyWritten()
            capture.httpStatus(200)
            capture.completedUsage(PromptUsage(865, 23, 888))
            "模拟回复"
        }
        val pipe = UnifiedChat(testRurikoPersona())
        assertTrue(pipe.send(UnifiedConversationMode.Ordinary, "你好 SYNTHETIC_PRIVATE_MARKER", 0, false, false, null, endpoint,
            continuity = options) is UnifiedChatResult.Sent)
        assertEquals(1, journal.attach(requireNotNull(capture.snapshot)))
        val reopened = PersistentPromptJournal(fake, owner, "room-a")
        assertEquals(PromptUsage(865, 23, 888), reopened.forReply("reply", 2)?.usage)
        assertNull(reopened.forReply("reply", 0))
        assertNull(PersistentPromptJournal(fake, owner, "room-b").latest())
        assertNull(PersistentPromptJournal(fake, verifiedSiwcChatScope("synthetic-owner-b"), "room-a").latest())
        assertFalse(fake.rows.values.single().projection.contains("SYNTHETIC_PRIVATE_MARKER"))
        reopened.clear()
        assertNull(journal.latest())
    }

    private class MemoryJournal : PromptJournalDao {
        val rows = linkedMapOf<String, PromptJournalRow>()
        override fun insert(row: PromptJournalRow) { check(rows.putIfAbsent(row.requestId, row) == null) }
        private fun scoped(owner: String, conversation: String) = rows.values.filter { it.owner == owner && it.conversation == conversation }
        override fun finish(owner: String, conversation: String, id: String, projection: String): Int {
            val row = scoped(owner, conversation).firstOrNull { it.requestId == id } ?: return 0
            rows[id] = row.copy(projection = projection)
            return 1
        }
        override fun attach(owner: String, conversation: String, id: String): Int {
            val row = scoped(owner, conversation).firstOrNull { it.requestId == id } ?: return 0
            rows[id] = row.copy(attached = true)
            return 1
        }
        override fun forReply(owner: String, conversation: String, message: String, version: Int): String? =
            scoped(owner, conversation).lastOrNull { it.message == message && it.version == version && it.attached }?.projection
        override fun latest(owner: String, conversation: String): String? = scoped(owner, conversation).lastOrNull()?.projection
        override fun clear(owner: String, conversation: String) { scoped(owner, conversation).forEach { rows.remove(it.requestId) } }
    }
}
