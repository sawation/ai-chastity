package com.roulete.chastity

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray

class DialogueV2AuditTest {
    private val query = "今天散步的时候看云吗？"

    @Test
    fun onlyIncludedReferenceHintsHaveAnAuditSourceAndImportsStayRedacted() {
        val ids = listOf("PRIVATE_IMPORTED_ID_A", "PRIVATE_IMPORTED_ID_B", "PRIVATE_IMPORTED_ID_C")
        val records = ids.mapIndexed { index, id -> feedback(id, "合成短回复 $index") }
        val rule = approval(ids)
        val reference = deriveDialogueReference(query, records, listOf(rule), 1000)
        val built = DialoguePromptBuilder.build(query, emptyList(), false, reference)
        val audit = built.diagnostics
        assertEquals(2, audit.referenceUses.size)
        assertEquals(DialogueReferenceSource.Rule(DialogueApprovedRule.Colloquial, 4), audit.referenceUses.first().source)
        val sample = audit.referenceUses.last().source as DialogueReferenceSource.Sample
        assertEquals(dialogueFingerprint("expression:${ids.first()}").take(12), sample.localCode)
        assertTrue(audit.reference!!.relatedRecords > 0)
        assertFalse(audit.toString().contains("PRIVATE"))
        assertFalse(built.text.contains("PRIVATE"))
        assertFalse(built.text.contains(sample.localCode))
        assertEquals(built.text.length, audit.characters)
        assertEquals(estimateDialogueTokens(built.text), audit.estimatedTokens)
        assertEquals(4, estimateDialogueTokens("abcde你好"))

        val fixed = DialoguePromptBuilder.build(query, emptyList(), false, null).text.length
        val trimmed = DialoguePromptBuilder.build(query, emptyList(), false, reference, budget = fixed)
        assertTrue(trimmed.diagnostics.reference!!.relatedRecords > 0)
        assertTrue(trimmed.diagnostics.referenceUses.isEmpty())
        val growth = DialogueRoleGuidance(growth = listOf(DialogueStyleHint.Colloquial))
        val withGrowth = DialoguePromptBuilder.build(query, emptyList(), false, reference, role = growth)
        assertFalse(withGrowth.diagnostics.referenceUses.any { it.source is DialogueReferenceSource.Rule })
    }

    @Test
    fun removedSamplesAndRevokedApprovalsAreRecomputedForTheNextRequest() = runBlocking {
        val ids = listOf("alpha", "beta", "gamma")
        val records = ids.mapIndexed { index, id -> feedback(id, "不同的短句 $index") }
        val approval = approval(ids)
        var active = records
        var decisions = listOf(approval)
        var calls = 0
        val session = DialogueV2Session { text -> deriveDialogueReference(text, active, decisions, 1000) }
        val endpoint = DialogueTextEndpoint { calls++; "聊会儿天气吧 $calls。" }
        val options = DialogueV2Options(useExpressionReference = true)
        assertTrue(session.submit(query, options, endpoint))
        val first = session.state.value.diagnostics!!.referenceUses
        assertTrue(first.any { it.source is DialogueReferenceSource.Rule })
        val usedSample = first.first { it.source is DialogueReferenceSource.Sample }

        active = records.drop(1)
        assertTrue(session.submit(query, options, endpoint))
        val afterDelete = session.state.value.diagnostics!!.referenceUses
        assertFalse(afterDelete.any { it.source is DialogueReferenceSource.Rule })
        assertNotEquals(usedSample, afterDelete.single())

        active = records
        decisions = listOf(approval.copy(status = ExpressionPreferenceStatus.Pending.name))
        assertTrue(session.submit(query, options, endpoint))
        assertFalse(session.state.value.diagnostics!!.referenceUses.any { it.source is DialogueReferenceSource.Rule })
        assertEquals(3, calls)
    }

    @Test
    fun editedPreferenceSceneOnlyAppliesWithinThatSceneAndKeepsTheReviewedEvidence() {
        val ids = listOf("alpha", "beta", "gamma")
        val records = ids.map { feedback(it, "普通的合成例句。") }
        val original = approval(ids)
        val edited = original.withDialogueScene(DialogueScene.DailyShare, 150)
        assertEquals(original.reviewedSourceIds(), edited.reviewedSourceIds())
        assertEquals(5, edited.revision)
        assertEquals(150L, edited.updatedAt)
        assertEquals(edited, edited.withDialogueScene(DialogueScene.DailyShare, 200))

        fun usedRule(input: String, decision: ExpressionPreferenceEntity): Boolean {
            val reference = deriveDialogueReference(input, records, listOf(decision), 1000)
            val prompt = DialoguePromptBuilder.build(input, emptyList(), false, reference)
            return prompt.diagnostics.referenceUses.any { it.source is DialogueReferenceSource.Rule }
        }
        assertTrue(usedRule(query, edited))
        assertFalse(usedRule("随便聊聊铁观音吧。", edited))
        assertTrue(usedRule("随便聊聊铁观音吧。", edited.withDialogueScene(null, 250)))
        assertFalse(usedRule("SQL 索引原理是什么？", original))
        assertFalse(usedRule(query, edited.copy(dialogueScene = "UNKNOWN_FROM_STORAGE")))
        assertTrue(runCatching { edited.withDialogueScene(DialogueScene.Technical, 300) }.isFailure)
    }

    @Test
    fun technicalAnswersKeepTheirContentAndNearRepeatsAreOnlyFlaggedLocally() = runBlocking {
        val requests = mutableListOf<String>()
        val text = "河边的草地又冒出了一点新绿，路过的人顺手拍下了晚霞，远处还有桥洞的倒影。"
        val nearRepeat = "河边的草地又冒出了一点新绿，路过的人顺手拍下了朝霞，远处还有桥洞的倒影。"
        val technicalReply = "先验证事务原子性，再区分数据库快照与并发读取条件。".repeat(30)
        val responses = ArrayDeque(listOf(text, nearRepeat, technicalReply))
        val session = DialogueV2Session()
        val endpoint = DialogueTextEndpoint { prompt ->
            requests.add(prompt)
            responses.removeFirst()
        }
        assertTrue(session.submit("聊聊河边的草地吧。", DialogueV2Options(), endpoint))
        assertTrue(session.submit("那后来呢？", DialogueV2Options(), endpoint))
        assertTrue(DialogueStyleFlag.RepeatedReply in session.state.value.styleFlags)
        assertEquals(nearRepeat, session.state.value.turns.last().reply)
        assertTrue(session.submit("SQL 事务的并发读取原理是什么？", DialogueV2Options(), endpoint))
        assertEquals(DialogueScene.Technical, session.state.value.diagnostics?.scene)
        assertTrue(requests.last().contains("问题复杂时可以列步骤"))
        assertFalse(requests.last().contains("河边的草地"))
        assertEquals(technicalReply, session.state.value.turns.last().reply)
        assertEquals(3, requests.size)
    }

    private fun approval(ids: List<String>) = ExpressionPreferenceEntity(
        "colloquial", ExpressionPreferenceStatus.Approved.name, 4, JSONArray(ids).toString(), ids.size, 100,
    )

    private fun feedback(id: String, text: String) = ExpressionFeedbackEntity(
        messageId = id, personaId = "ruriko", userMessage = query, originalReply = text,
        recentContext = """["PRIVATE_CONTEXT","散步看云"]""", provider = null, model = null,
        rating = 5, vote = null, positiveTags = """["自然口语"]""", negativeTags = "[]",
        note = "PRIVATE_NOTE", fragments = "[]", rewrite = "", createdAt = 100, updatedAt = 100,
        enabled = true, useCount = 0, weight = 1.0,
    )
}
