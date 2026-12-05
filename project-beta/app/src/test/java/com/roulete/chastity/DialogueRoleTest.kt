package com.roulete.chastity

import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.abs

class DialogueRoleTest {
    @get:Rule val folder = TemporaryFolder()

    private fun at(time: String): Long = Instant.parse(time).toEpochMilli()

    @Test
    fun eightMoodDimensionsHaveSingleTurnLimitsAndIndependentlyDecay() {
        val time = at("2026-06-01T08:00:00Z")
        val baseline = DialogueMood(updatedAt = time)
        val oneTurn = baseline.afterTurn(DialogueScene.Playful, time)
        assertEquals(8, oneTurn.values.size)
        assertEquals(baseline[DialogueMoodDimension.Playfulness] + 9, oneTurn[DialogueMoodDimension.Playfulness], 0.0)
        DialogueMoodDimension.entries.forEach { axis ->
            val shift = oneTurn[axis] - baseline[axis]
            assertTrue(abs(shift) <= 9.0)
            val halfLife = (axis.halfLifeMinutes * 60_000).toLong()
            assertEquals(axis.baseline + shift / 2, oneTurn.at(time + halfLife)[axis], 0.00001)
            assertEquals(axis.baseline, oneTurn.at(time + 30 * 86_400_000L)[axis], 0.001)
        }
        val manyTurns = (1..200).fold(oneTurn) { mood, _ -> mood.afterTurn(DialogueScene.Playful, time) }
        assertTrue(manyTurns.values.all { it in 0.0..100.0 })
        assertEquals(oneTurn, oneTurn.at(time - 60_000))
    }

    @Test
    fun v2SendUsesPersistedGuidanceAndOnlySuccessfulUserTurnsChangeMood() = runBlocking {
        val dir = folder.newFolder()
        val file = File(dir, "v2-role.json")
        val v1Sentinel = File(dir, "unrelated-v1-state").apply { writeText("synthetic unrelated local state") }
        var time = at("2026-06-01T08:00:00Z")
        val role = DialogueRoleSession(DialogueRoleRepository(file), now = { time })
        val session = DialogueV2Session(role)
        val prompts = mutableListOf<String>()
        val endpoint = DialogueTextEndpoint { prompt ->
            prompts += prompt
            "这是一条合成测试回复，编号 ${prompts.size}。"
        }
        assertTrue(role.confirmGrowth(setOf(DialogueStyleHint.Colloquial)))
        assertTrue(session.submit("笑死，这个梗也太好玩了 PRIVATE_SYNTHETIC_TEXT", DialogueV2Options(), endpoint))
        assertTrue(session.submit("笑死，你可真行", DialogueV2Options(), endpoint))
        assertEquals(2, prompts.size)
        val savedMood = DialogueRoleRepository(file).read().mood
        assertNotEquals(DialogueMood().values, savedMood.values)
        assertFalse(file.readText().contains("PRIVATE_SYNTHETIC_TEXT"))
        assertEquals("synthetic unrelated local state", v1Sentinel.readText())

        time += 5_000
        val reopened = DialogueRoleSession(DialogueRoleRepository(file), now = { time })
        reopened.load()
        assertEquals(savedMood, reopened.state.value.local?.mood)
        val restarted = DialogueV2Session(reopened)
        assertTrue(restarted.submit("笑死，接这个梗", DialogueV2Options(), endpoint))
        assertEquals(3, prompts.size)
        val diagnostics = checkNotNull(restarted.state.value.diagnostics)
        assertEquals(DialogueRoleTone.Light, diagnostics.roleTone)
        assertEquals(listOf(DialogueStyleHint.Colloquial), diagnostics.growthHints)
        assertEquals(0, diagnostics.recentTurns)
        assertFalse(prompts.last().contains("PRIVATE_SYNTHETIC_TEXT"))
        assertFalse(prompts.last().contains("愉悦度"))
        assertTrue(diagnostics.characters <= diagnostics.characterLimit)

        val afterSuccess = DialogueRoleRepository(file).read().mood
        assertTrue(restarted.regenerateLatest(DialogueV2Options(), endpoint))
        assertTrue(restarted.chooseVersion(0, 1))
        assertEquals(4, prompts.size)
        assertFalse(restarted.submit("普通闲聊", DialogueV2Options(), DialogueTextEndpoint { error("simulated offline") }))
        assertEquals(afterSuccess, DialogueRoleRepository(file).read().mood)

        assertTrue(reopened.setMoodEnabled(false))
        assertTrue(restarted.submit("笑死，继续接梗", DialogueV2Options(), endpoint))
        assertNull(restarted.state.value.diagnostics?.roleTone)
        assertEquals(afterSuccess, DialogueRoleRepository(file).read().mood)
    }

    @Test
    fun growthFreezeSurvivesRestartAndRestoreCreatesANewVersion() = runBlocking {
        val file = File(folder.newFolder(), "v2-role.json")
        val time = at("2026-06-01T09:00:00Z")
        val original = DialogueRoleSession(DialogueRoleRepository(file), now = { time })
        val first = setOf(DialogueStyleHint.Shorter, DialogueStyleHint.Continuity)
        val second = setOf(DialogueStyleHint.Colloquial)
        assertTrue(original.confirmGrowth(first))
        assertTrue(original.confirmGrowth(second))
        assertTrue(original.setFrozen(true))
        assertFalse(original.confirmGrowth(setOf(DialogueStyleHint.FewerQuestions)))

        val reopened = DialogueRoleSession(DialogueRoleRepository(file), now = { time })
        reopened.load()
        assertTrue(reopened.state.value.local!!.growth.frozen)
        assertEquals(second.toList(), reopened.state.value.local!!.growth.current.hints)
        assertFalse(reopened.restoreGrowth(1))
        assertEquals(2L, DialogueRoleRepository(file).read().growth.current.id)
        assertTrue(reopened.setFrozen(false))
        assertTrue(reopened.restoreGrowth(1))
        val versions = DialogueRoleRepository(file).read().growth.versions
        assertEquals(listOf(0L, 1L, 2L, 3L), versions.map { it.id })
        assertEquals(1L, versions.last().restoredFrom)
        assertEquals(versions[1].hints, versions.last().hints)
        val ordinary = DialoguePromptBuilder.build("聊聊今天的天气", emptyList(), false, null)
        val usingGrowth = DialoguePromptBuilder.build(
            "聊聊今天的天气", emptyList(), false, null, role = reopened.guidance(DialogueScene.Casual),
        )
        assertEquals(ordinary.text.substringBefore("场景："), usingGrowth.text.substringBefore("场景："))
        assertTrue(usingGrowth.diagnostics.growthHints.isNotEmpty())
        assertTrue(reopened.guidance(DialogueScene.Technical).growth.isEmpty())
        assertEquals(versions[0], DialogueGrowthVersion())
    }

    @Test
    fun proactiveReminderIsOfflineOptInAndRespectsForegroundQuietAndRestartCooldown() = runBlocking {
        val file = File(folder.newFolder(), "v2-role.json")
        val utc = ZoneId.of("UTC")
        var time = at("2026-06-01T21:45:00Z")
        val role = DialogueRoleSession(DialogueRoleRepository(file), now = { time }, zone = { utc })
        role.load()
        time = at("2026-06-01T21:50:00Z")
        role.tick(foreground = true, conversationIdle = true)
        assertNull(role.state.value.notice)
        assertFalse(file.exists())

        val evening = DialogueReminderSettings(
            enabled = true, topic = DialogueReminderTopic.Japanese, scheduledMinute = 22 * 60,
        )
        assertTrue(role.configureReminder(evening))
        time = at("2026-06-01T22:03:00Z")
        role.tick(foreground = true, conversationIdle = true)
        assertNull(role.state.value.notice)
        assertNull(DialogueRoleRepository(file).read().lastReminder)
        assertTrue(evening.isQuiet(23 * 60))
        assertTrue(evening.isQuiet(60))
        assertFalse(evening.isQuiet(8 * 60))
        assertTrue(evening.copy(quietStart = 0, quietEnd = 0).isQuiet(8 * 60))

        time = at("2026-06-02T17:55:00Z")
        assertTrue(role.configureReminder(evening.copy(scheduledMinute = 18 * 60)))
        time = at("2026-06-02T18:01:00Z")
        role.tick(foreground = false, conversationIdle = true)
        role.tick(foreground = true, conversationIdle = false)
        assertNull(role.state.value.notice)
        role.tick(foreground = true, conversationIdle = true)
        assertEquals(DialogueReminderTopic.Japanese, role.state.value.notice)
        assertEquals(time, DialogueRoleRepository(file).read().lastReminder?.timestamp)
        role.dismissReminder()

        val reopened = DialogueRoleSession(DialogueRoleRepository(file), now = { time }, zone = { utc })
        reopened.load()
        time = at("2026-06-02T18:06:00Z")
        reopened.tick(foreground = true, conversationIdle = true)
        assertNull(reopened.state.value.notice)
        time = at("2026-06-03T18:00:00Z")
        reopened.tick(foreground = true, conversationIdle = true)
        assertNull(reopened.state.value.notice)
        time = at("2026-06-03T18:31:00Z")
        reopened.tick(foreground = true, conversationIdle = true)
        assertNull(reopened.state.value.notice)
        time = at("2026-06-04T18:00:00Z")
        reopened.noteActivity()
        reopened.tick(foreground = true, conversationIdle = true)
        assertNull(reopened.state.value.notice)
        time += ProactiveIdleMillis
        reopened.tick(foreground = true, conversationIdle = true)
        assertEquals(DialogueReminderTopic.Japanese, reopened.state.value.notice)
        assertTrue(reopened.configureReminder(evening.copy(enabled = false)))
        assertNull(reopened.state.value.notice)
    }

    @Test
    fun corruptLocalSettingsDoNotEnableRemindersOrBlockAnExplicitTextRequest() = runBlocking {
        val file = File(folder.newFolder(), "v2-role.json").apply { writeText("synthetic unreadable file") }
        val role = DialogueRoleSession(DialogueRoleRepository(file))
        role.load()
        role.tick(foreground = true, conversationIdle = true)
        assertNull(role.state.value.notice)
        assertNull(role.state.value.local)
        val session = DialogueV2Session(role)
        var calls = 0
        val endpoint = DialogueTextEndpoint { text ->
            calls++
            assertFalse(text.contains("synthetic unreadable"))
            "我们随便聊聊。"
        }
        assertTrue(session.submit("说说今天的天气吧", DialogueV2Options(), endpoint))
        assertEquals(1, calls)
        assertEquals("synthetic unreadable file", file.readText())
        assertTrue(role.state.value.error != null)
    }
}
