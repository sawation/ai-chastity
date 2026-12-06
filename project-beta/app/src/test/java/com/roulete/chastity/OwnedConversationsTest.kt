package com.roulete.chastity

import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OwnedConversationsTest {
    @get:Rule val folder = TemporaryFolder()
    private val password = "synthetic-owner-passphrase"

    @Test
    fun separateOrdinarySessionsShareOnlyAuthorizedRoleFactsAndRecoverAfterReopening() = runBlocking {
        val root = folder.newFolder()
        val saved = mutableListOf<OwnedConversationInfo>()
        val fact = RoleMemoryFact.ShortPractice
        profile(root, "合成主人", create = true).use { owner ->
            owner.approve("SYNTHETIC_PRIVATE_MEMORY_NOTE", fact)
            val first = owner.conversations.create("日语练习")
            val second = owner.conversations.create("周末计划")
            saved += listOf(first, second)
            val sender = UnifiedChat(testRurikoPersona())
            val firstText = "想学日语 SYNTHETIC_A"
            val secondText = "想学日语 SYNTHETIC_B"
            val prompts = mutableListOf<String>()
            val endpoint = DialogueTextEndpoint { prompts += it; "我们先练一小步。" }
            assertTrue(sender.send(
                UnifiedConversationMode.NamedOrdinary, firstText, 0, false, false, null, endpoint,
                archive = owner.conversations.open(first.id),
            ) is UnifiedChatResult.Sent)
            assertFalse(prompts[0].contains(fact.wording))
            assertTrue(sender.send(
                UnifiedConversationMode.NamedOrdinary, secondText, 0, false, false, owner, endpoint,
                archive = owner.conversations.open(second.id),
            ) is UnifiedChatResult.Sent)
            assertTrue(prompts[1].contains(fact.wording))
            assertFalse(prompts[1].contains("SYNTHETIC_A"))
            assertFalse(prompts[1].contains("SYNTHETIC_PRIVATE_MEMORY_NOTE"))
            val secondHistory = owner.conversations.open(second.id)
            assertTrue(sender.generateArchiveCandidate(
                secondHistory, ArchiveReplyTarget(checkNotNull(secondHistory.load().revision), 0),
                "写一句公开的日语练习建议", DialogueTextEndpoint { prompt ->
                    prompts += prompt
                    assertFalse(prompt.contains("SYNTHETIC_B"))
                    assertFalse(prompt.contains(fact.wording))
                    "换个例句，先读一遍。"
                },
            ) is UnifiedChatResult.Sent)
            assertTrue(sender.chooseArchiveVersion(
                secondHistory, ArchiveReplyTarget(checkNotNull(secondHistory.load().revision), 0), 1,
            ))
            assertEquals(3, prompts.size)
            val bytes = File(root, "role-memory").listFiles()!!.single().readBytes().toString(Charsets.UTF_8)
            for (marker in listOf("SYNTHETIC_A", "SYNTHETIC_B", "SYNTHETIC_PRIVATE_MEMORY_NOTE")) {
                assertFalse(bytes.contains(marker))
            }
        }

        profile(root, "合成主人", create = false).use { reopened ->
            assertEquals(saved, reopened.conversations.list())
            val first = reopened.conversations.open(saved[0].id)
            val second = reopened.conversations.open(saved[1].id)
            assertTrue(first.load().turns.single().user.contains("SYNTHETIC_A"))
            assertTrue(second.load().turns.single().user.contains("SYNTHETIC_B"))
            assertEquals(listOf("我们先练一小步。", "换个例句，先读一遍。"), second.load().turns.single().versions)
            assertEquals(1, second.load().turns.single().selectedVersion)
            val view = ConversationRepository(root).loadHistory(ConversationHistorySource.UnlockedArchive(second))
            val visible = visibleUnifiedChatLines(UnifiedConversationMode.NamedOrdinary, emptyList(), null, view)
            assertTrue(visible.first().text.contains("SYNTHETIC_B"))
            assertFalse(visible.any { it.text.contains("SYNTHETIC_A") })

            var modelCalls = 0
            assertTrue(UnifiedChat(testRurikoPersona()).send(
                UnifiedConversationMode.NamedOrdinary, "继续学日语", 0, false, false, reopened,
                DialogueTextEndpoint { prompt ->
                    modelCalls++
                    assertTrue(prompt.contains(fact.wording))
                    assertFalse(prompt.contains("SYNTHETIC_A"))
                    assertFalse(prompt.contains("SYNTHETIC_B"))
                    "今天读一下例句。"
                },
                archive = first,
            ) is UnifiedChatResult.Sent)
            assertEquals(1, modelCalls)
            assertEquals(1, second.load().turns.size)
            reopened.revoke(reopened.entries().single().id)
            assertTrue(UnifiedChat(testRurikoPersona()).send(
                UnifiedConversationMode.NamedOrdinary, "我想继续学日语", 0, false, false, reopened,
                DialogueTextEndpoint { prompt ->
                    assertFalse(prompt.contains(fact.wording))
                    "今天再看看例句。"
                },
                archive = second,
            ) is UnifiedChatResult.Sent)
        }
    }

    @Test
    fun anotherProfileCannotOpenOrSupplyMemoryToOwnedHistoryAndTemporaryCannotUseIt() = runBlocking {
        val root = folder.newFolder()
        val owner = profile(root, "甲", create = true)
        val other = profile(root, "乙", create = true)
        owner.use {
            other.use {
                val info = owner.conversations.create("相同标题")
                other.conversations.create("相同标题")
                other.approve("SYNTHETIC_OTHER_OWNER", RoleMemoryFact.ExampleFirst)
                assertThrows(IllegalStateException::class.java) { other.conversations.open(info.id) }
                val onlyOwner = owner.conversations.open(info.id)
                val sender = UnifiedChat(testRurikoPersona())
                val calls = mutableListOf<String>()
                val endpoint = DialogueTextEndpoint { calls += it; "这是合成测试。" }
                assertTrue(sender.send(
                    UnifiedConversationMode.NamedOrdinary, "日语语法看看例句", 0, false, false, other, endpoint,
                    archive = onlyOwner,
                ) is UnifiedChatResult.Sent)
                assertFalse(calls.single().contains(RoleMemoryFact.ExampleFirst.wording))
                assertTrue(sender.send(
                    UnifiedConversationMode.Temporary, "日语语法看看例句", 0, false, false, other, endpoint,
                ) is UnifiedChatResult.Sent)
                assertFalse(calls.last().contains(RoleMemoryFact.ExampleFirst.wording))
                assertTrue(sender.send(
                    UnifiedConversationMode.Temporary, "继续", 0, false, false, owner, endpoint, archive = onlyOwner,
                ) is UnifiedChatResult.Rejected)
                assertTrue(sender.send(
                    UnifiedConversationMode.Archive, "继续", 0, false, false, owner, endpoint, archive = onlyOwner,
                ) is UnifiedChatResult.Rejected)
                assertEquals(2, calls.size)
                assertEquals(1, onlyOwner.load().turns.size)
            }
        }
    }

    @Test
    fun deletingOneSessionCannotRestoreItOrChangeTheApprovedRoleMemory() {
        val root = folder.newFolder()
        val owner = profile(root, "甲", create = true)
        val first = owner.conversations.create("保留")
        val second = owner.conversations.create("仅删这份")
        val sealedSecond = owner.conversations.open(second.id)
        val snapshot = sealedSecond.load()
        owner.approve("保留本机这条记忆", RoleMemoryFact.ConversationPractice)
        assertTrue(owner.conversations.delete(second.id))
        assertFalse(owner.conversations.delete(second.id))
        assertNull(sealedSecond.save(snapshot.revision, listOf(DialogueV2Turn("不会恢复", "合成回复。"))))
        assertEquals(listOf(first), owner.conversations.list())
        val stillOpen = owner.conversations.open(first.id)
        owner.close()
        assertThrows(IllegalStateException::class.java) { stillOpen.load() }
        profile(root, "甲", create = false).use {
            assertEquals(listOf(first), it.conversations.list())
            assertEquals(listOf(RoleMemoryFact.ConversationPractice), it.reviewedFactsFor(RurikoMemoryRole))
        }
    }

    @Test
    fun ownedBudgetRefusesNewRequestWithoutTrimmingSavedTurnsOrCallingTheModel() = runBlocking {
        profile(folder.newFolder(), "有上限的档案", create = true).use { owner ->
            val session = owner.conversations.open(owner.conversations.create("已满").id)
            val first = session.load()
            val full = List(120) { index -> DialogueV2Turn("合成问题 $index", "合成回复 $index。") }
            val saved = checkNotNull(session.save(first.revision, full))
            assertTrue(UnifiedChat(testRurikoPersona()).send(
                UnifiedConversationMode.NamedOrdinary, "新问题", 0, false, false, owner,
                DialogueTextEndpoint { error("No model invocation permitted") }, archive = session,
            ) is UnifiedChatResult.Rejected)
            assertEquals(saved, session.load())
            assertEquals("合成问题 0", session.load().turns.first().user)
        }
    }

    @Test
    fun oldRoomUsesSequencePagesAndKeepsOriginalFieldsPastTheFirstFortyRows() {
        val rows = (1L..107L).map { sequence ->
            ChatMessageEntity(
                sequence = sequence, messageId = "old-id-$sequence", role = if (sequence % 2L == 0L) "assistant" else "user",
                text = "旧消息 $sequence", at = sequence + 5, imagePath = if (sequence == 2L) "fixture.png" else null,
            )
        }
        val dao = Proxy.newProxyInstance(
            BetalockerDao::class.java.classLoader, arrayOf(BetalockerDao::class.java),
        ) { _, method, args ->
            check(method.name == "getLegacyConversationPage")
            val before = args[0] as Long?
            val limit = args[1] as Int
            rows.asReversed().filter { before == null || it.sequence < before }.take(limit)
        } as BetalockerDao
        val repo = MessageRepository(dao)
        val latest = repo.legacyHistoryPage(null)
        val older = repo.legacyHistoryPage(latest.olderBefore)
        val oldest = repo.legacyHistoryPage(older.olderBefore)
        assertEquals(40, latest.history.messages.size)
        assertEquals(40, older.history.messages.size)
        assertEquals(27, oldest.history.messages.size)
        assertNull(oldest.olderBefore)
        assertEquals((1L..107L).toList(), (oldest.history.messages + older.history.messages + latest.history.messages).map { it.ordinal })
        assertEquals("old-id-2", oldest.history.messages[1].legacyRowId)
        assertEquals("fixture.png", oldest.history.messages[1].attachmentRef)
        assertEquals(7L, oldest.history.messages[1].atMillis)
    }

    private fun profile(root: File, name: String, create: Boolean): MemoryRepository =
        MemoryRepository.open(root, RurikoMemoryRole, name, password.toCharArray(), create)
}
