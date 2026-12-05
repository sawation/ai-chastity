package com.roulete.chastity

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

internal const val ChatPointsPerReply = 5
internal const val ChatPointsPerDay = 20
internal const val ChatPointsHistoryKind = "chat_points"

private fun chatPointsDay(now: Long): String =
    Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()

internal fun AppState.chatPointsRemaining(now: Long): Int {
    val day = chatPointsDay(now)
    return if (day > chatPointsBudgetDay) ChatPointsPerDay
    else ChatPointsPerDay - chatPointsBudgetUsed.coerceIn(0, ChatPointsPerDay)
}

internal fun AppState.applyChatPoints(requested: Int, reason: String, now: Long): AppState {
    if (requested == 0 || reason.isBlank()) return this
    val remaining = minOf(ChatPointsPerReply, chatPointsRemaining(now))
    val applied = requested.coerceIn(-remaining, remaining).let { delta ->
        if (delta < 0) maxOf(delta, -betaTokens.coerceAtLeast(0))
        else minOf(delta.toLong(), Int.MAX_VALUE.toLong() - betaTokens).toInt()
    }
    if (applied == 0) return this
    val day = chatPointsDay(now)
    val title = if (applied > 0) "聊天奖励" else "聊天扣分"
    val entry = HistoryEntry(
        title = title,
        detail = "$title ${abs(applied)} Beta 点。理由：${reason.trim().take(120)}",
        minutesDelta = 0,
        kind = ChatPointsHistoryKind,
        timestampMillis = now,
        pointsDelta = applied,
    )
    return copy(
        betaTokens = betaTokens + applied,
        chatPointsBudgetDay = maxOf(day, chatPointsBudgetDay),
        chatPointsBudgetUsed = ChatPointsPerDay - chatPointsRemaining(now) + abs(applied),
        history = listOf(entry) + history,
    )
}
