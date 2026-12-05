package com.roulete.chastity

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpressionLibraryTest {
    @Test
    fun backupRoundTripsCustomLabelsAndKeepsSampleKinds() {
        val record = record(
            "a", rating = 2, positiveTags = """["语速像聊天"]""",
            fragments = """[{"start":0,"end":4,"tone":"Positive"},{"start":4,"end":8,"tone":"Negative"}]""",
            rewrite = "带件薄外套吧。",
        )
        val customLabel = ExpressionLabelEntity(ExpressionTone.Positive.name, "语速像聊天")
        val exported = ExpressionBackup(listOf(record), listOf(customLabel))
        val imported = ExpressionBackup.decode(exported.encode().inputStream())
        assertEquals(exported.labels, imported.labels)
        val importedRecord = imported.records.single()
        assertEquals(record.copy(fragments = importedRecord.fragments), importedRecord)
        assertEquals(record.feedback(), importedRecord.feedback())
        val entry = ExpressionLibraryRecord(importedRecord)
        assertTrue(entry.matches("语速", ExpressionSampleKind.Positive))
        assertTrue(entry.matches("外套", ExpressionSampleKind.Correction))
        assertEquals(listOf("先看看云"), entry.samples.positive)
        assertEquals(listOf("。接着聊"), entry.samples.negative)
        assertEquals("带件薄外套吧。", entry.samples.correction?.rewrite)
    }

    @Test
    fun backupRejectsInvalidFieldsDuplicatesAndTrailingContent() {
        val encoded = ExpressionBackup(listOf(record("a")), emptyList()).encode().decodeToString()
        assertThrows(IllegalStateException::class.java) {
            val duplicate = JSONObject(encoded)
            duplicate.getJSONArray("feedback").put(duplicate.getJSONArray("feedback").getJSONObject(0))
            ExpressionBackup.decode(duplicate.toString().byteInputStream())
        }
        assertThrows(IllegalStateException::class.java) {
            val invalid = JSONObject(encoded)
            invalid.getJSONArray("feedback").getJSONObject(0).put("rating", "5")
            ExpressionBackup.decode(invalid.toString().byteInputStream())
        }
        assertThrows(IllegalStateException::class.java) {
            ExpressionBackup.decode((encoded + "{}").byteInputStream())
        }
        assertThrows(IllegalStateException::class.java) {
            ExpressionBackup.decode(ByteArray(ExpressionBackupByteLimit + 1).inputStream())
        }
        assertFalse(isCustomExpressionLabel("自然口语"))
        assertFalse(isCustomExpressionLabel("跨行\n标签"))
    }

    @Test
    fun retrievalRanksByWeightAndKeepsNegativeAndCorrectedCasesSeparate() {
        val records = listOf(
            record("lower", weight = 0.5),
            record("higher", weight = 2.0),
            record("negative", rating = 1, reply = "先做一番分析。"),
            record("correction", rating = 2, reply = "我会完整解释天气。", rewrite = "云多，带把伞。"),
            record("disabled", enabled = false, weight = 3.0),
            record("different", question = "这杯热茶如何"),
            record("zero", weight = 0.0),
            record("other-persona").copy(personaId = "example"),
        ).map { ExpressionLibraryRecord(it) }
        val result = retrieveExpressions(records, "今天看云", now = 1000L)
        assertEquals(5, result.eligibleRecords)
        assertEquals(4, result.matchedRecords)
        assertEquals(listOf("higher"), result.results.filter { it.kind == ExpressionSampleKind.Positive }.map { it.messageId })
        assertTrue(result.results.any { it.kind == ExpressionSampleKind.Negative && it.messageId == "negative" })
        assertEquals("云多，带把伞。", result.results.single { it.kind == ExpressionSampleKind.Correction }.text)
        assertFalse(result.results.any { it.kind == ExpressionSampleKind.Positive && it.messageId in setOf("negative", "correction") })
        val negativeOnly = records.filter { it.entity.messageId == "negative" }
        assertEquals(ExpressionSampleKind.Negative,
            retrieveExpressions(negativeOnly, "今天看云", now = 1000L, limit = 1).results.single().kind)
        assertTrue(retrieveExpressions(records, "天", now = 1000L).results.isEmpty())
        assertTrue(retrieveExpressions(records, "今天看云", now = 1000L, characterBudget = 1).results.isEmpty())
    }

    @Test
    fun preferenceProposalsNeedThreeIndependentEnabledSourcesWithCuratedTags() {
        val label = """["自然口语","示例自定义标签"]"""
        val a = record("a", positiveTags = label)
        val b = record("b", positiveTags = label)
        val c = record("c", positiveTags = label)
        val disabled = record("d", positiveTags = label, enabled = false)
        val zero = record("e", positiveTags = label, weight = 0.0)
        val otherTag = record("f", positiveTags = """["示例自定义标签"]""")
        assertTrue(expressionPreferenceProposals(listOf(a, a, b, disabled, zero, otherTag)).isEmpty())
        val proposal = expressionPreferenceProposals(listOf(a, a, b, c, disabled, zero, otherTag)).single()
        assertEquals("colloquial", proposal.spec.id)
        assertEquals(listOf("a", "b", "c"), proposal.sourceIds)
        assertEquals(75, proposal.supportPercent)
    }

    private fun record(
        id: String,
        question: String = "今天看云吗？",
        reply: String = "先看看云。接着聊风。",
        rating: Int = 5,
        positiveTags: String = "[]",
        fragments: String = "[]",
        rewrite: String = "",
        weight: Double = 1.0,
        enabled: Boolean = true,
    ) = ExpressionFeedbackEntity(
        messageId = id, personaId = "ruriko", userMessage = question, originalReply = reply,
        recentContext = "[]", provider = null, model = null, rating = rating, vote = null,
        positiveTags = positiveTags, negativeTags = "[]", note = "", fragments = fragments, rewrite = rewrite,
        createdAt = 100, updatedAt = 100, enabled = enabled, useCount = 0, weight = weight,
    )
}
