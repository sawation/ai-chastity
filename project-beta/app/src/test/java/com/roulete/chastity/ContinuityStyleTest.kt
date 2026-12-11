package com.roulete.chastity

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ContinuityStyleTest {
    @Test
    fun thirtyOriginalMultiTurnExamplesAreScopedToRelevantSyntheticStyle() {
        val examples = ContinuityExamples.load { File("src/main/assets", it).readText() }
        assertEquals(30, examples.size)
        assertTrue(examples.all { it.beats.size in 3..8 })
        assertEquals("考试", ContinuityExamples.match("考试之后不太想讲话", examples)?.topic)
        assertNull(ContinuityExamples.match("这一句没有明确主题", examples))
    }

    @Test
    fun approvedReferencesAndVersionedStyleActuallyEnterTheProductionRequest(): Unit = runBlocking {
        val preference = DialogueStyleHint.entries.first()
        val fact = RoleMemoryFact.ExampleFirst
        val pack = SafeRolePack(styles = mapOf(ReviewedStyle.DryHumour to 1, ReviewedStyle.Lead to -1))
        assertEquals(pack, SafeRolePack.importPackage(pack.packageJson().toString()))
        assertTrue(pack.diffFrom(SafeRolePack()).getValue(RurikoV4TextModule.Core).after.contains(ReviewedStyle.Lead.lighter))
        assertThrows(IllegalArgumentException::class.java) {
            SafeRolePack.importPackage("""{"format":"ruriko-safe-role-pack-v1","modules":{},"styles":{"DryHumour":12}}""")
        }
        val work = SafeRoleVersion(java.util.UUID.randomUUID(), 13L, pack)
        val pipe = UnifiedChat(testRurikoPersona(), workingCopy = { work }) {
            DialogueReference(hints = listOf(preference))
        }
        var captured = ""
        val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "") {
            captured = JSONObject(it.toString(Charsets.UTF_8)).getString("instructions")
            "合成回复用于验证。"
        }
        val ordinary = pipe.send(
            UnifiedConversationMode.Ordinary, "我昨天看到的考试故事真有趣，聊聊日语例句。", 0, false, true,
            RoleMemorySource { _, _ -> listOf(fact) }, endpoint, continuity = ChatContinuity(),
        ) as UnifiedChatResult.Sent
        assertTrue(captured.contains(preference.guidance))
        assertTrue(captured.contains(fact.wording))
        assertTrue(captured.contains(ReviewedStyle.DryHumour.stronger))
        assertTrue(captured.contains("本机原创风格示例"))
        assertEquals("${RurikoReviewedOriginal.label}/${work.id}", ordinary.reply.diagnostics.personaVersion)
        val condensed = pipe.send(UnifiedConversationMode.Ordinary, "还是随便聊聊。", 0, false, false, null,
            endpoint, continuity = ChatContinuity(examples = false, condensedRole = true)) as UnifiedChatResult.Sent
        assertEquals(3, condensed.reply.diagnostics.curatedModules.size)
        assertTrue(condensed.reply.diagnostics.skippedSections.any { it.name == "relationship" })
        assertFalse(captured.contains("本机原创风格示例"))
    }
    @Test
    fun compareOnlyReviewedProjectionsOnTheSameWireWithoutARealModel(): Unit = runBlocking {
        val pipeline = UnifiedChat(testRurikoPersona())
        val question = "考试以后你呢？"
        val history = listOf(DialogueV2Turn("我刚才在聊考试。", "先把考场放一会儿。"))
        val records = JSONArray()
        val configs = listOf(
            "精简安全投影" to ChatContinuity(examples = false, condensedRole = true),
            "完整安全投影" to ChatContinuity(examples = false),
            "完整安全投影与本机示例" to ChatContinuity(),
        )
        configs.forEach { (name, config) ->
            val endpoint = SiwcResponses.dialogueEndpoint("gpt-synthetic-model", "") {
                records.put(JSONObject().put("variant", name).put("request", JSONObject(it.toString(Charsets.UTF_8))))
                "合成响应"
            }
            assertTrue(pipeline.send(UnifiedConversationMode.Ordinary, question, 0, false, false, null, endpoint,
                approvedRecentTurns = history, continuity = config) is UnifiedChatResult.Sent)
        }
        val bodies = (0 until records.length()).map { records.getJSONObject(it).getJSONObject("request") }
        val sharedHistory = bodies.first().getJSONArray("input").toString()
        assertTrue(bodies.all { it.getJSONArray("input").toString() == sharedHistory })
        assertFalse(bodies[0].getString("instructions").contains("社交意图"))
        assertTrue(bodies[1].getString("instructions").contains("社交意图"))
        assertTrue(bodies[2].getString("instructions").contains("本机原创风格示例"))
        System.getenv("BETA_CONTINUITY_COMPARISON_OUT")?.let {
            File(it).writeText(JSONObject().put("sentToRealModel", false).put("variants", records).toString(2))
        }
    }

}
