package com.roulete.chastity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ChatPointsTest {
    private val day = LocalDate.of(2026, 12, 5)

    @Test
    fun recordsOnlyTheAppliedAmountAndReason() {
        val state = AppState(betaTokens = 10).applyChatPoints(Int.MAX_VALUE, "完成晨练", day.millis())
        assertEquals(15, state.betaTokens)
        assertEquals(ChatPointsPerDay - 5, state.chatPointsRemaining(day.millis()))
        val entry = state.history.single()
        assertEquals(5, entry.pointsDelta)
        assertEquals(ChatPointsHistoryKind, entry.kind)
        assertTrue(entry.detail.contains("完成晨练"))
    }

    @Test
    fun bonusesAndDeductionsUseTheSameDailyLimit() {
        val now = day.millis()
        var state = AppState(betaTokens = 20)
        for (delta in listOf(5, -5, 5, -4)) {
            state = state.applyChatPoints(delta, "本轮表现", now)
        }
        assertEquals(1, state.chatPointsRemaining(now))
        state = state.applyChatPoints(-5, "违背已约定的规则", now)
        assertEquals(20, state.betaTokens)
        assertEquals(-1, state.history.first().pointsDelta)
        assertSame(state, state.applyChatPoints(1, "预算已用完", now))
        assertSame(state, state.applyChatPoints(-1, "预算已用完", now))
    }

    @Test
    fun deductionsStopAtZeroAndOnlyUseWhatWasCharged() {
        val now = day.millis()
        val state = AppState(betaTokens = 2).applyChatPoints(Int.MIN_VALUE, "行为记录", now)
        assertEquals(0, state.betaTokens)
        assertEquals(-2, state.history.single().pointsDelta)
        assertEquals(ChatPointsPerDay - 2, state.chatPointsRemaining(now))
        assertSame(state, state.applyChatPoints(-2, "余额用完", now))
        assertSame(state, state.applyChatPoints(2, "  ", now))
    }

    @Test
    fun onlyANewerLocalDayResetsTheBudget() {
        val state = AppState(betaTokens = 10, chatPointsBudgetDay = day.toString(), chatPointsBudgetUsed = ChatPointsPerDay)
        assertSame(state, state.applyChatPoints(4, "记录", day.minusDays(1).millis()))
        val next = day.plusDays(1)
        val updated = state.applyChatPoints(4, "记录", next.millis())
        assertEquals(14, updated.betaTokens)
        assertEquals(next.toString(), updated.chatPointsBudgetDay)
        assertEquals(ChatPointsPerDay - 4, updated.chatPointsRemaining(next.millis()))
    }

    private fun LocalDate.millis(): Long = atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
}
