package com.roulete.chastity

import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatReplyVersionsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun selectedOrdinaryVariantKeepsOriginalAndUsesAnIndependentFeedbackId() {
        val asker = ChatLine("user", "今天看书了吗？", at = 51)
        val original = ChatLine("assistant", "还没。", at = 51, id = "original-reply", expressionModel = "first-model")
        val versions = checkNotNull(
            original.versions().added(original.text, ChatReplyVersion("要不一起读两页。", "chatgpt", "second-model")),
        )
        assertNull(versions.added(original.text, ChatReplyVersion("还没。", null, null)))
        assertNull(versions.choosing(2))
        assertEquals(0, versions.selected)
        val adopted = original.copy(replyVersions = versions.choosing(1)!!.encode())
        assertEquals("还没。", adopted.text)
        assertEquals("要不一起读两页。", adopted.chosenReply().text)
        val originalFeedback = expressionTurnAt(listOf(asker, original), 1)!!
        val candidateFeedback = expressionTurnAt(listOf(asker, adopted), 1)!!
        assertEquals("original-reply", originalFeedback.messageId)
        assertEquals("original-reply:candidate:1", candidateFeedback.messageId)
        assertEquals("second-model", candidateFeedback.model)
        val fromStorage = adopted.toChatEntity().copy(sequence = 2).asConversationMessages(emptySet())
        val visible = visibleUnifiedChatLines(
            UnifiedConversationMode.Ordinary, emptyList(), ConversationSnapshot("legacy-chat", fromStorage), null,
        )
        assertEquals(adopted, visible.single())
        assertEquals(adopted, adopted.toChatEntity().toChatLine())
    }

    @Test
    fun archiveCandidateUsesNewPromptAndSelectingAnOldVersionMakesNoModelRequest() = runBlocking {
        val repository = ConversationRepository(folder.newFolder())
        val archive = DialogueV2History.create(repository.legacyArchives, "合成档案", "synthetic-pass-003".toCharArray())
        archive.use {
            assertTrue(it.save(it.load().revision, listOf(DialogueV2Turn("ARCHIVE_PRIVATE_QUESTION", "ARCHIVE_PRIVATE_ANSWER"))) != null)
            val snapshot = it.load()
            val target = ArchiveReplyTarget(snapshot.revision!!, 0)
            val flow = UnifiedChat(testRurikoPersona())
            var requests = 0
            val endpoint = DialogueTextEndpoint { prompt ->
                requests++
                assertTrue(prompt.contains("给一个简短的读书建议"))
                assertFalse(prompt.contains("ARCHIVE_PRIVATE"))
                "可以先读两页。"
            }
            assertTrue(flow.generateArchiveCandidate(it, target, "ARCHIVE_PRIVATE_QUESTION", endpoint) is UnifiedChatResult.Rejected)
            assertEquals(0, requests)
            assertTrue(flow.generateArchiveCandidate(it, target, "给一个简短的读书建议", endpoint) is UnifiedChatResult.Sent)
            assertEquals(1, requests)
            val after = it.load()
            assertEquals(listOf("ARCHIVE_PRIVATE_ANSWER", "可以先读两页。"), after.turns.single().versions)
            assertEquals(0, after.turns.single().selectedVersion)
            assertFalse(flow.chooseArchiveVersion(it, target, 1))
            assertTrue(flow.chooseArchiveVersion(it, ArchiveReplyTarget(after.revision!!, 0), 1))
            assertEquals("可以先读两页。", it.load().turns.single().reply)
            assertEquals(1, requests)
        }
    }

    @Test
    fun archivalFeedbackStaysInTheEncryptedSelectedVersionAndSurvivesReopen() = runBlocking {
        val repository = ConversationRepository(folder.newFolder())
        val name = "合成私密档案"
        val password = "synthetic-pass-004"
        val rawNote = "ARCHIVE_SYNTHETIC_FEEDBACK"
        DialogueV2History.create(repository.legacyArchives, name, password.toCharArray()).use { archive ->
            val versions = listOf("不要选这句。", "坐下读一会儿吧。")
            archive.save(archive.load().revision, listOf(DialogueV2Turn("聊聊读书。", versions, 1)))
            val projection = repository.loadHistory(ConversationHistorySource.UnlockedArchive(archive))
            val view = visibleUnifiedChatLines(UnifiedConversationMode.Archive, emptyList(), null, projection)
            val sheet = chatReplySheet(view.last(), view, projection)!!
            val turn = expressionTurnAt(view, view.lastIndex)!!
            val editor = ArchiveExpressionEditor(archive, sheet.archiveTarget!!, sheet.versions.selected, turn.messageId)
            assertNull(editor.load(turn))
            editor.save(turn, null, ExpressionFeedback(rating = 4, note = rawNote, includePreviousTurn = true))
            val persisted = archive.load().turns.single()
            assertEquals(setOf(1), persisted.feedback.keys)
            assertFalse(persisted.feedback.getValue(1).includePreviousTurn)
            assertFalse(repository.legacyArchives.listFiles()!!.single().readBytes().toString(Charsets.UTF_8).contains(rawNote))
        }
        DialogueV2History.unlock(repository.legacyArchives, name, password.toCharArray()).use { archive ->
            val projection = repository.loadHistory(ConversationHistorySource.UnlockedArchive(archive))
            val rows = visibleUnifiedChatLines(UnifiedConversationMode.Archive, emptyList(), null, projection)
            val turn = expressionTurnAt(rows, rows.lastIndex)!!
            val editor = ArchiveExpressionEditor(archive, ArchiveReplyTarget(projection.revision!!, 0), 1, turn.messageId)
            assertEquals(rawNote, editor.load(turn)?.note)
            editor.withdraw(turn.messageId)
            assertTrue(archive.load().turns.single().feedback.isEmpty())
        }
    }

    @Test
    fun photoRowsDoNotOfferTextRegenerationAndTemporaryVariantsStayOnTheirPage() {
        val photoQuestion = ChatLine("user", "（发了 1 张照片）", at = 51)
        val answer = ChatLine("assistant", "像一片草地。", at = 51)
        assertNull(chatReplySheet(answer, listOf(photoQuestion, answer), null))

        val temporaryRow = answer.copy(replyVersions = ChatReplyVersions(
            listOf(ChatReplyVersion("或许是公园。", "chatgpt", "verified-model")), selected = 1,
        ).encode())
        val temporary = listOf(ChatLine("user", "你想聊什么？", at = 51), temporaryRow)
        assertEquals("或许是公园。", visibleUnifiedChatLines(UnifiedConversationMode.Temporary, temporary, null, null).last().chosenReply().text)
        assertTrue(visibleUnifiedChatLines(UnifiedConversationMode.Archive, temporary, null, null).isEmpty())
        assertTrue(visibleUnifiedChatLines(UnifiedConversationMode.Temporary, emptyList(), null, null).isEmpty())
    }

    @Test
    fun modelHeaderShowsOnlyTheConfiguredSelectionAndMarksUnavailableProviders() {
        assertEquals("ChatGPT gpt-synthetic", chatHeaderModel("chatgpt", "gpt-synthetic", true))
        assertEquals("Gemini 暂不可用", chatHeaderModel("gemini", "", false))
        assertEquals("Grok grok-synthetic 暂不可用", chatHeaderModel("grok", "grok-synthetic", false))
    }

    @Test
    fun restoredAttachmentsOnlyReadTheExistingChatMediaDirectory() {
        val files = folder.newFolder()
        val media = File(files, "ruriko-images").apply { mkdir() }
        val stored = File(media, "synthetic.png").apply { writeBytes(byteArrayOf(24, 5)) }
        val unrelated = File(files, "outside.png").apply { writeBytes(byteArrayOf(1)) }
        assertEquals(stored.canonicalFile, localChatAttachment(files, stored.absolutePath))
        assertNull(localChatAttachment(files, unrelated.absolutePath))
        assertNull(localChatAttachment(files, File(media, "missing.png").absolutePath))
    }
}
