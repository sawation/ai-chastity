package com.roulete.chastity

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.pow

private const val MinuteMillis = 60_000L
private const val ReminderCooldownMillis = 24 * 60 * MinuteMillis
internal const val ProactiveIdleMillis = 90_000L
internal const val GrowthHintLimit = 3
internal const val GrowthVersionLimit = 24

internal enum class DialogueMoodDimension(val label: String, val baseline: Double, val halfLifeMinutes: Double) {
    Pleasure("愉悦度", 52.0, 65.0),
    Interest("兴趣", 53.0, 85.0),
    Irritation("烦躁度", 18.0, 20.0),
    Energy("精力", 56.0, 150.0),
    Playfulness("调侃倾向", 43.0, 45.0),
    Seriousness("认真程度", 51.0, 55.0),
    Familiarity("熟悉度", 34.0, 1440.0),
    Engagement("话题投入", 49.0, 75.0),
}

internal data class DialogueMood(
    val updatedAt: Long = 0,
    val values: List<Double> = DialogueMoodDimension.entries.map { it.baseline },
) {
    init {
        require(updatedAt >= 0L)
        require(values.size == DialogueMoodDimension.entries.size && values.all { it in 0.0..100.0 })
    }

    operator fun get(axis: DialogueMoodDimension): Double = values[axis.ordinal]

    fun at(now: Long): DialogueMood {
        if (now <= updatedAt) return this
        val elapsedMinutes = (now - updatedAt).toDouble() / MinuteMillis
        return DialogueMood(now, DialogueMoodDimension.entries.map { axis ->
            axis.baseline + (this[axis] - axis.baseline) * 0.5.pow(elapsedMinutes / axis.halfLifeMinutes)
        })
    }

    fun afterTurn(scene: DialogueScene, now: Long): DialogueMood {
        val current = at(now)
        // A successful user-led turn can move any axis by at most 9 points.
        val shift = when (scene) {
            DialogueScene.Brief -> intArrayOf(2, 0, -2, -1, 0, 0, 1, 0)
            DialogueScene.Casual -> intArrayOf(3, 2, -2, 0, 2, -1, 2, 3)
            DialogueScene.Playful -> intArrayOf(7, 5, -3, 3, 9, -4, 3, 5)
            DialogueScene.DailyShare -> intArrayOf(4, 5, -2, 0, 1, 1, 3, 6)
            DialogueScene.Discussion -> intArrayOf(0, 7, 2, -3, -4, 8, 1, 7)
            DialogueScene.Emotional -> intArrayOf(-2, 3, -3, -3, -7, 7, 2, 5)
            DialogueScene.Study -> intArrayOf(1, 6, -2, -1, -3, 7, 1, 6)
            DialogueScene.Progress -> intArrayOf(4, 5, -2, 0, 1, 3, 2, 6)
            DialogueScene.Technical -> intArrayOf(0, 7, 0, -3, -4, 8, 1, 6)
            DialogueScene.Continue -> intArrayOf(2, 5, -2, -1, 1, 2, 2, 7)
        }
        return current.copy(values = current.values.mapIndexed { index, value ->
            (value + shift[index]).coerceIn(0.0, 100.0)
        })
    }
}

internal enum class DialogueRoleTone(val label: String, val guidance: String) {
    Warm("平和", "语气平和，回应当下，把决定留给对方。"),
    Brief("简洁", "语气平实，用短句保留必要信息。"),
    Light("轻松", "在语境合适时稍轻松，调侃保持分寸。"),
    Engaged("接话", "留意本次话题的具体细节，接着对方的话说。"),
    Considered("认真", "先把对方正在说的事听完整，再直接回应。"),
}

internal data class DialogueRoleGuidance(
    val tone: DialogueRoleTone? = null,
    val growth: List<DialogueStyleHint> = emptyList(),
)

internal data class DialogueGrowthVersion(
    val id: Long = 0,
    val hints: List<DialogueStyleHint> = emptyList(),
    val confirmedAt: Long = 0,
    val restoredFrom: Long? = null,
) {
    init {
        require(id >= 0L && confirmedAt >= 0L)
        require(hints.size <= GrowthHintLimit && hints.distinct() == hints)
        require(restoredFrom == null || restoredFrom in 0 until id)
    }
}

internal data class DialogueGrowth(
    val frozen: Boolean = false,
    val versions: List<DialogueGrowthVersion> = listOf(DialogueGrowthVersion()),
) {
    init {
        require(versions.isNotEmpty() && versions.size <= GrowthVersionLimit)
        require(versions.first() == DialogueGrowthVersion())
        require(versions.zipWithNext().all { (earlier, later) -> earlier.id < later.id })
    }

    val current: DialogueGrowthVersion get() = versions.last()

    fun confirm(hints: Set<DialogueStyleHint>, now: Long): DialogueGrowth {
        check(!frozen)
        val ordered = DialogueStyleHint.entries.filter { it in hints }
        require(ordered.size <= GrowthHintLimit)
        if (ordered == current.hints) return this
        return append(ordered, now)
    }

    fun restore(versionId: Long, now: Long): DialogueGrowth {
        check(!frozen)
        val previous = versions.firstOrNull { it.id == versionId } ?: error("找不到这个人格版本。")
        if (previous.id == current.id) return this
        return append(previous.hints, now, restoredFrom = previous.id)
    }

    private fun append(hints: List<DialogueStyleHint>, now: Long, restoredFrom: Long? = null): DialogueGrowth {
        val version = DialogueGrowthVersion(Math.addExact(current.id, 1), hints, now, restoredFrom)
        return copy(versions = listOf(versions.first()) + (versions.drop(1) + version).takeLast(GrowthVersionLimit - 1))
    }
}

internal enum class DialogueReminderTopic(val label: String, val wording: String) {
    General("日常闲聊", "如果你想聊，可以从今天的一件小事说起。"),
    Japanese("日语自习", "如果你今天想练日语，可以挑一个词造句。"),
}

internal data class DialogueReminderSettings(
    val enabled: Boolean = false,
    val topic: DialogueReminderTopic = DialogueReminderTopic.General,
    val scheduledMinute: Int = 18 * 60,
    val quietStart: Int = 22 * 60,
    val quietEnd: Int = 8 * 60,
) {
    init {
        require(listOf(scheduledMinute, quietStart, quietEnd).all { it in 0 until 24 * 60 })
    }

    fun isQuiet(minute: Int): Boolean = when {
        quietStart == quietEnd -> true
        quietStart < quietEnd -> minute in quietStart until quietEnd
        else -> minute >= quietStart || minute < quietEnd
    }
}

internal data class DialogueReminderDelivery(val timestamp: Long, val localDay: LocalDate) {
    init {
        require(timestamp >= 0L)
    }
}

internal data class DialogueLocalRole(
    val moodEnabled: Boolean = true,
    val mood: DialogueMood = DialogueMood(),
    val growth: DialogueGrowth = DialogueGrowth(),
    val reminder: DialogueReminderSettings = DialogueReminderSettings(),
    val lastReminder: DialogueReminderDelivery? = null,
) {
    fun guidance(scene: DialogueScene, now: Long): DialogueRoleGuidance {
        val simulated = mood.at(now)
        val tone = when {
            !moodEnabled || !scene.concise -> null
            scene == DialogueScene.Emotional || simulated[DialogueMoodDimension.Irritation] >= 37 -> DialogueRoleTone.Warm
            simulated[DialogueMoodDimension.Energy] <= 38 -> DialogueRoleTone.Brief
            simulated[DialogueMoodDimension.Seriousness] >= 64 -> DialogueRoleTone.Considered
            scene in setOf(DialogueScene.Casual, DialogueScene.Playful) &&
                simulated[DialogueMoodDimension.Playfulness] >= 50 &&
                simulated[DialogueMoodDimension.Pleasure] >= 55 &&
                simulated[DialogueMoodDimension.Familiarity] >= 37 -> DialogueRoleTone.Light
            simulated[DialogueMoodDimension.Engagement] >= 61 &&
                simulated[DialogueMoodDimension.Interest] >= 60 -> DialogueRoleTone.Engaged
            else -> null
        }
        val hints = if (scene.supportsExpressionReference) growth.current.hints else emptyList()
        return DialogueRoleGuidance(tone, hints)
    }

    fun offeredReminder(now: Long, zone: ZoneId, idleSince: Long): DialogueReminderDelivery? {
        if (!reminder.enabled || now < idleSince || now - idleSince < ProactiveIdleMillis) return null
        val local = Instant.ofEpochMilli(now).atZone(zone)
        val minute = local.hour * 60 + local.minute
        if (minute - reminder.scheduledMinute !in 0..29 || reminder.isQuiet(minute)) return null
        val day = local.toLocalDate()
        val previous = lastReminder
        if (previous != null && (day == previous.localDay || now < previous.timestamp ||
                now - previous.timestamp < ReminderCooldownMillis)) return null
        return DialogueReminderDelivery(now, day)
    }
}
