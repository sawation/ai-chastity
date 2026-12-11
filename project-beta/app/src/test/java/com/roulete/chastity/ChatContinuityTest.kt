package com.roulete.chastity

import java.io.File
import javax.crypto.spec.SecretKeySpec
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

    @Test
    fun protectedBodyRemainsBoundToScopeAndVariantAcrossUnlockAndJournalReopen(): Unit = runBlocking {
        val fake = MemoryJournal()
        val directory = root.newFolder()
        val owner = verifiedSiwcChatScope("synthetic-owner-body")
        val other = verifiedSiwcChatScope("synthetic-other-body")
        val response = "测试的合成响应。"
        val current = "阳台上有一盆薄荷。\nAuthorization: Bearer fixture-secret\niVBORw0KGgoAAAANSUhEUgAAAAEAAAAB"
        val preceding = listOf(DialogueV2Turn("前文提到红茶", listOf("我们刚谈过红茶"), atMillis = 11))
        val approval = RoleMemorySource { _, _ -> listOf(RoleMemoryFact.ExampleFirst) }
        val pipe = UnifiedChat(testRurikoPersona())
        val vault = DialogueV2History.create(directory, "合成隔离", "synthetic-test-password".toCharArray())
        val conversation = vault.conversationId()
        val journal = PersistentPromptJournal(fake, owner, conversation, vault.promptBodyProtection())
        repeat(4) { version ->
            val capture = journal.capture("reply", version, includeLocalText = version != 0)
            val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "", capture = capture) { packet ->
                val pending = checkNotNull(journal.latest())
                assertEquals(PromptWireOutcome.Pending, pending.outcome)
                assertTrue(packet.toString(Charsets.UTF_8).contains("阳台上有一盆薄荷"))
                assertTrue(pending.messages.all { row -> row.parts.none { it.localText != null } })
                capture.bodyWritten()
                response
            }
            assertTrue(pipe.send(UnifiedConversationMode.Ordinary, "$version $current", 0, false, false, approval, endpoint,
                approvedRecentTurns = preceding, continuity = options) is UnifiedChatResult.Sent)
            assertEquals(1, journal.attach(checkNotNull(capture.snapshot)))
        }
        val stored = fake.rows.values.toList()
        assertTrue(stored.none { "薄荷" in it.projection || "fixture-secret" in it.projection || "base64" in it.projection })
        val protected = stored.last()
        vault.close()
        val wrongKey = AesPromptBodyProtection { SecretKeySpec(ByteArray(32) { 5 }, "AES") }
        assertTrue(runCatching { protected.decode(wrongKey) }.isFailure)
        DialogueV2History.unlock(directory, "合成隔离", "synthetic-test-password".toCharArray()).use { reopened ->
            val cipher = reopened.promptBodyProtection()
            val reader = PersistentPromptJournal(fake, owner, conversation, cipher)
            val old = reader.reveal(checkNotNull(reader.forReply("reply", 0)))
            assertTrue(old.messages.all { row -> row.parts.none { it.localText != null } })
            (1..3).forEach { version ->
                val view = reader.reveal(checkNotNull(reader.forReply("reply", version)))
                assertEquals("$version 阳台上有一盆薄荷。\n〔敏感行已隐藏〕\n〔敏感行已隐藏〕", view.messages.last().parts.single().localText)
                assertEquals("我们刚谈过红茶", view.messages[2].parts.single().localText)
                assertTrue(view.inspectorDocument(ReviewedDocumentType.Json, true).text.contains("薄荷"))
                assertTrue(view.inspectorDocument(ReviewedDocumentType.Text, true).text.contains(RoleMemoryFact.ExampleFirst.wording))
                val filtered = view.inspectorDocument(ReviewedDocumentType.Text, true, setOf(PromptLocalField.Current)).text
                assertTrue(filtered.contains("薄荷"))
                assertFalse(filtered.contains("我们刚谈过红茶") || filtered.contains(RoleMemoryFact.ExampleFirst.wording))
                assertFalse(view.reviewedDocument(ReviewedDocumentType.Json).text.contains("薄荷"))
                assertFalse(view.reviewedDocument(ReviewedDocumentType.Text).text.contains(RoleMemoryFact.ExampleFirst.wording))
                assertFalse(view.encodeLocalText().toString().contains("fixture-secret"))
            }
            assertNull(PersistentPromptJournal(fake, other, conversation, cipher).forReply("reply", 3))
            assertNull(PersistentPromptJournal(fake, owner, "other-room", cipher).forReply("reply", 3))
            listOf(protected.copy(owner = other), protected.copy(conversation = "other-room"), protected.copy(version = 1)).forEach {
                assertTrue(runCatching { it.decode(cipher) }.isFailure)
            }
            reader.clear()
            assertNull(reader.latest())
        }
    }

    @Test
    fun olderExtractIsDistinctOptInAndBudgetDoesNotReplaceRecentHistory(): Unit = runBlocking {
        val history = listOf(
            DialogueV2Turn("薄荷种在窗边。", "那边的早晨见光。"),
            DialogueV2Turn("薄荷的密码是合成秘密。", "边界测试。"),
            DialogueV2Turn("薄荷今天发了两片芽。", "那挺快的。"),
        )
        val request = "薄荷现在要浇水吗？"
        val outputs = org.json.JSONArray()
        for ((name, options) in listOf(
            "full" to ChatContinuity(rounds = 1, examples = false, earlierSummary = true),
            "history-off" to ChatContinuity(enabled = false, rounds = 1, earlierSummary = true),
            "summary-off" to ChatContinuity(rounds = 1),
            "previous-projection" to ChatContinuity(rounds = 1, examples = false, legacyRoleProjection = true),
            "condensed" to ChatContinuity(rounds = 1, examples = false, condensedRole = true),
        )) {
            val capture = PromptRequestCapture(capturePrivateText = true)
            val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "", capture = capture) { bytes ->
                val body = JSONObject(bytes.toString(Charsets.UTF_8))
                val parts = body.getJSONArray("input")
                assertEquals(if (name == "history-off") 1 else 3, parts.length())
                val current = parts.getJSONObject(parts.length() - 1).getJSONArray("content")
                assertEquals(if (name == "full") 2 else 1, current.length())
                assertEquals(request, current.getJSONObject(current.length() - 1).getString("text"))
                if (name == "full") {
                    assertTrue(current.getJSONObject(0).getString("text").contains("薄荷种在窗边"))
                    assertFalse(body.getString("instructions").contains("薄荷种在窗边"))
                }
                assertFalse(body.toString().contains("合成秘密"))
                assertFalse(body.has("max_output_tokens"))
                assertEquals(name != "previous-projection", body.getString("instructions").contains("长瀞早濑53%"))
                assertFalse(body.getString("instructions").contains("管理时直接说明决定"))
                capture.bodyWritten()
                outputs.put(JSONObject().put("case", name).put("request", body))
                "合成响应"
            }
            val result = UnifiedChat(testRurikoPersona()).send(UnifiedConversationMode.Ordinary, request, 0, false, false, null,
                endpoint, approvedRecentTurns = history, continuity = options)
            assertTrue(result is UnifiedChatResult.Sent)
            val snapshot = checkNotNull(capture.snapshot)
            assertEquals(DialoguePlanningOutputReserve, snapshot.outputReserve)
            assertTrue(checkNotNull(snapshot.inputEstimate) <= options.inputTokens)
            assertEquals(name == "full", snapshot.messages.last().parts.any { it.kind == "EarlierSummary" })
            assertFalse(snapshot.reviewedDocument(ReviewedDocumentType.Json).text.contains("薄荷种在窗边"))
            outputs.getJSONObject(outputs.length() - 1).put("inspector", snapshot.encodePromptSnapshot())
        }
        System.getenv("BETA_CONTEXT_SECOND_FIXTURE_OUT")?.let { File(it).writeText(outputs.toString(2)) }
    }

    @Test
    fun originalChecksAllAssetsEvenWhenCondensedAndEveryStyleAffectsTheWire(): Unit = runBlocking {
        val changed = RurikoSkillRouter { path -> File("src/main/assets", path).readText() + if (path == "ruriko/worldview.md") "变更" else "" }
        var sends = 0
        val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "") { sends++; "合成回应" }
        val result = UnifiedChat(changed).send(UnifiedConversationMode.Ordinary, "今天好。", 0, false, false, null,
            endpoint, continuity = options.copy(condensedRole = true))
        assertTrue(result is UnifiedChatResult.Rejected)
        assertEquals(0, sends)
        val all = ReviewedStyle.entries.associateWith { 1 }
        val pack = SafeRoleVersion(java.util.UUID.randomUUID(), 3, SafeRolePack(styles = all))
        val styled = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "") { bytes ->
            val body = JSONObject(bytes.toString(Charsets.UTF_8)).getString("instructions")
            assertEquals(11, all.keys.count { body.contains(it.stronger) })
            "合成回应"
        }
        assertTrue(UnifiedChat(testRurikoPersona(), { pack }).send(UnifiedConversationMode.Ordinary,
            "今天好。", 0, false, false, null, styled, continuity = options) is UnifiedChatResult.Sent)
    }

    @Test
    fun advertisedInputPresetsAndCustomBudgetKeepRecentCompletePairsUnderTheLocalEstimate(): Unit = runBlocking {
        val history = List(60) { index -> DialogueV2Turn("第 $index 轮：" + "春风".repeat(250), "街景".repeat(250)) }
        val counts = mutableListOf<Int>()
        for (limit in DialogueInputPresets + 18_345) {
            val capture = PromptRequestCapture()
            val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "", capture = capture) { bytes ->
                val request = JSONObject(bytes.toString(Charsets.UTF_8))
                val input = request.getJSONArray("input")
                assertTrue(input.length() > 1 && input.length() % 2 == 1)
                assertTrue(input.getJSONObject(input.length() - 3).getString("content").startsWith("第 59"))
                assertTrue(request.getString("instructions").contains("长瀞早濑53%"))
                counts += input.length()
                capture.bodyWritten()
                "合成响应"
            }
            val result = UnifiedChat(testRurikoPersona()).send(UnifiedConversationMode.Ordinary, "后来呢？", 0, false, false, null,
                endpoint, approvedRecentTurns = history, continuity = ChatContinuity(rounds = 60, inputTokens = limit))
            assertTrue(result is UnifiedChatResult.Sent)
            val snapshot = checkNotNull(capture.snapshot)
            assertEquals(limit, snapshot.tokenLimit)
            assertTrue(checkNotNull(snapshot.inputEstimate) <= limit)
        }
        assertEquals(counts.take(4).sorted(), counts.take(4))
        assertTrue(counts.last() in counts[1]..counts[2])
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
        override fun forReply(owner: String, conversation: String, message: String, version: Int): PromptJournalRow? =
            scoped(owner, conversation).lastOrNull { it.message == message && it.version == version && it.attached }
        override fun latest(owner: String, conversation: String): PromptJournalRow? = scoped(owner, conversation).lastOrNull()
        override fun forRequest(owner: String, conversation: String, id: String): PromptJournalRow? =
            scoped(owner, conversation).firstOrNull { it.requestId == id }
        override fun clear(owner: String, conversation: String) { scoped(owner, conversation).forEach { rows.remove(it.requestId) } }
    }
}
