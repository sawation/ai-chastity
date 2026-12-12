package com.roulete.chastity.bridge

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class BridgeSyncModeTest {
    @Test
    fun liveCadenceWaitsOfflineAndConsumesQueuedActionOnceAfterReconnectAndCooldown() {
        val timing = BridgeLiveTiming()
        assertFalse(timing.ready(online = false, elapsed = 0, coolingDown = false))
        timing.requestOnce()
        timing.requestOnce()
        assertEquals(5_000L, timing.waitMillis(online = false, elapsed = 0, coolingDown = false))
        assertFalse(timing.ready(online = true, elapsed = 10_000, coolingDown = true))
        assertTrue(timing.ready(online = true, elapsed = 15_000, coolingDown = false))
        assertTrue(timing.begin(15_000))
        timing.due = 45_000
        assertFalse(timing.ready(online = true, elapsed = 15_001, coolingDown = false))
        timing.requestOnce()
        assertFalse(timing.ready(online = true, elapsed = 17_999, coolingDown = false))
        assertTrue(timing.ready(online = true, elapsed = 18_000, coolingDown = false))
        assertTrue(timing.begin(18_000))
        assertFalse(timing.ready(online = false, elapsed = 22_000, coolingDown = false))
        assertTrue(timing.ready(online = true, elapsed = 22_001, coolingDown = false))
        assertFalse(timing.begin(22_001))
    }

    @Test
    fun cadenceHonorsSelectedIntervalIdleLowBatteryPowerSaverAndFailureBackoff() {
        val live = BridgeSyncSettings(BridgeMode.Live, 3, idleSeconds = 60, lowBattery = 15, slowSeconds = 180)
        assertEquals(3L, live.delaySeconds(59, 16, false, 0))
        assertEquals(180L, live.delaySeconds(60, 80, false, 0))
        assertEquals(180L, live.delaySeconds(0, 15, false, 0))
        assertEquals(180L, live.delaySeconds(0, null, true, 0))
        assertEquals(120L, live.delaySeconds(0, 80, false, 3))
        assertEquals(3L, live.copy(adaptive = false).delaySeconds(300, 1, true, 0))
        assertEquals(600L, BridgeSyncSettings(BridgeMode.Balanced, 600, slowSeconds = 60).delaySeconds(300, 1, true, 0))
        assertEquals(30, BridgeMode.Live.defaultSeconds)
        assertThrows(IllegalArgumentException::class.java) { BridgeSyncSettings(BridgeMode.Saving, 60) }
    }

    @Test
    fun retryAfterSupportsHttpDateAndDeltaWithConservativeFallback() {
        val time = Instant.parse("2026-01-01T00:00:00Z")
        assertEquals(time.plusSeconds(137), bridgeRetryAfter("137", time))
        assertEquals(time.plusSeconds(135), bridgeRetryAfter("Thu, 1 Jan 2026 00:02:15 GMT", time))
        for (bad in listOf(null, "nonsense", "0", "-1", "Wed, 31 Dec 2025 23:59:00 GMT")) {
            assertEquals(time.plusSeconds(60), bridgeRetryAfter(bad, time))
        }
    }
}
