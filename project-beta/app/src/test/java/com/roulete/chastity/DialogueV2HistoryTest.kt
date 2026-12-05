package com.roulete.chastity

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DialogueV2HistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val defaults = DialogueV2Options()

    @Test
    fun restoresDialogueAndAllCandidatesThenAllowsOfflineVersionSelection() = runBlocking {
        val root = folder.newFolder()
        val history = history(root, "test-model")
        val session = DialogueV2Session(historyStore = history)
        var calls = 0
        val endpoint = DialogueTextEndpoint {
            calls++
            "合成回复 $calls。"
        }
        assertTrue(session.submit("沿河有什么好看的？", defaults, endpoint))
        assertTrue(session.regenerateLatest(defaults, endpoint))
        assertTrue(session.regenerateLatest(defaults, endpoint))
        assertFalse(session.regenerateLatest(defaults, endpoint))
        assertTrue(session.chooseVersion(0, 1))
        assertTrue(session.submit("我先去走一会儿。", defaults, endpoint))
        assertEquals(4, calls)

        val reopened = DialogueV2Session(historyStore = history(root, "test-model"))
        assertFalse(reopened.state.value.historyReady)
        reopened.loadHistory()
        val turns = reopened.state.value.turns
        assertEquals(listOf("沿河有什么好看的？", "我先去走一会儿。"), turns.map { it.user })
        assertEquals(listOf("合成回复 1。", "合成回复 2。", "合成回复 3。"), turns.first().versions)
        assertEquals(1, turns.first().selectedVersion)
        assertTrue(reopened.chooseVersion(0, 2))
        assertEquals(4, calls)

        val onceMore = DialogueV2Session(historyStore = history(root, "test-model"))
        onceMore.loadHistory()
        assertEquals("合成回复 3。", onceMore.state.value.turns.first().reply)
        val prompts = mutableListOf<String>()
        val next = DialogueTextEndpoint { prompt ->
            prompts.add(prompt)
            "又见面啦。"
        }
        assertTrue(onceMore.submit("继续聊吧。", defaults, next))
        assertFalse(prompts.single().contains("沿河有什么好看的"))
        assertFalse(prompts.single().contains("合成回复"))
        assertTrue(onceMore.submit("那后来呢？", DialogueV2Options(useRecentContext = true), next))
        assertTrue(prompts.last().contains("我先去走一会儿"))
        assertFalse(prompts.last().contains("合成回复 1"))
    }

    @Test
    fun modelScopesCannotShareHistoryAndClearingOneKeepsOtherLocalData() = runBlocking {
        val root = folder.newFolder()
        val v1 = File(root, "v1-sentinel").apply { writeText("synthetic unrelated data") }
        val first = DialogueV2Session(historyStore = history(root, "model/A"))
        val second = DialogueV2Session(historyStore = history(root, "model-B"))
        val marker = "PRIVATE_MODEL_A_SYNTHETIC"
        assertTrue(first.submit("今天散步看见云。", defaults, DialogueTextEndpoint { marker }))
        assertTrue(second.submit(
            "换个话题聊热茶。", DialogueV2Options(useRecentContext = true), DialogueTextEndpoint { prompt ->
                assertFalse(prompt.contains(marker))
                assertFalse(prompt.contains("今天散步看见云"))
                "一杯茶挺暖和。"
            },
        ))
        assertNull(DialogueV2History.forAccount(root, "grok", "model/A", "synthetic-account-a"))
        assertNull(DialogueV2History.forAccount(root, "gemini", "model/A", "synthetic-account-a"))
        assertTrue(first.clearHistory())
        assertTrue(history(root, "model/A").load().turns.isEmpty())
        assertEquals("一杯茶挺暖和。", history(root, "model-B").load().turns.single().reply)
        assertEquals("synthetic unrelated data", v1.readText())
        assertFalse(root.listFiles().orEmpty().any { it.readText().contains(marker) })
    }

    @Test
    fun differentSyntheticAccountsOnTheSameModelNeverOpenOrSendEachOthersTurns() = runBlocking {
        val root = folder.newFolder()
        val model = "same-model"
        val first = DialogueV2Session(historyStore = history(root, model, "synthetic-account-a"))
        val second = DialogueV2Session(historyStore = history(root, model, "synthetic-account-b"))
        assertTrue(first.submit("今天散步看见云。", defaults, DialogueTextEndpoint { "PRIVATE_ACCOUNT_A" }))
        second.loadHistory()
        assertEquals(emptyList<DialogueV2Turn>(), second.state.value.turns)
        var calls = 0
        val share = DialogueV2Options(useRecentContext = true)
        assertTrue(second.submit("换个话题喝茶。", share, DialogueTextEndpoint { prompt ->
            calls++
            assertFalse(prompt.contains("PRIVATE_ACCOUNT_A"))
            assertFalse(prompt.contains("今天散步看见云"))
            "PRIVATE_ACCOUNT_B"
        }))
        assertEquals(1, calls)
        assertEquals("PRIVATE_ACCOUNT_A", history(root, model, "synthetic-account-a").load().turns.single().reply)
        assertEquals("PRIVATE_ACCOUNT_B", history(root, model, "synthetic-account-b").load().turns.single().reply)
        assertFalse(root.listFiles().orEmpty().any { file ->
            file.name.contains("synthetic-account") || file.readText().contains("synthetic-account")
        })
    }

    @Test
    fun unverifiedAccountDoesNotReadLegacyArchiveOrRestoreAnEarlierPage() = runBlocking {
        val root = folder.newFolder()
        val model = "legacy-model"
        val first = DialogueV2Session(historyStore = history(root, model))
        assertTrue(first.submit("昨晚看了电影。", defaults, DialogueTextEndpoint { "PRIVATE_LEGACY" }))
        val legacy = File(root, dialogueFingerprint("chatgpt\u0000$model") + ".json")
        assertTrue(root.listFiles()!!.single().renameTo(legacy))
        val snapshot = legacy.readText()
        assertTrue(history(root, model).load().turns.isEmpty())

        fun openPage(): DialogueV2Session {
            val store = DialogueV2History.forAccount(root, "chatgpt", model, trustedAccountId = null)
            assertNull(store)
            return DialogueV2Session(historyStore = store)
        }
        val page = openPage()
        assertTrue(page.submit("聊聊下雨吧。", DialogueV2Options(useRecentContext = true), DialogueTextEndpoint {
            assertFalse(it.contains("PRIVATE_LEGACY"))
            "PAGE_ONLY"
        }))
        val reopened = openPage()
        reopened.loadHistory()
        assertTrue(reopened.state.value.turns.isEmpty())
        assertTrue(page.clearHistory())
        assertTrue(page.state.value.turns.isEmpty())
        assertEquals(snapshot, legacy.readText())
        assertEquals(listOf(legacy), root.listFiles()!!.toList())
    }

    @Test
    fun clearingPreventsAnInFlightRequestFromPuttingOldTextBack() = runBlocking {
        val root = folder.newFolder()
        val session = DialogueV2Session(historyStore = history(root, "one"))
        val entered = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<String>()
        var calls = 0
        val sending = async {
            session.submit("普通的一句话", defaults, DialogueTextEndpoint {
                calls++
                entered.complete(Unit)
                reply.await()
            })
        }
        entered.await()
        val other = DialogueV2Session(historyStore = history(root, "one"))
        assertTrue(other.clearHistory())
        reply.complete("这条回复在清理前已开始。")
        assertFalse(sending.await())
        assertEquals(1, calls)
        assertTrue(history(root, "one").load().turns.isEmpty())
        assertTrue(session.state.value.turns.isEmpty())
    }

    @Test
    fun unreadableHistoryNeedsAnExplicitClearBeforeGeneration() = runBlocking {
        val root = folder.newFolder()
        val store = history(root, "retry")
        val seeded = DialogueV2Session(historyStore = store)
        assertTrue(seeded.submit("早上好", defaults, DialogueTextEndpoint { "一切都好。" }))
        val file = root.listFiles()!!.single()
        file.writeText("synthetic bad file")
        val reopened = DialogueV2Session(historyStore = store)
        var calls = 0
        val endpoint = DialogueTextEndpoint { calls++; "下次慢慢聊。" }
        reopened.loadHistory()
        assertFalse(reopened.state.value.historyReady)
        assertFalse(reopened.submit("继续聊", defaults, endpoint))
        assertEquals(0, calls)
        assertEquals("synthetic bad file", file.readText())
        assertTrue(reopened.clearHistory())
        assertTrue(reopened.submit("继续聊", defaults, endpoint))
        assertEquals(1, calls)
    }

    @Test
    fun onlyLatestThirtyRoundsAreSaved() = runBlocking {
        val root = folder.newFolder()
        val session = DialogueV2Session(historyStore = history(root, "bounded"))
        repeat(DialogueV2HistoryLimit + 2) { index ->
            assertTrue(session.submit("天气闲聊 $index", defaults, DialogueTextEndpoint { "第 $index 轮。"}))
        }
        val stored = history(root, "bounded").load().turns
        assertEquals(DialogueV2HistoryLimit, stored.size)
        assertEquals("天气闲聊 2", stored.first().user)
    }

    private fun history(root: File, model: String, account: String = "synthetic-account-a"): DialogueV2History =
        checkNotNull(DialogueV2History.forAccount(root, "chatgpt", model, account))
}
