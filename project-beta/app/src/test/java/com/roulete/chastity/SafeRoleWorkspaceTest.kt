package com.roulete.chastity

import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafeRoleWorkspaceTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun workCopyExportImportDiffRollbackAndDefaultKeepImmutableVersionHistory() {
        val directory = files.newFolder()
        val file = File(directory, "work.json")
        val workspace = SafeRoleWorkspace(file)
        val speech = RurikoV4TextModule.Speech
        val reviewed = SafeRoleLine.DirectReply
        val earlier = workspace.save(SafeRolePack().withText(speech, reviewed.wording), null, 10)
        val changed = earlier.pack.withText(speech, SafeRoleLine.SpecificOpening.wording)
        val current = workspace.save(changed, earlier.id, 20)
        val diff = current.pack.diffFrom(earlier.pack).getValue(speech)
        assertEquals(listOf(reviewed.wording), diff.before)
        assertEquals(listOf(SafeRoleLine.SpecificOpening.wording), diff.after)
        assertEquals(current.pack, SafeRolePack.importPackage(current.pack.packageJson().toString()))
        assertFalse(current.pack.packageJson().toString().contains(current.id.toString()))
        assertThrows(IllegalStateException::class.java) { workspace.save(SafeRolePack(), earlier.id) }
        val restored = workspace.save(earlier.pack, current.id, 30)
        val defaults = workspace.save(SafeRolePack(), restored.id, 40)
        assertNotEquals(earlier.id, restored.id)
        assertEquals(listOf(defaults, restored, current, earlier), SafeRoleWorkspace(file).history())
        assertTrue(defaults.pack.lines.isEmpty())
    }

    @Test
    fun onlyReviewedIdsWithinTheCorrectModuleCanEnterTheWorkingCopy() {
        val workspace = SafeRoleWorkspace(File(files.newFolder(), "work.json"))
        val inputs = listOf(
            """{"format":"ruriko-safe-role-pack-v1","modules":{"../anything":["DirectReply"]}}""",
            """{"format":"ruriko-safe-role-pack-v1","modules":{"speech-style":["LightTeasing"]}}""",
            """{"format":"ruriko-safe-role-pack-v1","modules":{"speech-style":["DirectReply","DirectReply"]}}""",
            """{"format":"ruriko-safe-role-pack-v1","modules":{"speech-style":"DirectReply"}}""",
            """{"format":"ruriko-safe-role-pack-v1","modules":{},"payload":"SYNTHETIC_VALUE"}""",
            """{"format":"ruriko-v4","modules":{}}""",
            " ".repeat(SafeRolePackLimit + 1),
        )
        for (raw in inputs) {
            assertThrows(Exception::class.java) {
                workspace.save(SafeRolePack.importPackage(raw), null)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeRolePack().withText(RurikoV4TextModule.Speech, "Authorization: Bearer SYNTHETIC_VALUE")
        }
        assertNull(workspace.current())
    }

    @Test
    fun ordinaryRequestsAndLabUseOnlyConfirmedChangesAndOldSealedCapturesStayUnchanged(): Unit = runBlocking {
        val directory = files.newFolder()
        val workspace = SafeRoleWorkspace(File(directory, "work.json"))
        val persona = testRurikoPersona()
        val chat = UnifiedChat(persona, workingCopy = workspace::current)
        val shown = SafeRoleLine.DirectReply
        val syntheticModel = "gpt-synthetic-model"
        val record = mutableListOf<JSONObject>()

        fun endpoint(capture: PromptRequestCapture) =
            SiwcResponses.dialogueEndpoint(syntheticModel, "", capture = capture) { bytes ->
                capture.bodyWritten()
                capture.httpStatus(200)
                record += JSONObject(bytes.toString(Charsets.UTF_8))
                "合成输出，只验证请求链。"
            }

        DialogueV2History.create(directory, "合成档案", "synthetic-passphrase-1".toCharArray()).use { archive ->
            val firstCapture = PromptRequestCapture()
            val first = chat.send(
                UnifiedConversationMode.Archive, "我们聊聊茶叶。", 0, false, false, null, endpoint(firstCapture),
                archive = archive, savePromptFrom = firstCapture,
            ) as UnifiedChatResult.Sent
            val original = checkNotNull(archive.promptSnapshot(first.reply.messageId, 0))
            val beforeBytes = original.encodePromptSnapshot().toString()
            val change = workspace.save(SafeRolePack(listOf(shown)), null)
            val secondCapture = PromptRequestCapture()
            val second = chat.send(
                UnifiedConversationMode.Archive, "天色很好。", 0, false, false, null, endpoint(secondCapture),
                archive = archive, savePromptFrom = secondCapture,
            ) as UnifiedChatResult.Sent
            assertFalse(record[0].getString("instructions").contains(shown.wording))
            assertTrue(record[1].getString("instructions").contains(shown.wording))
            assertEquals(change.label, archive.promptSnapshot(second.reply.messageId, 0)?.pack)
            assertEquals(beforeBytes, archive.promptSnapshot(first.reply.messageId, 0)?.encodePromptSnapshot().toString())

            val testLab = PromptLabSession(PromptLabModel(syntheticModel, "", false), persona, change)
            val slot = PromptLabSlot(PromptLabGroup.D, 0)
            val setup = slot.group.defaults()
            val view = testLab.preview(slot, setup)
            assertTrue(view.wire.contains(shown.wording))
            assertEquals(change.label, view.diagnostics.personaVersion)
            val estimate = checkNotNull(testLab.builtinEstimate(slot, setup, 0, null))
            assertTrue(estimate < view.diagnostics.estimatedTokens)
            assertNull(testLab.requestConsent(view))

            val before = archive.load()
            val transient = chat.generateCandidate("聊聊周末。", endpoint(PromptRequestCapture()), useWorkingCopy = false)
            assertTrue(transient is UnifiedChatResult.Sent)
            assertFalse(record.last().getString("instructions").contains(shown.wording))
            assertEquals(before, archive.load())
        }
    }

    @Test
    fun aWorkingCopyCannotReplaceMissingOrInvalidMandatoryFiles(): Unit = runBlocking {
        val workspace = SafeRoleWorkspace(File(files.newFolder(), "work.json"))
        workspace.save(SafeRolePack(listOf(SafeRoleLine.DirectReply)), null)
        val persona = RurikoSkillRouter { path ->
            if (path.endsWith("speech-style.md")) throw FileNotFoundException(path)
            File("src/main/assets", path).readText()
        }
        val chat = UnifiedChat(persona, workingCopy = workspace::current)
        var sends = 0
        val result = chat.send(UnifiedConversationMode.Ordinary, "你好。", 0, false, false, null, DialogueTextEndpoint {
            sends++
            "合成输出。"
        })
        assertTrue(result is UnifiedChatResult.Rejected)
        assertEquals(0, sends)
    }

    @Test
    fun inspectorSearchAndBothFormatsUseOnlyTheCapturedAllowlist(): Unit = runBlocking {
        val capture = PromptRequestCapture()
        val chat = UnifiedChat(testRurikoPersona())
        val endpoint = SiwcResponses.dialogueEndpoint(
            "gpt-synthetic-model", "medium", capture = capture,
            images = { listOf("data:image/jpeg;base64,SYNTHETIC_BASE64") },
            imageSizes = { listOf(PromptImageSize(111, 222)) },
        ) { bytes ->
            assertTrue(bytes.toString(Charsets.UTF_8).contains("SYNTHETIC_USER_CREDENTIAL"))
            capture.bodyWritten()
            capture.httpStatus(200)
            "合成输出。"
        }
        val result = chat.send(
            UnifiedConversationMode.Ordinary, "聊聊日语。SYNTHETIC_USER_CREDENTIAL", 1, true, false,
            RoleMemorySource { _, _ -> listOf(RoleMemoryFact.ExampleFirst) }, endpoint,
        )
        assertTrue(result is UnifiedChatResult.Sent)
        val snapshot = checkNotNull(capture.snapshot)
        val json = snapshot.reviewedDocument(ReviewedDocumentType.Json)
        val text = snapshot.reviewedDocument(ReviewedDocumentType.Text)
        assertEquals(snapshot.requestId.toString(), JSONObject(json.text).getString("request"))
        assertEquals("siwc-redacted-capture-v1", JSONObject(json.text).getString("format"))
        assertTrue(text.search("jpeg").single().contains("111×222"))
        assertTrue(text.search(RoleMemoryFact.ExampleFirst.wording).isNotEmpty())
        assertTrue(text.text.contains("未捕获可导出的正文"))
        for (export in listOf(json, text)) {
            assertFalse(export.text.contains("SYNTHETIC_USER_CREDENTIAL"))
            assertFalse(export.text.contains("SYNTHETIC_BASE64"))
            assertFalse(export.text.contains("Authorization"))
            assertFalse(export.text.contains("Cookie"))
        }
        val unknown = snapshot.copy(
            requestId = UUID.randomUUID(),
            messages = snapshot.messages + PromptWireMessage(PromptWireRole.Developer, listOf(
                PromptWirePart("unknown", "SYNTHETIC_UNKNOWN_CONTENT", 12, 3, "SYNTHETIC_UNAPPROVED"),
                PromptWirePart("System", "伪造的文字", 12, 3, "Authorization: Bearer SYNTHETIC_TOKEN"),
            )),
        )
        val sanitized = unknown.reviewedDocument(ReviewedDocumentType.Json).text
        assertFalse(sanitized.contains("SYNTHETIC_"))
        assertTrue(sanitized.contains("Developer"))
        assertNotNull(unknown.reviewedDocument(ReviewedDocumentType.Text))
    }
}
