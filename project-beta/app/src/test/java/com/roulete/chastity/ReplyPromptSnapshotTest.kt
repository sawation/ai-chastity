package com.roulete.chastity

import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplyPromptSnapshotTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun finalWireOrdersSectionsAndProjectsOnlyReviewedTextAndImageMetadata(): Unit = runBlocking {
        val capture = PromptRequestCapture(capturePrivateText = true)
        val wire = mutableListOf<JSONObject>()
        val image = "data:image/jpeg;base64,U1lOVEhFVElDX1BSRVZJRVc="
        val longHistory = "日语例句，" + "SYNTHETIC_HISTORY_PRIVATE。".repeat(10)
        val normalPack = { path: String -> File("src/main/assets", path).readText() }
        val persona = RurikoSkillRouter { path ->
            normalPack(path) + if (path.endsWith("/SYSTEM.md")) "\nAuthorization: Bearer SYNTHETIC_CONFIG_SECRET" else ""
        }
        val chat = UnifiedChat(persona)
        val endpoint = SiwcResponses.dialogueEndpoint(
            "synthetic-model", "high",
            images = { listOf(image) }, imageSizes = { listOf(PromptImageSize(640, 480)) }, capture = capture,
        ) { bytes ->
            wire += JSONObject(bytes.toString(Charsets.UTF_8))
            capture.bodyWritten()
            capture.httpStatus(200)
            SiwcResponses.read(
                """data: {"type":"response.output_text.delta","delta":"合成响应。"}

data: {"type":"response.completed","response":{"usage":{"input_tokens":356,"output_tokens":7,"total_tokens":363},"reasoning":"SYNTHETIC_HIDDEN_REASONING"}}

""".reader().buffered(),
                capture::completedUsage,
            )
        }
        val result = chat.send(
            UnifiedConversationMode.Ordinary, "日语例句 API key: SYNTHETIC_USER_CREDENTIAL", 1, true, false,
            RoleMemorySource { _, _ -> listOf(RoleMemoryFact.ExampleFirst) }, endpoint,
            approvedRecentTurns = listOf(
                DialogueV2Turn(longHistory, "上次讲的合成例句。"),
                DialogueV2Turn("日语例句", "Cookie: SYNTHETIC_COOKIE_SECRET"),
            ),
        )
        assertTrue(result is UnifiedChatResult.Sent)
        val final = wire.single()
        val snapshot = checkNotNull(capture.snapshot)
        assertEquals(listOf(PromptWireRole.Instructions, PromptWireRole.User), snapshot.messages.map { it.role })
        val system = snapshot.messages[0].parts
        val user = snapshot.messages[1].parts
        assertEquals(final.getString("instructions").length, system.sumOf { it.characters })
        assertEquals(
            final.getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text").length,
            user.sumOf { it.characters },
        )
        assertEquals(7, system.count { it.kind == "Skill" })
        assertTrue(system.any { it.kind == "Example" && it.preview != null })
        assertTrue(system.any { it.kind == "Memory" && it.preview == null && it.localText!!.contains(RoleMemoryFact.ExampleFirst.wording) })
        assertTrue(system.any { it.name.startsWith("SYSTEM") && it.preview!!.contains("敏感行已隐藏") })
        assertTrue(user.any { it.kind == "History" && it.preview == null })
        assertTrue(user.any { it.kind == "CurrentInput" && it.preview == null })
        assertTrue(user.any { it.kind == "CurrentInput" && it.localText?.trim() == "〔敏感行已隐藏〕" })
        assertTrue(user.any { it.name == "JPEG 图片 640×480" && it.preview == null })
        assertEquals(PromptWireOutcome.Completed, snapshot.outcome)
        assertEquals(PromptUsage(356, 7, 363), snapshot.usage)
        assertEquals(200, snapshot.httpStatus)
        assertEquals("high", snapshot.effort)
        val serialized = snapshot.encodePromptSnapshot().toString()
        listOf("SYNTHETIC_", "Authorization", "Cookie", image, "base64", "reasoning").forEach {
            assertFalse(it, serialized.contains(it))
        }
    }

    @Test
    fun transportFailureRequiresWrittenBodyAndUsesOnlyNumericStatus(): Unit = runBlocking {
        val chat = UnifiedChat(testRurikoPersona())
        val capture = PromptRequestCapture()
        val preflight = SiwcResponses.dialogueEndpoint("synthetic-model", "", capture = capture) {
            throw IllegalStateException("SYNTHETIC_AUTH_TOKEN")
        }
        assertTrue(chat.send(UnifiedConversationMode.Ordinary, "随便聊聊。", 0, false, false, null, preflight) is UnifiedChatResult.Rejected)
        assertNull(capture.snapshot)

        val rejected = PromptRequestCapture()
        val endpoint = SiwcResponses.dialogueEndpoint("synthetic-model", "", capture = rejected) {
            rejected.bodyWritten()
            rejected.httpStatus(429)
            throw IllegalStateException("SYNTHETIC_RESPONSE_PRIVATE")
        }
        val result = chat.send(UnifiedConversationMode.Ordinary, "随便聊聊。", 0, false, false, null, endpoint)
        assertTrue(result is UnifiedChatResult.Rejected)
        val snapshot = checkNotNull(rejected.snapshot)
        assertEquals(PromptWireOutcome.HttpFailure, snapshot.outcome)
        assertEquals(429, snapshot.httpStatus)
        assertNull(snapshot.usage)
        assertFalse(snapshot.encodePromptSnapshot().toString().contains("SYNTHETIC_RESPONSE_PRIVATE"))

        val interrupted = PromptRequestCapture()
        val disconnected = SiwcResponses.dialogueEndpoint("synthetic-model", "", capture = interrupted) {
            interrupted.bodyWritten()
            throw java.io.IOException("SYNTHETIC_CONNECTION_DETAIL")
        }
        assertTrue(chat.send(UnifiedConversationMode.Ordinary, "早安", 0, false, false, null, disconnected) is UnifiedChatResult.Rejected)
        assertEquals(PromptWireOutcome.Unfinished, interrupted.snapshot?.outcome)
        assertNull(interrupted.snapshot?.httpStatus)
    }

    @Test
    fun savedNamedOriginalAndCandidateReopenInTheirOwnerAndKeepHistoricalInstructions(): Unit = runBlocking {
        val root = folder.newFolder()
        val pass = "synthetic-passphrase-928".toCharArray()
        val message: String
        val conversation: UUID
        lateinit var original: ReplyPromptSnapshot
        lateinit var candidate: ReplyPromptSnapshot
        val chat = UnifiedChat(testRurikoPersona())
        fun endpoint(capture: PromptRequestCapture, reply: String) =
            SiwcResponses.dialogueEndpoint("synthetic-model", "", capture = capture) {
                capture.bodyWritten()
                capture.httpStatus(200)
                reply
            }

        MemoryRepository.open(root, RurikoMemoryRole, "合成甲", pass.copyOf(), true).use { owner ->
            val info = owner.conversations.create("日语会话")
            conversation = info.id
            val archive = owner.conversations.open(info.id)
            val capture = PromptRequestCapture()
            val answer = chat.send(UnifiedConversationMode.NamedOrdinary, "说个日语例句。", 0, false, false, null,
                endpoint(capture, "第一份合成回复。"), archive = archive, savePromptFrom = capture) as UnifiedChatResult.Sent
            message = answer.reply.messageId
            original = checkNotNull(archive.promptSnapshot(message, 0))
            val altered = RurikoSkillRouter { path ->
                File("src/main/assets", path).readText() + if (path.endsWith("/personality.md")) "\n更换为本次合成风格。" else ""
            }
            val regenerated = PromptRequestCapture()
            val revision = checkNotNull(archive.load().revision)
            assertTrue(UnifiedChat(altered).generateArchiveCandidate(
                archive, ArchiveReplyTarget(revision, 0), "请用其他题材造句。", endpoint(regenerated, "第二份合成候选。"),
                savePromptFrom = regenerated,
            ) is UnifiedChatResult.Sent)
            candidate = checkNotNull(archive.promptSnapshot(message, 1))
            assertNotEquals(original.requestId, candidate.requestId)
            assertFalse(original.encodePromptSnapshot().toString().contains("更换为本次合成风格"))
            assertTrue(candidate.encodePromptSnapshot().toString().contains("更换为本次合成风格"))
            val selectRevision = checkNotNull(archive.load().revision)
            assertTrue(chat.chooseArchiveVersion(archive, ArchiveReplyTarget(selectRevision, 0), 1))
            assertEquals(candidate.requestId, archive.promptSnapshot(message, 1)?.requestId)
            val sibling = owner.conversations.open(owner.conversations.create("另一会话").id)
            assertNull(sibling.promptSnapshot(message, 0))
        }

        val encrypted = File(root, "role-memory").listFiles()!!.single().readBytes().toString(Charsets.UTF_8)
        assertFalse(encrypted.contains(original.requestId.toString()))
        assertFalse(encrypted.contains("更换为本次合成风格"))
        MemoryRepository.open(root, RurikoMemoryRole, "合成甲", pass.copyOf(), false).use { owner ->
            val archive = owner.conversations.open(conversation)
            assertEquals(original, archive.promptSnapshot(message, 0))
            assertEquals(candidate, archive.promptSnapshot(message, 1))
            val projection = ConversationRepository(root).loadHistory(ConversationHistorySource.UnlockedArchive(archive))
            val row = projection.messages.single { it.selected }
            assertEquals(message, row.promptMessageId)
            assertEquals(1, row.promptVersion)
            assertNull(archive.promptSnapshot(message, 0, original.sentAt + PromptSnapshotRetentionMillis + 1))
            assertNotNull(archive.clearPromptSnapshots())
            assertNull(archive.promptSnapshot(message, 0))
            assertNull(archive.promptSnapshot(message, 1))
            assertEquals(2, archive.load().turns.single().versions.size)
            assertEquals(1, archive.load().turns.single().selectedVersion)
        }
        MemoryRepository.open(root, RurikoMemoryRole, "合成甲", pass.copyOf(), false).use { owner ->
            assertNull(owner.conversations.open(conversation).promptSnapshot(message, 1))
        }
    }

    @Test
    fun defaultOffInArchiveAndEphemeralRegistryCanNeitherCrossScopeNorRestoreAfterClearing(): Unit = runBlocking {
        val chat = UnifiedChat(testRurikoPersona())
        val capture = PromptRequestCapture()
        val endpoint = SiwcResponses.dialogueEndpoint("synthetic-model", "", capture = capture) {
            capture.bodyWritten()
            "仅测试默认设置。"
        }
        val password = "synthetic-passphrase-19".toCharArray()
        val root = folder.newFolder()
        DialogueV2History.create(root, "默认不开", password.copyOf()).use { archive ->
            val result = chat.send(UnifiedConversationMode.Archive, "你好。", 0, false, false, null, endpoint, archive = archive)
                as UnifiedChatResult.Sent
            val wire = checkNotNull(capture.snapshot)
            val key = ReplyPromptKey("page-a", result.reply.messageId, 0)
            val page = PromptMemory()
            page.put(key, wire)
            assertEquals(wire, page.get(key))
            assertNull(page.get(key.copy(conversationId = "page-b")))
            assertNull(page.get(key.copy(version = 1)))
            assertNull(archive.promptSnapshot(result.reply.messageId, 0))
            page.clear()
            assertNull(page.get(key))
            assertTrue(archive.load().turns.single().promptSnapshots.isEmpty())
        }
        DialogueV2History.unlock(root, "默认不开", password.copyOf()).use {
            assertTrue(it.load().turns.single().promptSnapshots.isEmpty())
        }
    }

    @Test
    fun retentionPrunesByAgeCountAndSizeWithoutDroppingReplies(): Unit = runBlocking {
        val capture = PromptRequestCapture()
        val endpoint = SiwcResponses.dialogueEndpoint("synthetic-model", "", capture = capture) {
            capture.bodyWritten()
            "合成回复。"
        }
        val sent = UnifiedChat(testRurikoPersona()).send(UnifiedConversationMode.Ordinary, "早安", 0, false, false, null, endpoint)
        assertTrue(sent is UnifiedChatResult.Sent)
        val fixture = checkNotNull(capture.snapshot)
        val now = fixture.sentAt
        val turns = List(24) { index ->
            DialogueV2Turn("合成问题 $index", listOf("合成回复。"), promptMessageId = UUID.randomUUID(), promptSnapshots = mapOf(
                0 to fixture.copy(requestId = UUID.randomUUID(), sentAt = now - index.toLong()),
            ))
        }
        val retained = turns.retainPromptSnapshots(now)
        val records = retained.flatMap { it.promptSnapshots.values }
        assertTrue(records.size in 1..PromptSnapshotLimit)
        assertTrue(records.sumOf { it.encodePromptSnapshot().toString().toByteArray(Charsets.UTF_8).size } <= PromptSnapshotMaxBytes)
        assertEquals(turns.map { it.user }, retained.map { it.user })
        assertTrue(retained.retainPromptSnapshots(now + PromptSnapshotRetentionMillis + 1).all { it.promptSnapshots.isEmpty() })
    }

    @Test
    fun confirmedLegacyArchiveImportDoesNotCopyPromptRecordsIntoAnotherConversation(): Unit = runBlocking {
        val root = folder.newFolder()
        val repository = ConversationRepository(root)
        val password = "synthetic-passphrase-31".toCharArray()
        val capture = PromptRequestCapture()
        val chat = UnifiedChat(testRurikoPersona())
        DialogueV2History.create(repository.legacyArchives, "原加密会话", password.copyOf()).use { source ->
            val original = chat.send(
                UnifiedConversationMode.Archive, "说说读书。", 0, false, false, null,
                SiwcResponses.dialogueEndpoint("synthetic-model", "", capture = capture) {
                    capture.bodyWritten()
                    "合成的原始回复。"
                }, archive = source, savePromptFrom = capture,
            ) as UnifiedChatResult.Sent
            val record = checkNotNull(source.promptSnapshot(original.reply.messageId, 0))
            assertEquals(ArchiveImportResult.Imported, repository.importArchive(source, "确认的加密副本"))
            assertEquals(ArchiveImportResult.AlreadyImported, repository.importArchive(source, "确认的加密副本"))
            val importedDir = File(root, "conversation-imports")
            DialogueV2History.unlock(importedDir, "确认的加密副本", password.copyOf()).use { imported ->
                assertNull(imported.promptSnapshot(original.reply.messageId, 0))
                assertEquals(original.reply.text, imported.load().turns.single().reply)
            }
            assertEquals(record, source.promptSnapshot(original.reply.messageId, 0))
            source.prunePromptSnapshots(record.sentAt + PromptSnapshotRetentionMillis + 1)
            assertTrue(source.load().turns.single().promptSnapshots.isEmpty())
            assertEquals(original.reply.text, source.load().turns.single().reply)
        }
    }
}
