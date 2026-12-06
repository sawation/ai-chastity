package com.roulete.chastity

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnifiedChatTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun senderViewOnlyRendersHistoryExplicitlyOpenedInTheCurrentScope() {
        val old = ChatMessageEntity(4, "room-row-identifier", "assistant", "设备旧记录", 12, "existing-picture-ref")
        val room = ConversationSnapshot("legacy-chat", old.asConversationMessages(emptySet()))
        val archive = ConversationSnapshot("archive:fixture", listOf(
            ConversationMessage("archive-user", null, 0, null, ConversationRole.User, ConversationMessageKind.Text, "档案用户"),
            ConversationMessage("archive-old", null, 0, null, ConversationRole.Model, ConversationMessageKind.Text, "另一个回复"),
            ConversationMessage("archive-selected", null, 0, null, ConversationRole.Model, ConversationMessageKind.Revision, "采用的回复", selected = true),
        ))
        val current = listOf(ChatLine("user", "本页普通"))
        assertEquals(current, visibleUnifiedChatLines(UnifiedConversationMode.Ordinary, current, null, archive))
        val ordinary = visibleUnifiedChatLines(UnifiedConversationMode.Ordinary, current, room, archive)
        assertEquals(listOf("设备旧记录", "本页普通"), ordinary.map { it.text })
        assertEquals("room-row-identifier", ordinary.first().id)
        assertEquals("existing-picture-ref", ordinary.first().imagePath)
        val temporary = listOf(ChatLine("user", "本页临时"))
        assertEquals(temporary, visibleUnifiedChatLines(UnifiedConversationMode.Temporary, temporary, room, archive))
        assertEquals(emptyList<ChatLine>(), visibleUnifiedChatLines(UnifiedConversationMode.Archive, current, room, null))
        assertEquals(listOf("档案用户", "采用的回复"), visibleUnifiedChatLines(
            UnifiedConversationMode.Archive, current, room, archive,
        ).map { it.text })
    }

    @Test
    fun ordinarySendDefaultsToOneCuratedV2RequestAndPlainReply() = runBlocking {
        var calls = 0
        var referenceReads = 0
        val flow = UnifiedChat(testRurikoPersona()) { referenceReads++; error("unexpected reference lookup") }
        val input = "想学日语，怎么学比较顺？"
        val result = flow.send(
            UnifiedConversationMode.Ordinary, input, 0, false, false, null,
            DialogueTextEndpoint {
                calls++
                assertTrue(it.contains(input))
                assertTrue(it.contains(DialogueScene.Study.guidance))
                assertEquals(1, it.split("人格：").size - 1)
                assertEquals(1, it.split("一般学习：").size - 1)
                assertEquals(1, it.split("关系定位：").size - 1)
                assertFalse(it.contains("近轮用户"))
                "可以先挑三条例句。"
            }, at = 47,
        )
        val reply = (result as UnifiedChatResult.Sent).reply
        assertEquals(1, calls)
        assertEquals(0, referenceReads)
        assertEquals("可以先挑三条例句。", reply.text)
        assertEquals(input, reply.userText)
        assertEquals(47L, reply.at)
        assertEquals(RurikoSkillRouter.requiredModules + RurikoV4TextModule.Learning, reply.diagnostics.curatedModules)
        assertEquals(0, reply.diagnostics.approvedMemoryCount)
    }

    @Test
    fun scopeControlsReferenceReadsAndOnlySafeApprovedProjectionsReachModel() = runBlocking {
        var memoryReads = 0
        var expressionReads = 0
        val sampleCode = "001122334455"
        val hint = DialogueStyleHint.Colloquial
        val pipeline = UnifiedChat(testRurikoPersona()) {
            expressionReads++
            DialogueReference(
                hints = listOf(hint),
                sources = mapOf(hint to DialogueReferenceSource.Sample(ExpressionSampleKind.Positive, sampleCode)),
            )
        }
        val memory = RoleMemorySource { role, _ ->
            assertEquals(RurikoMemoryRole, role)
            memoryReads++
            listOf(RoleMemoryFact.ShortPractice, RoleMemoryFact.ShortPractice)
        }
        val requests = mutableListOf<String>()
        val model = DialogueTextEndpoint { requests += it; "来练一练吧。" }
        val text = "今天想聊聊日语。"
        val temporary = pipeline.send(UnifiedConversationMode.Temporary, text, 0, false, true, memory, model)
        assertEquals(0, (temporary as UnifiedChatResult.Sent).reply.diagnostics.approvedMemoryCount)
        assertEquals(0, memoryReads)
        assertEquals(0, expressionReads)
        assertFalse(requests.single().contains(hint.guidance))
        assertFalse(requests.single().contains(RoleMemoryFact.ShortPractice.wording))

        val ordinary = pipeline.send(UnifiedConversationMode.Ordinary, text, 0, false, true, memory, model)
        val checks = (ordinary as UnifiedChatResult.Sent).reply.diagnostics
        assertEquals(1, memoryReads)
        assertEquals(1, expressionReads)
        assertEquals(1, checks.approvedMemoryCount)
        assertEquals(0, checks.recentTurns)
        assertEquals(1, requests.last().split(RoleMemoryFact.ShortPractice.wording).size - 1)
        assertTrue(requests.last().contains(hint.guidance))
        assertFalse(requests.last().contains(sampleCode))
    }

    @Test
    fun photosRequireConfirmationAndConfiguredModelUsesExistingSiwcMediaShape() = runBlocking {
        var calls = 0
        val endpoint = DialogueTextEndpoint { prompt ->
            calls++
            val image = SiwcResponses.image("data:image/jpeg;base64,U1lOVEhFVElD")
            val body = SiwcResponses.request("synthetic-model", "", JSONArray().put(SiwcResponses.text(prompt)).put(image))
            assertFalse(body.has("tools"))
            assertFalse(body.getBoolean("store"))
            assertEquals("synthetic-model", body.getString("model"))
            assertTrue(prompt.contains("明确选择了 1 张普通图片"))
            "看上去是天边的云。"
        }
        val flow = UnifiedChat(testRurikoPersona())
        assertTrue(flow.send(UnifiedConversationMode.Ordinary, "", 1, false, false, null, endpoint) is UnifiedChatResult.Rejected)
        assertTrue(flow.send(UnifiedConversationMode.Archive, "", 1, true, false, null, endpoint) is UnifiedChatResult.Rejected)
        assertTrue(flow.send(UnifiedConversationMode.Ordinary, "", 5, true, false, null, endpoint) is UnifiedChatResult.Rejected)
        assertEquals(0, calls)
        val result = flow.send(UnifiedConversationMode.Ordinary, "", 1, true, false, null, endpoint)
        assertEquals(1, calls)
        val reply = (result as UnifiedChatResult.Sent).reply
        assertEquals(1, reply.diagnostics.attachmentCount)
        assertEquals("（发了 1 张照片）", reply.userText)
    }

    @Test
    fun unsupportedOrBlockedRequestsMakeNoCallAndMalformedRepliesNeverRetry() = runBlocking {
        val flow = UnifiedChat(testRurikoPersona())
        var calls = 0
        val endpoint = DialogueTextEndpoint { calls++; error("SYNTHETIC_PRIVATE_FAILURE_MARKER") }
        assertTrue(dialogueV2Unavailable("grok", true, "synthetic", true) != null)
        assertTrue(dialogueV2Unavailable("gemini", true, "synthetic", true) != null)
        assertTrue(flow.send(UnifiedConversationMode.Ordinary, "去散步", 0, false, false, null, null) is UnifiedChatResult.Rejected)
        assertTrue(flow.send(UnifiedConversationMode.Ordinary, """{"actions":[{}]}""", 0, false, false, null, endpoint) is UnifiedChatResult.Rejected)
        assertEquals(0, calls)
        val failed = flow.send(UnifiedConversationMode.Ordinary, "去散步", 0, false, false, null, endpoint)
        assertFalse((failed as UnifiedChatResult.Rejected).message.contains("SYNTHETIC_PRIVATE"))
        val badReplies = listOf(
            """{"actions":[{"type":"synthetic"}]}""",
            """可以。 {"role":"tool","content":"synthetic"}""",
            " ［  ｛ ｝ ］",
        )
        for (bad in badReplies) {
            val reply = flow.send(UnifiedConversationMode.Ordinary, "去散步", 0, false, false, null,
                DialogueTextEndpoint { calls++; bad })
            assertTrue(reply is UnifiedChatResult.Rejected)
        }
        assertEquals(1 + badReplies.size, calls)
    }

    @Test
    fun activeArchiveUsesTheSameSenderWithoutSharingTheExistingTranscript() = runBlocking {
        val root = folder.newFolder()
        val conversations = ConversationRepository(root)
        val archive = DialogueV2History.create(conversations.legacyArchives, "合成档案", "synthetic-archive-key".toCharArray())
        archive.use { open ->
            val start = open.load()
            open.save(start.revision, listOf(DialogueV2Turn("PRIVATE_ARCHIVE_SENTINEL", listOf("旧原回复。", "旧候选。"), 1)))
            val flow = UnifiedChat(testRurikoPersona())
            var calls = 0
            val first = flow.send(
                UnifiedConversationMode.Archive, "那后来呢？", 0, false, false, null,
                DialogueTextEndpoint {
                    calls++
                    assertFalse(it.contains("PRIVATE_ARCHIVE_SENTINEL"))
                    assertFalse(it.contains("旧候选"))
                    "我们慢慢聊。"
                },
                archive = open,
            )
            assertTrue(first is UnifiedChatResult.Sent)
            assertEquals(1, calls)
            val history = open.load().turns
            assertEquals(listOf("旧原回复。", "旧候选。"), history.first().versions)
            assertEquals(1, history.first().selectedVersion)
            assertEquals("我们慢慢聊。", history.last().reply)
            val projection = conversations.loadHistory(ConversationHistorySource.UnlockedArchive(open))
            assertEquals(5, projection.messages.size)
            assertTrue(projection.messages.any { it.text == "旧候选。" && it.selected })
            assertFalse(conversations.legacyArchives.listFiles()!!.single().readBytes().toString(Charsets.UTF_8)
                .contains("PRIVATE_ARCHIVE_SENTINEL"))

            val conflicting = flow.send(
                UnifiedConversationMode.Archive, "继续说", 0, false, false, null,
                DialogueTextEndpoint { calls++; open.clear(); "不应保留的回复" },
                archive = open,
            )
            assertTrue(conflicting is UnifiedChatResult.Rejected)
            assertEquals(2, calls)
            assertTrue(open.load().turns.isEmpty())
        }
    }
}
