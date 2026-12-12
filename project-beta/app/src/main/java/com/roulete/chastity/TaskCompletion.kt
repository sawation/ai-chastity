package com.roulete.chastity

import com.roulete.chastity.bridge.isBridgeDraft
import java.time.LocalDate
import java.time.ZoneId

internal fun AppState.toggleTask(
    task: DailyTask,
    checked: Boolean,
    today: String = LocalDate.now(ZoneId.systemDefault()).toString(),
    now: () -> Long = System::currentTimeMillis,
): AppState {
    if (task.isBridgeDraft || task.bridgeArchived || task.completed == checked) return this
    val canClaimReward = checked &&
        task.rewardClaimedDay != today &&
        (task.bridgeSchedule != "once" || task.rewardClaimedDay == null) &&
        task.validationStatus == MissionValidationStatus.Validated &&
        task.rewardTokens > 0
    val earned = if (canClaimReward) task.rewardTokens else 0
    val updatedTasks = tasks.map {
        if (it.id == task.id) {
            it.copy(
                completed = checked,
                rewardClaimedDay = if (canClaimReward) today else it.rewardClaimedDay,
            )
        } else {
            it
        }
    }
    val entry = if (canClaimReward) {
        HistoryEntry(
            title = "任务完成",
            detail = "${task.title} 得到 $earned Beta 点。",
            minutesDelta = 0,
            kind = "task",
            timestampMillis = now(),
        )
    } else {
        null
    }
    return copy(
        tasks = updatedTasks,
        betaTokens = betaTokens + earned,
        history = entry?.let { listOf(it) + history } ?: history,
    )
}
