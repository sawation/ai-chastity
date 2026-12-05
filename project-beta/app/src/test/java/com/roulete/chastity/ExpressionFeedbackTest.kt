package com.roulete.chastity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpressionFeedbackTest {
    private val reply = "那就带一把伞。以下是我的完整分析。"
    private val firstSentence = "那就带一把伞。"

    @Test
    fun explicitApprovalAllowsAWholeReplyButALowRatingBlocksIt() {
        assertEquals(listOf(reply), ExpressionFeedback(rating = 5).samples(reply).positive)
        assertEquals(emptyList<String>(), ExpressionFeedback(rating = 1, vote = ExpressionTone.Positive).samples(reply).positive)
        assertEquals(listOf(reply), ExpressionFeedback(rating = 1).samples(reply).negative)
        val lowRatingWithFullSelection = ExpressionFeedback(
            rating = 1,
            fragments = listOf(ExpressionFragment(0, reply.length, ExpressionTone.Positive)),
        )
        assertTrue(lowRatingWithFullSelection.samples(reply).positive.isEmpty())
        val partitionedReply = ExpressionFeedback(rating = 2)
            .withFragment(ExpressionFragment(0, firstSentence.length, ExpressionTone.Positive), reply)
            .withFragment(ExpressionFragment(firstSentence.length, reply.length, ExpressionTone.Positive), reply)
        assertTrue(partitionedReply.samples(reply).positive.isEmpty())
    }

    @Test
    fun mixedFeedbackUsesOnlyTheExplicitlyRatedFragments() {
        val feedback = ExpressionFeedback(rating = 2, positiveTags = setOf("自然口语"), negativeTags = setOf("过度分析"))
            .withFragment(ExpressionFragment(0, firstSentence.length, ExpressionTone.Positive), reply)
            .withFragment(ExpressionFragment(firstSentence.length, reply.length, ExpressionTone.Negative), reply)
        val samples = feedback.samples(reply)
        assertEquals(listOf(firstSentence), samples.positive)
        assertEquals(listOf("以下是我的完整分析。"), samples.negative)
    }

    @Test
    fun aNoteIsDataAndARewriteIsOnlyTheCorrectedSideOfAPair() {
        val note = ExpressionFeedback(note = "前半句听起来自然。")
        assertTrue(note.hasFeedback())
        assertTrue(note.samples(reply).positive.isEmpty())
        assertTrue(note.samples(reply).negative.isEmpty())
        val samples = ExpressionFeedback(rating = 5, rewrite = " 伞带了吗？ ", note = note.note).samples(reply)
        assertEquals(ExpressionCorrection(reply, "伞带了吗？"), samples.correction)
        assertTrue(samples.positive.isEmpty())
    }

    @Test
    fun invalidOrOverlappingRangesAndUnrecognizedTagsAreRejected() {
        val withFirst = ExpressionFeedback().withFragment(
            ExpressionFragment(0, firstSentence.length, ExpressionTone.Positive), reply,
        )
        assertThrows(IllegalStateException::class.java) {
            withFirst.withFragment(ExpressionFragment(1, reply.length, ExpressionTone.Negative), reply)
        }
        assertThrows(IllegalStateException::class.java) {
            ExpressionFeedback().withFragment(ExpressionFragment(1, 2, ExpressionTone.Positive), "🧋")
        }
        assertThrows(IllegalStateException::class.java) {
            ExpressionFeedback(negativeTags = setOf("自然口语")).validatedFor(reply)
        }
        assertThrows(IllegalStateException::class.java) {
            ExpressionFeedback(rating = 6).validatedFor(reply)
        }
    }

    @Test
    fun legacyAndNewTextTurnsStayRateableWithoutLookingAtTheCurrentModel() {
        val user = ChatLine(role = "user", text = "外面下雨了吗？", at = 10)
        val modelReply = ChatLine(
            role = "assistant", text = reply, at = 10,
            expressionProvider = "chatgpt", expressionModel = "synthetic-model",
        )
        val saved = modelReply.toChatEntity().toChatLine()
        val turn = expressionTurnAt(listOf(user, saved), 1)
        assertEquals(ExpressionTurn(saved.id, user.text, reply, "chatgpt", "synthetic-model"), turn)
        val legacy = modelReply.copy(expressionProvider = null, expressionModel = null)
        assertEquals(ExpressionTurn(legacy.id, user.text, reply, null, null), expressionTurnAt(listOf(user, legacy), 1))
        assertNull(expressionTurnAt(listOf(user.copy(text = "（发了 1 张照片）"), modelReply), 1))
        assertNull(expressionTurnAt(listOf(user.copy(text = "天空好亮\n（附了 2 张照片）"), modelReply), 1))
        assertNull(expressionTurnAt(listOf(user, modelReply.copy(imagePath = "synthetic-image")), 1))
        assertNull(expressionTurnAt(listOf(user, modelReply.copy(role = "event")), 1))
        assertNull(expressionTurnAt(listOf(user, modelReply.copy(at = 11)), 1))
        assertFalse(ExpressionFeedback(includePreviousTurn = true).hasFeedback())
    }
}
