package com.roulete.chastity

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoleMemoryRepositoryTest {
    @get:Rule val directory = TemporaryFolder()
    private val password = "brisk-clouds-29"
    private val alias = "合成记忆档案"

    @Test
    fun ordinarySessionsReuseTheSameReviewedProfileAfterASeparateModelOptIn() = runBlocking {
        val root = directory.newFolder()
        val firstMemory = open(root, create = true)
        firstMemory.approve("SYNTHETIC_PRIVATE_PRIVATE", RoleMemoryFact.ShortPractice, now = 31)
        firstMemory.approve("其他场景", RoleMemoryFact.ReadingPractice, now = 32)
        val first = session(root, "聊天甲")
        val prompts = mutableListOf<String>()
        val fakeModelA = DialogueTextEndpoint { prompts += it; "可以，我们试一小步。" }
        val query = "日语练习有什么安排？"
        assertTrue(first.submit(query, DialogueV2Options(memory = firstMemory), fakeModelA))
        assertTrue(prompts.single().contains(RoleMemoryFact.ShortPractice.wording))
        assertFalse(prompts.single().contains(RoleMemoryFact.ReadingPractice.wording))
        assertFalse(prompts.single().contains("SYNTHETIC_PRIVATE"))
        assertFalse(prompts.single().contains(alias))
        assertFalse(prompts.single().contains(password))
        assertFalse(prompts.single().contains(firstMemory.entries().first().id))
        first.close()
        firstMemory.close()

        val second = session(root, "聊天乙")
        val fakeModelB = DialogueTextEndpoint { prompts += it; "今天也可以练一会。" }
        assertTrue(second.submit(query, DialogueV2Options(), fakeModelB))
        assertFalse(prompts.last().contains(RoleMemoryFact.ShortPractice.wording))
        val secondMemory = open(root, create = false)
        assertTrue(second.submit(query, DialogueV2Options(memory = secondMemory), fakeModelB))
        assertTrue(prompts.last().contains(RoleMemoryFact.ShortPractice.wording))
        assertFalse(prompts.last().contains("SYNTHETIC_PRIVATE"))
        assertEquals(3, prompts.size)
        second.close()
        secondMemory.close()
    }

    @Test
    fun temporarySessionCannotReadOrWriteRoleMemoryEvenWithAnAccessObject() = runBlocking {
        val root = directory.newFolder()
        val stored = open(root, create = true)
        stored.approve("", RoleMemoryFact.ConversationPractice)
        val before = stored.entries()
        val file = File(root, "role-memory").listFiles()!!.single()
        val bytes = file.readBytes()
        var reads = 0
        val spy = RoleMemorySource { role, query ->
            reads++
            stored.relevantFacts(role, query)
        }
        val options = DialogueV2Options(memory = spy)
        val endpoint = DialogueTextEndpoint {
            assertFalse(it.contains(RoleMemoryFact.ConversationPractice.wording))
            "可以练一练。"
        }
        val temporary = DialogueV2Session()
        assertTrue(temporary.submit("日语会话怎么练？", options, endpoint))
        assertFalse(temporary.regenerateLatest(options, endpoint))
        temporary.close()
        assertEquals(0, reads)
        assertEquals(before, stored.entries())
        assertArrayEquals(bytes, file.readBytes())
        stored.close()
    }

    @Test
    fun revocationIsDurableAndAnotherLocalProfileOrRoleCannotReadTheRecord() {
        val root = directory.newFolder()
        val owner = open(root, create = true)
        val other = MemoryRepository.open(root, RurikoMemoryRole, "第二位本机用户", password.toCharArray(), true)
        owner.approve("合成约定", RoleMemoryFact.ReviewVocabulary, now = 11)
        owner.approve("合成约定", RoleMemoryFact.ReviewVocabulary, now = 20)
        assertEquals(1, owner.entries().size)
        val id = owner.entries().single().id
        assertEquals(11L, owner.entries().single().approvedAt)
        assertEquals(emptyList<RoleMemoryFact>(), other.relevantFacts(RurikoMemoryRole, "词汇"))
        assertEquals(emptyList<RoleMemoryFact>(), owner.relevantFacts("other-role", "词汇"))
        assertThrows(Exception::class.java) {
            MemoryRepository.open(root, "other-role", alias, password.toCharArray(), false)
        }
        assertThrows(Exception::class.java) {
            MemoryRepository.open(root, RurikoMemoryRole, alias, "wrong-secret-12".toCharArray(), false)
        }
        owner.revoke(id, now = 21)
        owner.close()
        other.close()

        open(root, create = false).use { reopened ->
            assertEquals(id, reopened.entries().single().id)
            assertEquals(21L, reopened.entries().single().revokedAt)
            assertTrue(reopened.relevantFacts(RurikoMemoryRole, "词汇怎么算").isEmpty())
        }
    }

    @Test
    fun legacyReferenceRequiresExactStillAcceptedWordingAndRetainsOriginalDates() {
        val text = "约定复习常用日语词汇"
        val source = ChatMemorySuggestionEntity("legacy-key", text, "SYNTHETIC_OLD_QUOTE", 17, 23, "accepted")
        val current = ChatMemoryEntity(important = text, summary = "UNAPPROVED_SUMMARY")
        val metadata = reviewedLegacyOrigin(current, source, text)
        assertEquals(ReviewedMemoryOrigin("legacy-key", 17, 23), metadata)
        assertNull(reviewedLegacyOrigin(current, source.copy(status = "pending"), text))
        assertNull(reviewedLegacyOrigin(current, source.copy(status = "ignored"), text))
        assertNull(reviewedLegacyOrigin(current.copy(important = ""), source, text))
        assertNull(reviewedLegacyOrigin(current, source.copy(text = "旧建议经编辑"), text))
        assertNull(reviewedLegacyOrigin(current, source, current.summary))

        val root = directory.newFolder()
        open(root, create = true).use { it.approve(text, RoleMemoryFact.ReviewVocabulary, metadata, now = 45) }
        open(root, create = false).use { reopened ->
            assertEquals(metadata, reopened.entries().single().origin)
            assertEquals(45L, reopened.entries().single().approvedAt)
            val facts = reopened.relevantFacts(RurikoMemoryRole, "词汇")
            val prompt = DialoguePromptBuilder.build("词汇", emptyList(), false, null, memoryFacts = facts)
            assertTrue(prompt.text.contains(RoleMemoryFact.ReviewVocabulary.wording))
            assertFalse(prompt.text.contains(text))
            assertFalse(prompt.text.contains("legacy-key"))
            assertFalse(prompt.text.contains(source.quote))
            assertFalse(prompt.text.contains(current.summary))
        }
    }

    @Test
    fun unrelatedMissingOrExhaustedMemoryDoesNotBreakTextGeneration() = runBlocking {
        val input = "日语和语法怎么练？"
        val required = DialoguePromptBuilder.build(input, emptyList(), false, null).text
        val facts = listOf(RoleMemoryFact.ExampleFirst, RoleMemoryFact.ExampleFirst, RoleMemoryFact.ShortPractice)
        val constrained = DialoguePromptBuilder.build(input, emptyList(), false, null, budget = required.length, memoryFacts = facts)
        assertEquals(required, constrained.text)
        val full = DialoguePromptBuilder.build(input, emptyList(), false, null, memoryFacts = facts)
        assertTrue(full.text.contains(RoleMemoryFact.ShortPractice.wording))
        assertEquals(1, full.text.windowed(RoleMemoryFact.ExampleFirst.wording.length).count { it == RoleMemoryFact.ExampleFirst.wording })
        assertTrue(full.text.length - required.length <= RoleMemoryPromptBudget)

        val root = directory.newFolder()
        val request = DialogueV2Options(memory = RoleMemorySource { _, _ -> error("synthetic read failed") })
        val ordinary = session(root, "合成会话")
        var calls = 0
        assertTrue(ordinary.submit(input, request, DialogueTextEndpoint {
            calls++
            assertEquals(required, it)
            "先看一条例句。"
        }))
        assertEquals(1, calls)
        ordinary.close()
    }

    @Test
    fun conversationHistoryUsesAnUnlockedHandleWithoutWritingPlaintext() = runBlocking {
        val root = directory.newFolder()
        val conversations = ConversationRepository(root)
        val archive = DialogueV2History.create(conversations.legacyArchives, "一致的历史入口", password.toCharArray())
        val ordinary = DialogueV2Session(historyStore = archive)
        assertTrue(ordinary.submit("SYNTHETIC_HISTORY", DialogueV2Options(), DialogueTextEndpoint { "普通合成回复。" }))
        val input = ConversationHistorySource.UnlockedArchive(archive)
        val snapshot = conversations.loadHistory(input)
        assertEquals(listOf("SYNTHETIC_HISTORY", "普通合成回复。"), snapshot.messages.map { it.text })
        assertEquals(snapshot, conversations.loadHistory(input))
        assertFalse(conversations.legacyArchives.listFiles()!!.single().readBytes().toString(Charsets.UTF_8).contains("SYNTHETIC_HISTORY"))
        ordinary.close()
        assertThrows(IllegalStateException::class.java) { conversations.loadHistory(input) }
        Unit
    }

    private fun session(root: File, name: String): DialogueV2Session {
        val path = ConversationRepository(root).legacyArchives
        val history = DialogueV2History.create(path, name, password.toCharArray())
        return DialogueV2Session(historyStore = history)
    }

    private fun open(root: File, create: Boolean) =
        MemoryRepository.open(root, RurikoMemoryRole, alias, password.toCharArray(), create)
}
