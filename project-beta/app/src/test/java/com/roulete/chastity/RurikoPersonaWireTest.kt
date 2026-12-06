package com.roulete.chastity

import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private fun readPersonaAsset(path: String): String = File("src/main/assets", path).readText()

internal fun testRurikoPersona() = RurikoSkillRouter(::readPersonaAsset)

class RurikoPersonaWireTest {
    @Test
    fun eightIdenticalSyntheticPromptsUseTheProductionSiwcSerializerWithoutPrivateContextOrTools(): Unit = runBlocking {
        val cases = listOf(
            "你是谁？", "今天不想学习了。", "主人最好了。", "你是笨蛋。",
            "嘿嘿，我偏要多学习一会儿。", "考了N1，不过估计有点难过。", "我觉得你说错了。", "你输了。",
        )
        val records = JSONArray()
        val chat = UnifiedChat(testRurikoPersona())
        cases.forEach { message ->
            var calls = 0
            val endpoint = SiwcResponses.dialogueEndpoint("synthetic-model", "medium") { bytes ->
                calls++
                val body = JSONObject(bytes.toString(Charsets.UTF_8))
                val instructions = body.getString("instructions")
                assertTrue(body.getBoolean("stream"))
                assertFalse(body.getBoolean("store"))
                assertEquals("synthetic-model", body.getString("model"))
                assertEquals("medium", body.getJSONObject("reasoning").getString("effort"))
                assertFalse(body.has("tools"))
                assertFalse(body.has("previous_response_id"))
                assertEquals(1, body.getJSONArray("input").length())
                val user = body.getJSONArray("input").getJSONObject(0)
                assertEquals("user", user.getString("role"))
                val userText = user.getJSONArray("content").getJSONObject(0).getString("text")
                assertEquals("\n当前用户：${JSONObject.quote(message)}", userText)
                assertFalse(instructions.contains(message))
                assertFalse(instructions.contains("一般学习："))
                RurikoSkillRouter.requiredModules.forEach { module ->
                    assertEquals(module.file, 1, instructions.split("\n${module.label}：").size - 1)
                }
                assertTrue(instructions.length + userText.length <= DialogueV2PromptLimit)
                records.put(body)
                "合成响应，仅供管线测试。"
            }
            val result = chat.send(UnifiedConversationMode.Ordinary, message, 0, false, false, null, endpoint)
                as UnifiedChatResult.Sent
            assertEquals(1, calls)
            assertEquals(RurikoSkillRouter.requiredModules, result.reply.diagnostics.curatedModules)
            assertTrue(result.reply.diagnostics.skippedSections.any { it.name == "learning" })
            assertFalse(result.reply.diagnostics.inspectedSections.toString().contains(message))
        }
        System.getenv("BETA_PERSONA_FIXTURE_OUT")?.let { File(it).writeText(records.toString(2)) }
    }

    @Test
    fun requiredFileFailuresAndCoreBudgetRefuseBeforeSending(): Unit = runBlocking {
        RurikoSkillRouter.requiredModules.forEach { required ->
            val router = RurikoSkillRouter { path ->
                if (path == required.path) throw FileNotFoundException(path)
                readPersonaAsset(path)
            }
            val result = UnifiedChat(router).send(
                UnifiedConversationMode.Ordinary, "聊一会儿？", 0, false, false, null,
                SiwcResponses.dialogueEndpoint("synthetic-model", "") { error("Must not send") },
            ) as UnifiedChatResult.Rejected
            assertTrue(result.message.contains(required.file))
        }
        val blank = RurikoSkillRouter { path ->
            if (path == RurikoV4TextModule.Speech.path) "# 语言风格\n " else readPersonaAsset(path)
        }
        val result = UnifiedChat(blank).send(
            UnifiedConversationMode.Ordinary, "早安", 0, false, false, null,
            SiwcResponses.dialogueEndpoint("synthetic-model", "") { error("Must not send") },
        ) as UnifiedChatResult.Rejected
        assertTrue(result.message.contains("speech-style"))

        val baseline = DialoguePromptBuilder.build("早安", emptyList(), false, null)
        val budgetError = org.junit.Assert.assertThrows(PersonaConfigurationException::class.java) {
            DialoguePromptBuilder.build("早安", emptyList(), false, null,
                budget = baseline.text.length, persona = testRurikoPersona())
        }
        assertTrue(budgetError.asset.contains("预算"))
    }

    @Test
    fun wireKeepsOptedInHistorySeparateFromInstructionsAndDoesNotReadPrivateNotes(): Unit = runBlocking {
        var calls = 0
        val approved = RoleMemoryFact.ShortPractice
        val hint = DialogueStyleHint.Colloquial
        val chat = UnifiedChat(testRurikoPersona()) { DialogueReference(listOf(hint)) }
        val endpoint = SiwcResponses.dialogueEndpoint("synthetic-model", "") { bytes ->
            calls++
            val body = JSONObject(bytes.toString(Charsets.UTF_8))
            val instructions = body.getString("instructions")
            val user = body.getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text")
            assertTrue(instructions.contains(approved.wording))
            assertTrue(instructions.contains(hint.guidance))
            assertTrue(instructions.contains("示例只说明表达方式"))
            assertFalse(instructions.contains("SYNTHETIC_HISTORY"))
            assertTrue(user.contains("SYNTHETIC_HISTORY"))
            assertFalse(user.contains("SYNTHETIC_PRIVATE"))
            assertFalse(user.contains("SYNTHETIC_UNRELATED"))
            "合成响应。"
        }
        val sent = chat.send(
            UnifiedConversationMode.Ordinary, "想聊日语", 0, false, true, RoleMemorySource { _, _ -> listOf(approved) },
            endpoint, approvedRecentTurns = listOf(
                DialogueV2Turn("上次聊日语", "SYNTHETIC_HISTORY。" + "还在聊练习。".repeat(35)),
                DialogueV2Turn("我去爬山", "SYNTHETIC_UNRELATED"),
                DialogueV2Turn("日语 API key: SYNTHETIC_PRIVATE", "那就换个话题。"),
            ),
        ) as UnifiedChatResult.Sent
        assertEquals(1, calls)
        val checks = sent.reply.diagnostics
        assertEquals(1, checks.recentTurns)
        assertEquals(1, checks.approvedMemoryCount)
        assertTrue(checks.skippedSections.any { it.reason == "已按单条上限裁剪" })
        assertFalse(checks.inspectedSections.toString().contains("SYNTHETIC_HISTORY"))
    }

    @Test
    fun candidatesAndConfirmedPhotosUseTheSameWireBoundary(): Unit = runBlocking {
        val chat = UnifiedChat(testRurikoPersona())
        val bodies = mutableListOf<JSONObject>()
        val data = "data:image/jpeg;base64,U1lOVEhFVElD"
        val imageEndpoint = SiwcResponses.dialogueEndpoint("synthetic-model", "", images = { listOf(data) }) { bytes ->
            bodies += JSONObject(bytes.toString(Charsets.UTF_8))
            "这是一张合成图片。"
        }
        assertTrue(chat.send(UnifiedConversationMode.Ordinary, "你能看看吗？", 1, false, false, null, imageEndpoint)
            is UnifiedChatResult.Rejected)
        assertTrue(bodies.isEmpty())
        val image = chat.send(UnifiedConversationMode.Ordinary, "你能看看吗？", 1, true, false, null, imageEndpoint)
            as UnifiedChatResult.Sent
        assertFalse(image.reply.diagnostics.inspectedSections.toString().contains(data))
        val contents = bodies.single().getJSONArray("input").getJSONObject(0).getJSONArray("content")
        assertEquals("input_image", contents.getJSONObject(1).getString("type"))
        assertEquals(data, contents.getJSONObject(1).getString("image_url"))
        assertFalse(bodies.single().getString("instructions").contains(data))

        val candidateEndpoint = SiwcResponses.dialogueEndpoint("synthetic-model", "") { bytes ->
            bodies += JSONObject(bytes.toString(Charsets.UTF_8))
            "只是候选的合成文字。"
        }
        assertTrue(chat.generateCandidate("聊一聊普通日常", candidateEndpoint) is UnifiedChatResult.Sent)
        assertEquals(2, bodies.size)
        val instructions = bodies.last().getString("instructions")
        assertTrue(instructions.contains("角色身份："))
        assertTrue(instructions.contains("另一种文字回复"))
        assertFalse(instructions.contains("明确选择了 1 张普通图片"))
    }
}
