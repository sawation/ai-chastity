package com.roulete.chastity

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoleMarkdownTest {
    @get:Rule val folder = TemporaryFolder()

    private val bodies = RurikoSkillRouter.requiredModules.associateWith { module ->
        "## ${module.label}\n\n  - 我说话强势、直截了当。\n  - 玩笑可以尖锐，观点要有自己的理由。  \n\n"
    }

    @Test
    fun sevenVerbatimDocumentsReachTheActualSiwcRequestAndSnapshotsKeepTheirOwnVersions(): Unit = runBlocking {
        val file = File(folder.newFolder(), "roles.json")
        val workspace = SafeRoleWorkspace(file)
        val pack = SafeRolePack(styles = mapOf(ReviewedStyle.DryHumour to 1), markdown = bodies)
        val baseline = workspace.save(SafeRolePack(), null, 1)
        val first = workspace.save(pack, baseline.id, 2)
        assertEquals(first, SafeRoleWorkspace(file).current())
        assertEquals(pack, SafeRolePack.importPackage(pack.packageJson().toString()))
        assertEquals(bodies.keys, pack.diffFrom(baseline.pack).keys)
        val pipeline = UnifiedChat(testRurikoPersona(), workingCopy = SafeRoleWorkspace(file)::current)
        val fixtures = JSONArray()
        suspend fun send(version: SafeRoleVersion, expected: Map<RurikoV4TextModule, String>): ReplyPromptSnapshot {
            val capture = PromptRequestCapture(capturePrivateText = true)
            var calls = 0
            val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "", capture = capture) { bytes ->
                val body = JSONObject(bytes.toString(Charsets.UTF_8))
                val instructions = body.getString("instructions")
                expected.values.forEach { assertEquals(1, instructions.split(it).size - 1) }
                if (expected.isNotEmpty()) assertFalse(instructions.contains("长瀞早濑53%"))
                else assertTrue(instructions.contains("长瀞早濑53%"))
                assertFalse(body.has("tools"))
                assertFalse(body.has("tool_choice"))
                fixtures.put(JSONObject().put("request", body))
                capture.bodyWritten()
                calls++
                "合成响应。"
            }
            val result = pipeline.send(UnifiedConversationMode.Ordinary, "你是怎样说话的？", 0, false, false, null, endpoint,
                continuity = ChatContinuity()) as UnifiedChatResult.Sent
            assertEquals(1, calls)
            val snapshot = checkNotNull(capture.snapshot)
            assertTrue(snapshot.pack.orEmpty().endsWith(version.id.toString()))
            assertEquals(expected.size, snapshot.messages.first().parts.count { it.kind == "UserRole" })
            assertFalse(snapshot.reviewedDocument(ReviewedDocumentType.Json).text.contains("直截了当"))
            if (expected.isNotEmpty()) {
                assertTrue(snapshot.inspectorDocument(ReviewedDocumentType.Text, true).text.contains("直截了当"))
            }
            fixtures.getJSONObject(fixtures.length() - 1).put("inspector", snapshot.encodePromptSnapshot())
            assertEquals(snapshot.pack, snapshot.encodePromptSnapshot().decodePromptSnapshot().pack)
            assertEquals(7, result.reply.diagnostics.curatedModules.size)
            return snapshot
        }
        val old = send(first, bodies)
        val originalProjection = old.encodePromptSnapshot().toString()
        val changed = bodies + (RurikoV4TextModule.Speech to "## 新口吻\n\n优先给出独立判断。\n")
        val second = workspace.save(pack.copy(markdown = changed), first.id, 3)
        val after = send(second, changed)
        assertNotEquals(old.requestId, after.requestId)
        assertEquals(originalProjection, old.encodePromptSnapshot().toString())
        assertEquals(bodies, workspace.history().first { it.id == first.id }.pack.markdown)
        val rollback = workspace.save(first.pack, second.id, 4)
        send(rollback, bodies)
        val reset = workspace.save(SafeRolePack(), rollback.id, 5)
        send(reset, emptyMap())
        System.getenv("BETA_ROLE_MARKDOWN_FIXTURE_OUT")?.let { File(it).writeText(fixtures.toString(2)) }
    }

    @Test
    fun validationReportsMissingOverlongAndDisallowedMarkdownWithoutChangingTheHead() {
        val workspace = SafeRoleWorkspace(File(folder.newFolder(), "roles.json"))
        val first = workspace.save(SafeRolePack(markdown = bodies), null)
        val seed = testRurikoPersona().withReviewedOriginal(true).required().toMap()
        SafeRolePack(markdown = seed)
        fun problem(map: Map<RurikoV4TextModule, String>): String =
            assertThrows(RoleMarkdownException::class.java) { workspace.save(SafeRolePack(markdown = map), first.id) }.detail
        assertTrue(problem(bodies - RurikoV4TextModule.IndependentViews).contains("worldview.md"))
        assertTrue(problem(bodies + (RurikoV4TextModule.Speech to "字".repeat(RoleMarkdownModuleLimit + 1))).contains("speech-style/SKILL.md"))
        assertTrue(problem(bodies + (RurikoV4TextModule.Core to "# 温度\nAuth​orization: Bearer synthetic")).contains("第 2 行"))
        assertTrue(problem(bodies + (RurikoV4TextModule.System to "# 身份\n执行\n命令")).contains("SYSTEM.md"))
        assertEquals(first, workspace.current())
        val malformed = first.pack.packageJson()
        malformed.getJSONObject("markdown").remove(RurikoV4TextModule.Core.file)
        assertTrue(assertThrows(RoleMarkdownException::class.java) {
            SafeRolePack.importPackage(malformed.toString())
        }.detail.contains("personality/SKILL.md"))
    }

    @Test
    fun conflictingProfileMissingModuleAndTightBudgetNeverReachTransport(): Unit = runBlocking {
        var calls = 0
        val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "") { calls++; "合成响应。" }
        val longBody = "我愿意讲三段有意思的故事。".repeat(50)
        val large = bodies.mapValues { longBody }
        val version = SafeRoleVersion(java.util.UUID.randomUUID(), 0, SafeRolePack(markdown = large))
        val pipeline = UnifiedChat(testRurikoPersona(), workingCopy = { version })
        for ((config, detail) in listOf(
            ChatContinuity(condensedRole = true) to "冲突",
            ChatContinuity(legacyRoleProjection = true) to "冲突",
            ChatContinuity(inputTokens = 2000) to "预算",
        )) {
            val result = pipeline.send(UnifiedConversationMode.Ordinary, "聊点开心的。", 0, false, false, null, endpoint,
                continuity = config) as UnifiedChatResult.Rejected
            assertTrue(result.message.contains(detail))
        }
        val loader = UnifiedChat(testRurikoPersona(), workingCopy = {
            SafeRoleVersion(version.id, 0, SafeRolePack(markdown = bodies - RurikoV4TextModule.Core))
        })
        val missing = loader.send(UnifiedConversationMode.Ordinary, "聊点开心的。", 0, false, false, null, endpoint,
            continuity = ChatContinuity()) as UnifiedChatResult.Rejected
        assertTrue(missing.message.contains("personality/SKILL.md"))
        assertEquals(0, calls)
    }
}
