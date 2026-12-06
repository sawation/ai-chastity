package com.roulete.chastity

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PromptInspectionAndToolsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun inspectorTracksEmittedSectionsButNeverKeepsCurrentOrHistoricalSourceText() {
        val message = "周末想去哪里？ SYNTHETIC_CURRENT_SECRET"
        val previous = DialogueV2Turn("SYNTHETIC_HISTORY_USER", "SYNTHETIC_HISTORY_REPLY")
        val approved = RoleMemoryFact.ConversationPractice
        val built = DialoguePromptBuilder.build(
            message, listOf(previous), true,
            DialogueReference(hints = listOf(DialogueStyleHint.Continuity)),
            memoryFacts = listOf(approved, approved),
            studyPractice = StudyPractice.ShortReading,
            persona = testRurikoPersona(),
        )
        val records = built.diagnostics.inspectedSections
        assertEquals(built.text.length, records.sumOf { it.characters })
        assertEquals(PromptSectionKind.System, records.first().kind)
        assertEquals(PromptSectionKind.CurrentInput, records.last().kind)
        assertEquals(listOf(PromptSectionKind.History, PromptSectionKind.CurrentInput), records.filter { it.preview == null }.map { it.kind })
        assertTrue(built.text.contains("SYNTHETIC_HISTORY_REPLY"))
        assertFalse(records.toString().contains("SYNTHETIC_"))
        assertTrue(records.first().preview!!.contains("〔敏感行已隐藏〕"))
        assertTrue(records.any { it.kind == PromptSectionKind.Expression && it.preview!!.contains(DialogueStyleHint.Continuity.guidance) })
        assertTrue(records.any { it.kind == PromptSectionKind.StudyTask && it.preview!!.contains(StudyPractice.ShortReading.promptText) })
        assertEquals(1, records.count { it.kind == PromptSectionKind.Memory })
        assertEquals(1, records.count { it.kind == PromptSectionKind.History })
    }

    @Test
    fun budgetedOutMaterialsAreNotListedAndFixedFieldsAreFilteredBeforeCapture() {
        val question = "一起聊聊天吧"
        val baseline = DialoguePromptBuilder.build(question, emptyList(), false, null)
        val tight = DialoguePromptBuilder.build(
            question, emptyList(), false, DialogueReference(hints = listOf(DialogueStyleHint.Continuity)),
            budget = baseline.text.length,
            memoryFacts = listOf(RoleMemoryFact.ConversationPractice),
            studyPractice = StudyPractice.OneSentence,
        )
        assertEquals(baseline.text, tight.text)
        assertEquals(baseline.diagnostics.inspectedSections, tight.diagnostics.inspectedSections)
        val writer = PromptInspectionWriter()
        val line = "普通语气\nAuthorization: Bearer SYNTHETIC_CREDENTIAL"
        writer.reviewed(PromptSectionKind.System, "合成检查", line)
        assertEquals(line.length, writer.inspection().single().characters)
        assertEquals("普通语气\n〔敏感行已隐藏〕", writer.inspection().single().preview)
    }

    @Test
    fun ordinaryRequestCanUseOneLocalExerciseButTemporaryAndCandidateRequestsNeverInheritIt() = runBlocking {
        val sent = mutableListOf<String>()
        val result = UnifiedChat(testRurikoPersona()).send(
            UnifiedConversationMode.Ordinary, "想学日语", 0, false, false, null,
            DialogueTextEndpoint { sent += it; error("SYNTHETIC_REMOTE_ERROR_CREDENTIAL") },
            studyPractice = ChatLocalTools(UnifiedConversationMode.Ordinary) { 0L }.allowedPractice(StudyPractice.OneSentence),
        )
        val failed = result as UnifiedChatResult.Rejected
        assertFalse(failed.message.contains("SYNTHETIC"))
        assertEquals(1, sent.size)
        assertTrue(sent.last().contains(StudyPractice.OneSentence.promptText))
        assertTrue(checkNotNull(failed.diagnostics).inspectedSections.any { it.kind == PromptSectionKind.StudyTask })
        assertFalse(failed.toString().contains("SYNTHETIC_REMOTE"))
        assertEquals(sent.last().length, failed.diagnostics.inspectedSections.sumOf { it.characters })

        val fakeEndpoint = DialogueTextEndpoint { sent += it; "来练习吧。" }
        val temporary = UnifiedChat(testRurikoPersona()).send(
            UnifiedConversationMode.Temporary, "想学日语", 0, false, true, null, fakeEndpoint,
            studyPractice = StudyPractice.ShortReading,
        ) as UnifiedChatResult.Sent
        assertFalse(sent.last().contains(StudyPractice.ShortReading.promptText))
        assertFalse(temporary.reply.diagnostics.inspectedSections.any { it.kind == PromptSectionKind.StudyTask })
        val candidate = UnifiedChat(testRurikoPersona()).generateCandidate("给一个例句", fakeEndpoint) as UnifiedChatResult.Sent
        assertTrue(candidate.reply.diagnostics.inspectedSections.any { it.kind == PromptSectionKind.Candidate })
        assertFalse(candidate.reply.diagnostics.inspectedSections.any { it.kind == PromptSectionKind.StudyTask })
        assertEquals(3, sent.size)
    }

    @Test
    fun localTimerRequiresASingleUseProposalFromTheSameSessionAndNoOtherToolCanChangeIt() {
        var elapsed = 5_000L
        val ordinary = ChatLocalTools(UnifiedConversationMode.Ordinary) { elapsed }
        val other = ChatLocalTools(UnifiedConversationMode.Archive) { elapsed }
        val temporary = ChatLocalTools(UnifiedConversationMode.Temporary) { elapsed }
        assertTrue(temporary.available(memoryUnlocked = true).isEmpty())
        assertNull(temporary.propose(FocusChange.FiveMinutes))
        assertNull(temporary.allowedPractice(StudyPractice.OneSentence))
        assertFalse(ChatLocalTool.ApprovedMemory in ordinary.available(memoryUnlocked = false))

        val canceled = checkNotNull(ordinary.propose(FocusChange.FiveMinutes))
        ordinary.cancel(canceled)
        assertFalse(ordinary.confirm(canceled))
        val proposal = checkNotNull(ordinary.propose(FocusChange.FiveMinutes))
        assertEquals(0L, ordinary.remainingSeconds())
        assertFalse(other.confirm(proposal))
        assertFalse(ordinary.confirm(FocusProposal(FocusChange.FifteenMinutes)))
        assertTrue(ordinary.confirm(proposal))
        assertFalse(ordinary.confirm(proposal))
        assertEquals(300L, ordinary.remainingSeconds())
        elapsed += 2000
        assertEquals(298L, ordinary.remainingSeconds())
        assertEquals(0L, other.remainingSeconds())
        assertNull(ordinary.propose(FocusChange.FifteenMinutes))
        val stop = checkNotNull(ordinary.propose(FocusChange.Stop))
        assertEquals(298L, ordinary.remainingSeconds())
        assertTrue(ordinary.confirm(stop))
        assertEquals(0L, ordinary.remainingSeconds())
    }

    @Test
    fun localMemoryToolProjectsOnlyReviewedFactsAndLeavesEncryptedSourceUntouched() {
        val root = folder.newFolder()
        val memory = MemoryRepository.open(root, RurikoMemoryRole, "合成档案", "sample-long-pass-493".toCharArray(), true)
        memory.use {
            it.approve("SYNTHETIC_PRIVATE_NOTE", RoleMemoryFact.ShortPractice)
            it.approve("SYNTHETIC_REVOKED_NOTE", RoleMemoryFact.ExampleFirst)
            it.revoke(it.entries().last().id)
            val sealed = java.io.File(root, "role-memory").listFiles()!!.single()
            val before = sealed.readBytes()
            val local = ChatLocalTools(UnifiedConversationMode.Archive) { 0 }
            val hidden = ChatLocalTools(UnifiedConversationMode.Temporary) { 0 }
            assertTrue(ChatLocalTool.ApprovedMemory in local.available(memoryUnlocked = true))
            assertEquals(listOf(RoleMemoryFact.ShortPractice), local.approvedMemory(it))
            assertTrue(hidden.approvedMemory(it).isEmpty())
            assertTrue(local.approvedMemory(null).isEmpty())
            assertArrayEquals(before, sealed.readBytes())
        }
    }
}
