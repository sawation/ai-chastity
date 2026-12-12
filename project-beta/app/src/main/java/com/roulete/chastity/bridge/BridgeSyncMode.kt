package com.roulete.chastity.bridge

import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal enum class BridgeMode(val label: String, val intervals: List<Int>, val defaultSeconds: Int) {
    Manual("手动", listOf(0), 0),
    Live("实时", listOf(3, 5, 10, 15, 30), 30),
    Balanced("均衡", listOf(60, 180, 300, 600), 300),
    Saving("省电", listOf(900, 1800, 3600, 7200), 900);

    val usesService get() = this == Live || this == Balanced
}

internal data class BridgeSyncSettings(
    val mode: BridgeMode = BridgeMode.Manual,
    val seconds: Int = mode.defaultSeconds,
    val adaptive: Boolean = true,
    val idleSeconds: Int = 180,
    val lowBattery: Int = 25,
    val slowSeconds: Int = 600,
) {
    init {
        require(seconds in mode.intervals)
        require(idleSeconds in listOf(60, 180, 300))
        require(lowBattery in listOf(15, 25, 35))
        require(slowSeconds in listOf(60, 180, 600, 1800))
    }

    fun delaySeconds(idleFor: Long, batteryPercent: Int?, powerSaver: Boolean, failures: Int): Long {
        val slowed = adaptive && (idleFor >= idleSeconds || powerSaver || (batteryPercent != null && batteryPercent <= lowBattery))
        val cadence = if (slowed) maxOf(slowSeconds, seconds) else seconds
        val backoff = if (failures == 0) 0L else (30L shl (failures - 1).coerceIn(0, 4))
        return maxOf(cadence.toLong(), backoff)
    }
}

internal data class BridgeScheduledJob(val lease: UUID, val minutes: Long)

/** A fresh permit on resume keeps a late response from an earlier page visit invalid. */
internal class BridgePageVisibility(resumed: Boolean) {
    private val permit = AtomicReference(if (resumed) Any() else null)

    fun current(): Any? = permit.get()
    fun isResumed(): Boolean = current() != null
    fun allows(session: Any): Boolean = current() === session
    fun resume() { permit.compareAndSet(null, Any()) }
    fun pause() { permit.set(null) }
}

internal fun bridgePagePollDelay(failures: Int): Long = (8_000L shl failures.coerceIn(0, 4)).coerceAtMost(90_000)

internal class BridgeLiveTiming {
    private var wasOnline = false
    private var requested = false
    private var reconnected = false
    private var lastAttempt = -3_000L
    var due = 0L

    fun requestOnce() { requested = true }

    fun ready(online: Boolean, elapsed: Long, coolingDown: Boolean): Boolean {
        if (online && !wasOnline) reconnected = true
        wasOnline = online
        return online && !coolingDown && elapsed >= lastAttempt + 3_000 &&
            (requested || reconnected || elapsed >= due)
    }

    fun begin(elapsed: Long): Boolean {
        lastAttempt = elapsed
        reconnected = false
        return requested.also { requested = false }
    }

    fun waitMillis(online: Boolean, elapsed: Long, coolingDown: Boolean): Long {
        if (!online || coolingDown) return 5_000
        val next = maxOf(lastAttempt + 3_000, if (requested || reconnected) elapsed else due)
        return (next - elapsed).coerceIn(50, 5_000)
    }
}

internal data class BridgeTraffic(val requests: Long = 0, val bodyBytes: Long = 0)

internal class BridgeTrafficMeter {
    private var totals = BridgeTraffic()

    @Synchronized fun countCall(bodyBytes: Long) {
        totals = BridgeTraffic(totals.requests + 1, totals.bodyBytes + bodyBytes)
    }

    @Synchronized fun countResponse(bodyBytes: Long) {
        totals = totals.copy(bodyBytes = totals.bodyBytes + bodyBytes)
    }

    @Synchronized fun drain(): BridgeTraffic = totals.also { totals = BridgeTraffic() }
}

internal data class BridgeSyncStats(
    val attempts: Long,
    val successes: Long,
    val meanMillis: Long,
    val httpCalls: Long,
    val bodyBytes: Long,
    val errors: Map<BridgeIssue, Long>,
)

internal fun bridgeRetryAfter(value: String?, now: Instant): Instant {
    val normalized = value?.trim()
    val seconds = normalized?.toLongOrNull()?.takeIf { it >= 0 }
    val parsed = if (seconds != null) runCatching { now.plusSeconds(seconds) }.getOrElse { Instant.MAX }
    else runCatching { ZonedDateTime.parse(normalized.orEmpty(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
    return parsed?.takeIf { it.isAfter(now) } ?: now.plusSeconds(60)
}
