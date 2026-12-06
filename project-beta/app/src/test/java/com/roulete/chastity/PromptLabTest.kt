package com.roulete.chastity

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PromptLabTest {
    @get:Rule val folder = TemporaryFolder()
    private val model = PromptLabModel("gpt-synthetic-model", "medium", sendAvailable = true)
    private val slot = PromptLabSlot(PromptLabGroup.D, 0)

    @Test
    fun eightQuestionsAndFourArmsUseTheSameContextAndActualSiwcWireShape() {
        assertEquals(listOf(
            "你是谁？", "今天不想学习了。", "主人最好了。", "你是笨蛋。",
            "嘿嘿，我偏要多学习一会儿。", "考了N1，不过估计有点难过。", "我觉得你说错了。", "你输了。",
        ), PromptLabQuestions)
        val lab = PromptLabSession(model.copy(sendAvailable = false), testRurikoPersona())
        val matrix = JSONArray()
        for (item in PromptLabQuestions.indices) {
            val arms = PromptLabGroup.entries.map { arm -> lab.preview(PromptLabSlot(arm, item), arm.defaults()) }
            val instructions = mutableSetOf<String>()
            for ((index, preview) in arms.withIndex()) {
                val json = JSONObject(preview.wire)
                assertEquals(model.model, json.getString("model"))
                assertEquals(model.effort, json.getJSONObject("reasoning").getString("effort"))
                assertFalse(json.getBoolean("store"))
                assertTrue(json.getBoolean("stream"))
                assertFalse(json.has("tools"))
                assertFalse(json.has("tool_choice"))
                assertEquals("\n当前用户：${JSONObject.quote(PromptLabQuestions[item])}", userText(json))
                val system = json.getString("instructions")
                assertFalse(system.contains(PromptLabQuestions[item]))
                assertEquals(index > 0, system.contains("角色身份："))
                assertEquals(index >= 2, system.contains("语言风格："))
                assertEquals(index >= 2, system.contains("关系定位："))
                assertEquals(index >= 2, system.contains("示例只说明表达方式"))
                assertEquals(index == 3, system.contains("社交意图："))
                assertEquals(index == 3, system.contains("核心价值观："))
                assertTrue(instructions.add(system))
                assertEquals(0, preview.diagnostics.recentTurns)
                assertEquals(0, preview.diagnostics.approvedMemoryCount)
                assertNull(lab.requestConsent(preview))
                assertNull(lab.record(preview))
                matrix.put(JSONObject().put("question", preview.question).put("arm", preview.slot.group.name)
                    .put("estimatedTokens", preview.diagnostics.estimatedTokens).put("body", json))
            }
        }
        System.getenv("BETA_PROMPT_LAB_FIXTURE_OUT")?.let { path ->
            File(path).writeText(JSONObject().put("source", "Local synthetic request previews only")
                .put("modelInvocations", 0).put("previews", matrix).toString(2))
        }
    }

    @Test
    fun editsOrderAndQuotaOnlyInsideTheExperimentAndKeepsProductionCoreRequired() {
        val persona = testRurikoPersona()
        val lab = PromptLabSession(model, persona)
        val defaults = slot.group.defaults()
        val edited = defaults.move(RurikoV4TextModule.Speech, -1)
            .toggle(RurikoV4TextModule.SocialIntent)
            .copy(exampleLimit = 2, styleDraft = PromptLabStyleLines.first())
        val preview = lab.preview(slot, edited)
        val text = JSONObject(preview.wire).getString("instructions")
        assertTrue(text.indexOf("语言风格：") < text.indexOf("人格："))
        assertFalse(text.contains("社交意图："))
        assertTrue(text.contains(PromptLabStyleLines.first()))
        assertEquals(2, preview.diagnostics.inspectedSections.count { it.kind == PromptSectionKind.Example })
        val plain = DialoguePromptBuilder.build(PromptLabQuestions.first(), emptyList(), false, null, persona = persona)
        assertTrue(plain.instructions.contains("社交意图："))
        assertFalse(plain.instructions.contains("实验语言设置"))
        assertThrows(IllegalArgumentException::class.java) {
            lab.preview(slot, edited.copy(styleDraft = "Authorization: Bearer SYNTHETIC_CREDENTIAL"))
        }
        val missing = RurikoSkillRouter { path ->
            if (path.endsWith("personality.md")) throw java.io.FileNotFoundException(path)
            File("src/main/assets", path).readText()
        }
        assertThrows(PersonaConfigurationException::class.java) {
            DialoguePromptBuilder.build(PromptLabQuestions.first(), emptyList(), false, null, persona = missing)
        }
        val noRole = PromptLabSession(model, missing).preview(PromptLabSlot(PromptLabGroup.A, 0), PromptLabGroup.A.defaults())
        assertTrue(noRole.diagnostics.curatedModules.isEmpty())
    }

    @Test
    fun approvalIsSingleUseAndOnWireMatchesTheOneQuestionShownInConsent(): Unit = runBlocking {
        val lab = PromptLabSession(model, testRurikoPersona())
        val draft = lab.preview(slot, slot.group.defaults())
        val sent = mutableListOf<String>()
        assertTrue(sent.isEmpty())
        val cancelled = checkNotNull(lab.requestConsent(draft))
        assertTrue(cancelled.message.contains("可能消耗额度"))
        assertEquals(PromptLabQuestions.first(), cancelled.question)
        assertEquals(PromptLabGroup.D, cancelled.group)
        lab.cancelConsent(cancelled)
        val ticket = checkNotNull(lab.requestConsent(draft))
        val transportStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val endpoint = SiwcResponses.dialogueEndpoint(model.model, model.effort) { bytes ->
            assertTrue(lab.allowsWrite(ticket))
            sent += JSONObject(bytes.toString(Charsets.UTF_8)).toString(2)
            transportStarted.complete(Unit)
            release.await()
            "这是模拟响应，仅用于验证试发。"
        }
        assertEquals(PromptLabAttempt.Discarded, lab.send(cancelled, endpoint, PromptLabOrigin.Simulated))
        val first = async { lab.send(ticket, endpoint, PromptLabOrigin.Simulated) }
        transportStarted.await()
        assertEquals(PromptLabAttempt.Discarded, lab.send(ticket, endpoint, PromptLabOrigin.Simulated))
        assertNull(lab.requestConsent(draft))
        release.complete(Unit)
        val result = first.await() as PromptLabAttempt.Completed
        assertEquals(PromptLabOrigin.Simulated, result.record.origin)
        assertEquals(draft.wire, sent.single())
        assertEquals(result.record, lab.record(draft))
    }

    @Test
    fun explicitlySelectedHistoryAndApprovedFactsStayOfflineAndDoNotChangeTheCandidate(): Unit = runBlocking {
        val lab = PromptLabSession(model, testRurikoPersona())
        val directory = folder.newFolder()
        DialogueV2History.create(directory, "合成实验来源", "synthetic-passphrase-107".toCharArray()).use { archive ->
            val seed = DialogueV2Turn("SYNTHETIC_HISTORY_MARKER 上次聊例句。", listOf("合成原回复。", "合成候选。"), 1)
            val before = checkNotNull(archive.save(archive.load().revision, listOf(seed)))
            val source = PromptLabLocalContext(before.turns, listOf(RoleMemoryFact.ExampleFirst, RoleMemoryFact.ReadingPractice))
            val withMemory = lab.preview(slot, slot.group.defaults(), memoryLimit = 1, localContext = source)
            val comparison = lab.preview(PromptLabSlot(PromptLabGroup.A, 0), PromptLabGroup.A.defaults(), 1, source)
            assertTrue(withMemory.localOnly)
            assertEquals(1, withMemory.diagnostics.recentTurns)
            assertEquals(1, withMemory.diagnostics.approvedMemoryCount)
            assertEquals(1, comparison.diagnostics.recentTurns)
            assertEquals(1, comparison.diagnostics.approvedMemoryCount)
            assertFalse(withMemory.wire.contains("SYNTHETIC_HISTORY_MARKER"))
            assertTrue(withMemory.wire.contains(RoleMemoryFact.ExampleFirst.wording))
            assertFalse(withMemory.wire.contains(RoleMemoryFact.ReadingPractice.wording))
            assertNull(lab.requestConsent(withMemory))
            val synthetic = lab.preview(slot, slot.group.defaults())
            assertEquals(0, synthetic.diagnostics.recentTurns)
            assertFalse(synthetic.wire.contains(RoleMemoryFact.ExampleFirst.wording))
            val ticket = checkNotNull(lab.requestConsent(synthetic))
            val sent = lab.send(ticket, SiwcResponses.dialogueEndpoint(model.model, model.effort) { bytes ->
                assertFalse(bytes.toString(Charsets.UTF_8).contains("SYNTHETIC_HISTORY_MARKER"))
                "这是另一条模拟响应。"
            }, PromptLabOrigin.Simulated)
            assertTrue(sent is PromptLabAttempt.Completed)
            assertEquals(before, archive.load())
            assertEquals(1, archive.load().turns.single().selectedVersion)
        }
    }

    @Test
    fun ratingIsManualAndClearingDiscardsScoresAndInvalidatesEarlierConsent(): Unit = runBlocking {
        val lab = PromptLabSession(model, testRurikoPersona())
        val draft = lab.preview(slot, slot.group.defaults())
        val ticket = checkNotNull(lab.requestConsent(draft))
        val endpoint = SiwcResponses.dialogueEndpoint(model.model, model.effort) { "占位的模拟结果。" }
        val first = lab.send(ticket, endpoint, PromptLabOrigin.Simulated) as PromptLabAttempt.Completed
        assertTrue(first.record.scores.isEmpty())
        PromptLabMetric.entries.forEach { metric ->
            assertNotNull(lab.score(first.record, metric, metric.maximum))
        }
        assertEquals(8, lab.record(draft)?.scores?.size)
        assertNull(lab.score(first.record, PromptLabMetric.Preaching, 5))
        val changed = lab.preview(slot, slot.group.defaults().copy(exampleLimit = 0))
        assertNull(lab.record(changed))
        val stale = checkNotNull(lab.requestConsent(changed))
        lab.clear()
        assertEquals(PromptLabAttempt.Discarded, lab.send(stale, endpoint, PromptLabOrigin.Simulated))
        assertNull(lab.requestConsent(draft))
        assertNull(lab.record(draft))
        assertNull(lab.score(first.record, PromptLabMetric.Preaching, 2))
        val fresh = lab.preview(slot, slot.group.defaults())
        assertNotNull(lab.requestConsent(fresh))
    }

    @Test
    fun scopeClearDuringASendDiscardsTheLateResultAndRejectsStructuredModelOutput(): Unit = runBlocking {
        val lab = PromptLabSession(model, testRurikoPersona())
        val draft = lab.preview(slot, slot.group.defaults())
        val ticket = checkNotNull(lab.requestConsent(draft))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val pending = async {
            lab.send(ticket, SiwcResponses.dialogueEndpoint(model.model, model.effort) {
                started.complete(Unit)
                release.await()
                "已退出作用域的模拟响应。"
            }, PromptLabOrigin.Simulated)
        }
        started.await()
        lab.clear()
        assertFalse(lab.allowsWrite(ticket))
        release.complete(Unit)
        assertEquals(PromptLabAttempt.Discarded, pending.await())
        val next = lab.preview(slot, slot.group.defaults())
        val rejected = checkNotNull(lab.requestConsent(next))
        assertEquals(PromptLabAttempt.Failed, lab.send(rejected,
            SiwcResponses.dialogueEndpoint(model.model, model.effort) { """{"tool_calls":[]}""" }, PromptLabOrigin.Simulated))
        assertNull(lab.record(next))
    }

    private fun userText(json: JSONObject): String {
        val input = json.getJSONArray("input")
        assertEquals(1, input.length())
        val user = input.getJSONObject(0)
        assertEquals("user", user.getString("role"))
        val content = user.getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals("input_text", content.getJSONObject(0).getString("type"))
        return content.getJSONObject(0).getString("text")
    }
}
