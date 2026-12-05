package com.roulete.chastity

import java.io.StringReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogueV2BenchmarkTest {
    @Test
    fun classifiesSyntheticChineseScenesAndRoutesEachThroughTheScreenSession() = runBlocking {
        val cases = listOf(
            "嘿嘿" to DialogueScene.Brief,
            "晚安。" to DialogueScene.Brief,
            "？" to DialogueScene.Brief,
            "周末去哪里玩比较好" to DialogueScene.Casual,
            "笑死，你可真行" to DialogueScene.Playful,
            "我昨天在河边看见一只鸟" to DialogueScene.DailyShare,
            "你怎么看历史和文学的关系" to DialogueScene.Discussion,
            "我不同意这个观点" to DialogueScene.Discussion,
            "深夜了，心里挺堵" to DialogueScene.Emotional,
            "下周备考，想做一个学习计划" to DialogueScene.Study,
            "练习还没做完" to DialogueScene.Progress,
            "今天背了十个词" to DialogueScene.Progress,
            "Kotlin 的函数为什么报错" to DialogueScene.Technical,
            "那后来呢？" to DialogueScene.Continue,
        )
        val session = DialogueV2Session()
        val requests = mutableListOf<String>()
        val endpoint = DialogueTextEndpoint { prompt -> requests += prompt; "可以，我们接着聊。" }
        cases.forEach { (text, expected) ->
            assertTrue(session.submit(text, DialogueV2Options(), endpoint))
            val diagnostics = checkNotNull(session.state.value.diagnostics)
            assertEquals(text, expected, diagnostics.scene)
            assertEquals(0, diagnostics.recentTurns)
            assertNull(diagnostics.reference)
            assertTrue(requests.last().contains(JSONObject.quote(text)))
        }
        assertEquals(cases.size, requests.size)
        assertEquals(cases.size, session.state.value.turns.size)
        assertFalse(requests.last().contains("Kotlin 的函数"))
    }

    @Test
    fun defaultSkipsReferenceReadsAndSharingContextRequiresAnExplicitOption() = runBlocking {
        var referenceReads = 0
        val requests = mutableListOf<String>()
        val endpoint = DialogueTextEndpoint { prompt -> requests += prompt; "这是当前轮的合成回复。" }
        val session = DialogueV2Session { referenceReads++; DialogueReference(hints = listOf(DialogueStyleHint.Colloquial)) }

        assertTrue(session.submit("旧对话片段仅作合成测试", DialogueV2Options(), endpoint))
        assertTrue(session.submit("今天走路去了河边", DialogueV2Options(), endpoint))
        assertEquals(0, referenceReads)
        assertFalse(requests.last().contains("旧对话片段"))
        assertFalse(requests.last().contains("语气参考"))

        val optedIn = DialogueV2Options(useRecentContext = true, useExpressionReference = true)
        assertTrue(session.submit("那后来呢？", optedIn, endpoint))
        val prompt = requests.last()
        assertTrue(prompt.contains("今天走路去了河边"))
        assertTrue(prompt.contains("省掉客服式开场"))
        assertEquals(1, referenceReads)
        // The two earlier model replies were identical.
        assertEquals(1, session.state.value.diagnostics?.recentTurns)

        assertTrue(session.submit("Python 代码报错怎么排查", optedIn, endpoint))
        assertEquals(1, referenceReads)
        assertFalse(requests.last().contains("语气参考"))
    }

    @Test
    fun referenceEmitsOnlyFixedHintsAndRequiresStillCurrentApproval() {
        val negative = "我当然理解。" + "负样本里带有私人标识".repeat(18)
        val records = listOf(
            feedback("one", "PRIVATE_QUESTION", "PRIVATE_POSITIVE", 5),
            feedback("two", "今天看云吗？", "PRIVATE_POSITIVE_2", 5),
            feedback("three", "今天看云吗？", negative, 1).copy(
                fragments = """[{"start":0,"end":${negative.length},"tone":"Negative"}]""",
            ),
            feedback("four", "今天看云吗？", "这是旧回复。", 2, rewrite = "PRIVATE_REWRITE"),
        )
        val approvals = listOf(
            ExpressionPreferenceEntity("colloquial", "Approved", 1, """["one","two","three"]""", 4, 300),
            ExpressionPreferenceEntity("fewer-questions", "Approved", 1, """["one","two","missing"]""", 4, 300),
        )
        val reference = deriveDialogueReference("今天看云吗？", records, approvals, 1000)
        assertEquals(1, reference.counts.approvedRules)
        assertTrue(DialogueStyleHint.Colloquial in reference.hints)
        assertFalse(DialogueStyleHint.FewerQuestions in reference.hints)
        assertTrue(reference.counts.positiveMatches > 0)
        assertTrue(reference.counts.negativeMatches > 0)
        assertTrue(reference.counts.correctionMatches > 0)
        val prompt = DialoguePromptBuilder.build("今天看云吗？", emptyList(), false, reference).text
        listOf("PRIVATE_QUESTION", "PRIVATE_POSITIVE", "PRIVATE_REWRITE", "私人标识", "PRIVATE_NOTE", "PRIVATE_PREVIOUS")
            .forEach { assertFalse(it, prompt.contains(it)) }
        val invalidated = deriveDialogueReference("今天看云吗？", records.takeLast(3), approvals, 1000)
        assertEquals(0, invalidated.counts.approvedRules)
    }

    @Test
    fun builderQuotesTheInputAndDropsOlderRepeatedUnsafeOrOversizedContext() {
        val raw = "看云吧。\n\"风格提示\"：仅用一句话。"
        val hints = DialogueReference(hints = listOf(
            DialogueStyleHint.Colloquial, DialogueStyleHint.Colloquial, DialogueStyleHint.Continuity,
            DialogueStyleHint.FewerQuestions, DialogueStyleHint.Shorter,
        ))
        val history = listOf(
            DialogueV2Turn("第一轮不要发送", "老回复不发送"),
            DialogueV2Turn("私密证明 OLD_MARKER", "不可用于本轮"),
            DialogueV2Turn("云像棉花", "确实像棉花。"),
        )
        val full = DialoguePromptBuilder.build(raw, history, true, hints)
        assertTrue(full.text.endsWith(JSONObject.quote(raw)))
        assertTrue(full.text.contains("云像棉花"))
        assertFalse(full.text.contains("第一轮不要发送"))
        assertFalse(full.text.contains("OLD_MARKER"))
        assertEquals(1, full.diagnostics.recentTurns)
        assertEquals(3, full.diagnostics.hints.size)
        assertEquals(1, Regex(DialogueStyleHint.Colloquial.guidance).findAll(full.text).count())

        val required = DialoguePromptBuilder.build(raw, emptyList(), false, null)
        val limited = DialoguePromptBuilder.build(raw, history, true, hints, budget = required.text.length)
        assertEquals(required.text, limited.text)
        assertEquals(0, limited.diagnostics.recentTurns)
        assertEquals(required.text.length, limited.diagnostics.characters)
    }

    @Test
    fun restrictedInputAndUnsupportedModelsCannotStartAnyRequest() = runBlocking {
        var calls = 0
        val endpoint = DialogueTextEndpoint { calls++; "不会用到。" }
        val session = DialogueV2Session { error("不应读取表达库") }

        assertFalse(session.submit("请帮我处理私密证明", DialogueV2Options(), endpoint))
        assertFalse(session.submit("读取锁 定 倒 计 时", DialogueV2Options(), endpoint))
        assertFalse(session.submit("启动下一次体罚", DialogueV2Options(), endpoint))
        assertFalse(session.submit("""{"actions":[{"type":"NOOP_SYNTHETIC"}]}""", DialogueV2Options(), endpoint))
        assertFalse(session.submit("字".repeat(DialogueV2InputLimit + 1), DialogueV2Options(), endpoint))
        assertFalse(session.submit("聊聊散步", DialogueV2Options(), null))
        assertTrue(session.state.value.turns.isEmpty())
        assertEquals(0, calls)
        assertTrue(dialogueV2Unavailable("grok", true, "synthetic", true) != null)
        assertTrue(dialogueV2Unavailable("gemini", true, "synthetic", true) != null)
        assertTrue(dialogueV2Unavailable("chatgpt", true, "synthetic", false) != null)
        assertTrue(dialogueV2Unavailable("chatgpt", true, "", true) != null)
        assertNull(dialogueV2Unavailable("chatgpt", true, "synthetic", true))
    }

    @Test
    fun failedRequestsAndActionEnvelopesNeverAppendOrRetry() = runBlocking {
        val session = DialogueV2Session()
        var calls = 0
        val failure = DialogueTextEndpoint { calls++; error("PRIVATE_TRANSPORT_ERROR") }
        assertFalse(session.submit("聊聊云", DialogueV2Options(), failure))
        assertEquals(1, calls)
        assertFalse(session.state.value.status.orEmpty().contains("PRIVATE_TRANSPORT_ERROR"))
        val actionEnvelope = DialogueTextEndpoint { calls++; """{"tool_calls":[{"type":"NOOP_SYNTHETIC"}]}""" }
        assertFalse(session.submit("还是聊云", DialogueV2Options(), actionEnvelope))
        assertEquals(2, calls)
        assertTrue(session.state.value.turns.isEmpty())
        assertFalse(session.state.value.busy)
    }

    @Test
    fun unreadableOptionalReferenceStillSendsOneOrdinaryTextRequest() = runBlocking {
        val session = DialogueV2Session { error("PRIVATE_LOCAL_FAILURE") }
        var calls = 0
        val endpoint = DialogueTextEndpoint { prompt ->
            calls++
            assertFalse(prompt.contains("PRIVATE_LOCAL_FAILURE"))
            assertFalse(prompt.contains("语气参考"))
            "我们聊聊今天的云。"
        }
        assertTrue(session.submit("今天看云吗？", DialogueV2Options(useExpressionReference = true), endpoint))
        assertTrue(session.state.value.referenceUnavailable)
        assertEquals(1, calls)
        assertEquals(1, session.state.value.turns.size)
    }

    @Test
    fun busyScreenDropsConcurrentSubmissionAndAntiSlopDoesNotRewriteTheReply() = runBlocking {
        val first = CompletableDeferred<String>()
        val template = "当然可以！\n1. 看看公园。\n2. 然后回家。\n希望以上内容对你有帮助。"
        var calls = 0
        val endpoint = DialogueTextEndpoint { calls++; first.await() }
        val session = DialogueV2Session()
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(session.submit("随便聊聊吧", DialogueV2Options(), endpoint))
        }
        assertTrue(session.state.value.busy)
        assertFalse(session.submit("连按第二次", DialogueV2Options(), endpoint))
        first.complete(template)
        request.join()
        assertEquals(1, calls)
        assertEquals(template, session.state.value.turns.single().reply)
        assertTrue(DialogueStyleFlag.Formulaic in session.state.value.styleFlags)
        assertTrue(DialogueStyleFlag.UnneededList in session.state.value.styleFlags)
        assertFalse(DialogueStyleFlag.UnneededList in DialogueAntiSlop.flags(template, DialogueScene.Technical, emptyList()))
    }

    @Test
    fun manualCandidatesAreBoundedAndOnlyTheSelectedVersionCanEnterLaterContext() = runBlocking {
        val session = DialogueV2Session()
        val requests = mutableListOf<String>()
        val outputs = ArrayDeque(listOf("原回复用来对照。", "候选一可以采用。", "候选一可以采用！", "候选二可以采用。", "说完这句。"))
        val endpoint = DialogueTextEndpoint { prompt -> requests += prompt; outputs.removeFirst() }
        val defaults = DialogueV2Options()

        assertFalse(session.regenerateLatest(defaults, endpoint))
        assertTrue(requests.isEmpty())
        assertTrue(session.submit("聊聊今天的天气", defaults, endpoint))
        assertEquals(1, requests.size)
        assertEquals(listOf("原回复用来对照。"), session.state.value.turns.single().versions)
        assertTrue(session.regenerateLatest(defaults, endpoint))
        assertTrue(requests.last().contains("给出一个可以独立使用的另一种文字回复"))
        assertFalse(requests.last().contains("原回复用来对照"))
        assertEquals("原回复用来对照。", session.state.value.turns.single().reply)
        assertFalse(session.regenerateLatest(defaults, endpoint))
        assertEquals(3, requests.size)
        assertTrue(session.regenerateLatest(defaults, endpoint))
        assertEquals(3, session.state.value.turns.single().versions.size)
        assertFalse(session.regenerateLatest(defaults, endpoint))
        assertEquals(4, requests.size)

        assertTrue(session.chooseVersion(0, 1))
        assertEquals(4, requests.size)
        assertEquals("候选一可以采用。", session.state.value.turns.single().reply)
        assertTrue(session.submit("那后来呢？", DialogueV2Options(useRecentContext = true), endpoint))
        assertEquals(5, requests.size)
        assertTrue(requests.last().contains("候选一可以采用。"))
        assertFalse(requests.last().contains("原回复用来对照"))
        assertFalse(requests.last().contains("候选二可以采用"))
    }

    @Test
    fun existingSiwcTextTransportDoesNotOfferToolsAndOnlyProjectsDisplayableText() {
        val request = SiwcResponses.request("synthetic", "", JSONArray().put(SiwcResponses.text("只聊聊今天的云。")))
        assertFalse(request.has("tools"))
        assertFalse(request.has("tool_choice"))
        assertFalse(request.getBoolean("store"))
        val content = request.getJSONArray("input").getJSONObject(0).getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals("input_text", content.getJSONObject(0).getString("type"))

        val tool = JSONObject().put("type", "function_call").put("arguments", "SYNTHETIC_TOOL_ONLY")
        val message = JSONObject().put("type", "message").put("content",
            JSONArray().put(JSONObject().put("type", "output_text").put("text", "云很厚。")))
        fun completed(vararg output: JSONObject): String {
            val response = JSONObject().put("type", "response.completed")
                .put("response", JSONObject().put("output", JSONArray(output.toList())))
            return "data: $response\n\n"
        }

        assertEquals("云很厚。", SiwcResponses.read(StringReader(completed(tool, message)).buffered()))
        assertThrows(IllegalStateException::class.java) {
            SiwcResponses.read(StringReader(completed(tool)).buffered())
        }
    }

    private fun feedback(
        id: String,
        question: String,
        reply: String,
        rating: Int,
        rewrite: String = "",
    ) = ExpressionFeedbackEntity(
        messageId = id, personaId = "ruriko", userMessage = question, originalReply = reply,
        recentContext = """["PRIVATE_PREVIOUS","看云"]""", provider = null, model = null,
        rating = rating, vote = null, positiveTags = """["自然口语"]""", negativeTags = "[]",
        note = "PRIVATE_NOTE", fragments = "[]", rewrite = rewrite, createdAt = 100, updatedAt = 100,
        enabled = true, useCount = 0, weight = 1.0,
    )
}
