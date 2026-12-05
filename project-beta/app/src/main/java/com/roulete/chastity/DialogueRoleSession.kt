package com.roulete.chastity

import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class DialogueRoleUiState(
    val local: DialogueLocalRole? = null,
    val notice: DialogueReminderTopic? = null,
    val error: String? = null,
)

internal class DialogueRoleSession(
    private val repository: DialogueRoleRepository,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val mutex = Mutex()
    private val data = MutableStateFlow(DialogueRoleUiState())
    val state = data.asStateFlow()
    @Volatile private var lastActivity = now()

    fun noteActivity() {
        lastActivity = maxOf(lastActivity, now())
        dismissReminder()
    }

    fun dismissReminder() {
        data.update { it.copy(notice = null) }
    }

    suspend fun load() {
        access { repository.read() }
    }

    suspend fun guidance(scene: DialogueScene): DialogueRoleGuidance =
        access { repository.read() }?.guidance(scene, now()) ?: DialogueRoleGuidance()

    suspend fun recordCompletedTurn(scene: DialogueScene) {
        access {
            repository.update { role ->
                if (role.moodEnabled) role.copy(mood = role.mood.afterTurn(scene, now())) else role
            }
        }
    }

    suspend fun setMoodEnabled(enabled: Boolean): Boolean =
        edit { it.copy(moodEnabled = enabled) }

    suspend fun setFrozen(frozen: Boolean): Boolean =
        edit { it.copy(growth = it.growth.copy(frozen = frozen)) }

    suspend fun confirmGrowth(hints: Set<DialogueStyleHint>): Boolean =
        edit { it.copy(growth = it.growth.confirm(hints, now())) }

    suspend fun restoreGrowth(id: Long): Boolean =
        edit { it.copy(growth = it.growth.restore(id, now())) }

    suspend fun configureReminder(settings: DialogueReminderSettings): Boolean =
        edit { it.copy(reminder = settings) }

    suspend fun tick(foreground: Boolean, conversationIdle: Boolean) {
        if (!foreground || !conversationIdle) return
        val cached = data.value.local ?: return
        val observedActivity = lastActivity
        if (cached.offeredReminder(now(), zone(), observedActivity) == null) return
        var offered: DialogueReminderTopic? = null
        val updated = access {
            repository.update { role ->
                val delivery = role.offeredReminder(now(), zone(), lastActivity)
                if (delivery == null) {
                    role
                } else {
                    offered = role.reminder.topic
                    role.copy(lastReminder = delivery)
                }
            }
        }
        if (updated != null && lastActivity == observedActivity) {
            offered?.let { topic -> data.update { it.copy(notice = topic) } }
        }
    }

    private suspend fun edit(change: (DialogueLocalRole) -> DialogueLocalRole): Boolean {
        noteActivity()
        return access { repository.update(change) } != null
    }

    private suspend fun access(readOrWrite: () -> DialogueLocalRole): DialogueLocalRole? = mutex.withLock {
        try {
            val local = withContext(Dispatchers.IO) { readOrWrite() }
            data.update { it.copy(local = local, error = null) }
            local
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            data.update { it.copy(error = "本地角色设置暂时无法读取或保存。", notice = null) }
            null
        }
    }
}
