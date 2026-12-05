package com.roulete.chastity

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DialogueV2HistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val defaults = DialogueV2Options()
    private val selected = "合成对话档案"
    private val passphrase = "sample-field-birch-42"

    @Test
    fun restoresAllCandidatesAndSelectionOnlyAfterExplicitUnlock() = runBlocking {
        val root = folder.newFolder()
        val session = DialogueV2Session(historyStore = create(root))
        val prompts = mutableListOf<String>()
        var calls = 0
        val endpoint = DialogueTextEndpoint { prompt ->
            prompts.add(prompt)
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
        session.close()
        assertTrue(session.state.value.turns.isEmpty())

        val temporary = DialogueV2Session()
        temporary.loadHistory()
        assertTrue(temporary.state.value.turns.isEmpty())
        assertFalse(root.listFiles()!!.single().readBytes().toString(Charsets.UTF_8).contains("沿河"))

        val reopened = DialogueV2Session(historyStore = unlock(root))
        assertFalse(reopened.state.value.historyReady)
        reopened.loadHistory()
        val restored = reopened.state.value.turns.first()
        assertEquals(listOf("合成回复 1。", "合成回复 2。", "合成回复 3。"), restored.versions)
        assertEquals(1, restored.selectedVersion)
        assertTrue(reopened.chooseVersion(0, 2))
        assertEquals(4, calls)
        reopened.close()

        val onceMore = DialogueV2Session(historyStore = unlock(root))
        onceMore.loadHistory()
        assertEquals("合成回复 3。", onceMore.state.value.turns.first().reply)
        val tryToShare = DialogueV2Options(useRecentContext = true)
        assertTrue(onceMore.submit("继续聊吧。", tryToShare, endpoint))
        assertTrue(onceMore.regenerateLatest(tryToShare, endpoint))
        assertEquals(6, calls)
        prompts.takeLast(2).forEach { prompt ->
            assertTrue(prompt.contains("继续聊吧"))
            assertFalse(prompt.contains("沿河有什么好看的"))
            assertFalse(prompt.contains("我先去走一会儿"))
            assertFalse(prompt.contains("合成回复"))
            assertFalse(prompt.contains(selected))
            assertFalse(prompt.contains(passphrase))
        }
        assertEquals(0, onceMore.state.value.diagnostics?.recentTurns)
        onceMore.close()
    }

    @Test
    fun profileChoiceSeparatesArchivesEvenWhenThePassphrasesMatch() = runBlocking {
        val root = folder.newFolder()
        val nameA = "合成甲"
        val nameB = "合成乙"
        val first = DialogueV2Session(historyStore = create(root, nameA))
        val fileA = root.listFiles()!!.single()
        val second = DialogueV2Session(historyStore = create(root, nameB))
        val fileB = root.listFiles()!!.single { it != fileA }
        assertTrue(first.submit("今天天气好。", defaults, DialogueTextEndpoint { "SYNTHETIC_ACCOUNT_A" }))
        assertTrue(second.submit("聊热茶吧。", defaults, DialogueTextEndpoint {
            assertFalse(it.contains("SYNTHETIC_ACCOUNT_A"))
            "SYNTHETIC_ACCOUNT_B"
        }))
        first.close()
        second.close()
        unlock(root, nameA).use { assertEquals("SYNTHETIC_ACCOUNT_A", it.load().turns.single().reply) }
        unlock(root, nameB).use { assertEquals("SYNTHETIC_ACCOUNT_B", it.load().turns.single().reply) }
        assertThrows(Exception::class.java) { unlock(root, "其他档案") }

        // Copying an authenticated envelope to another chosen profile also fails with the correct passphrase.
        fileB.writeBytes(fileA.readBytes())
        assertThrows(Exception::class.java) { unlock(root, nameB) }
        unlock(root, nameA).use { assertEquals("SYNTHETIC_ACCOUNT_A", it.load().turns.single().reply) }
    }

    @Test
    fun wrongPassphraseAndCorruptionNeverExposeOrOverwriteTheArchive() = runBlocking {
        val root = folder.newFolder()
        val seeded = DialogueV2Session(historyStore = create(root))
        assertTrue(seeded.submit("早上好", defaults, DialogueTextEndpoint { "SYNTHETIC_EARLY" }))
        seeded.close()
        val file = root.listFiles()!!.single()
        val original = file.readBytes()
        val storedText = original.toString(Charsets.UTF_8)
        assertFalse(storedText.contains("早上好"))
        assertFalse(storedText.contains("SYNTHETIC_EARLY"))
        assertFalse(storedText.contains(passphrase))
        assertFalse(file.name.contains(selected))

        assertThrows(Exception::class.java) { unlock(root, password = "incorrect-passphrase") }
        assertThrows(Exception::class.java) { create(root) }
        assertArrayEquals(original, file.readBytes())
        val corrupted = original.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        file.writeBytes(corrupted)
        assertThrows(Exception::class.java) { unlock(root) }
        assertArrayEquals(corrupted, file.readBytes())
    }

    @Test
    fun clearingPreventsAnInFlightRequestFromPuttingOldTextBack() = runBlocking {
        val root = folder.newFolder()
        val session = DialogueV2Session(historyStore = create(root))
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
        val other = DialogueV2Session(historyStore = unlock(root))
        assertTrue(other.clearHistory())
        reply.complete("这条回复在清理前已开始。")
        assertFalse(sending.await())
        assertEquals(1, calls)
        unlock(root).use { assertTrue(it.load().turns.isEmpty()) }
        assertTrue(session.state.value.turns.isEmpty())
        session.close()
        other.close()
    }

    @Test
    fun closingErasesVisibleStateAndDiscardsAnUnfinishedReply() = runBlocking {
        val root = folder.newFolder()
        val archive = create(root)
        val session = DialogueV2Session(historyStore = archive)
        assertTrue(session.submit("这只是合成聊天。", defaults, DialogueTextEndpoint { "已经保存。" }))
        val entered = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<String>()
        val sending = async {
            session.submit("尚未完成。", defaults, DialogueTextEndpoint {
                entered.complete(Unit)
                reply.await()
            })
        }
        entered.await()
        session.close()
        assertEquals(DialogueV2State(), session.state.value)
        reply.complete("这句不能保存。")
        assertFalse(sending.await())
        assertThrows(IllegalStateException::class.java) { archive.load() }
        assertFalse(session.submit("再次发送", defaults, DialogueTextEndpoint { error("must not call") }))
        unlock(root).use { assertEquals("已经保存。", it.load().turns.single().reply) }
    }

    @Test
    fun deletionCannotBeReversedByAReplyOrAnotherArchiveHandle() = runBlocking {
        val root = folder.newFolder()
        val old = create(root)
        val oldSession = DialogueV2Session(historyStore = old)
        val entered = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<String>()
        val sending = async {
            oldSession.submit("合成记录", defaults, DialogueTextEndpoint {
                entered.complete(Unit)
                reply.await()
            })
        }
        entered.await()
        val deleting = DialogueV2Session(historyStore = unlock(root))
        assertTrue(deleting.deleteArchive())
        assertThrows(Exception::class.java) { unlock(root) }
        create(root).use { assertTrue(it.load().turns.isEmpty()) }
        reply.complete("已经撤销的旧回复。")
        assertFalse(sending.await())
        unlock(root).use { assertTrue(it.load().turns.isEmpty()) }
        oldSession.close()
    }

    @Test
    fun legacyFilesAndUnknownFormatsAreNeverOpenedOrMigrated() = runBlocking {
        val parent = folder.newFolder()
        val oldRoot = File(parent, "dialogue-v2-history").apply { mkdir() }
        val root = File(parent, "dialogue-v2-archives")
        val legacy = File(oldRoot, dialogueFingerprint("chatgpt\u0000synthetic-model") + ".json")
        val legacyText = """{"format":1,"turns":[{"user":"PRIVATE_LEGACY"}]}"""
        legacy.writeText(legacyText)
        val v1 = File(parent, "v1-sentinel").apply { writeText("synthetic unrelated data") }
        assertThrows(Exception::class.java) { unlock(root) }
        create(root).use { assertTrue(it.load().turns.isEmpty()) }
        assertEquals(legacyText, legacy.readText())
        assertEquals("synthetic unrelated data", v1.readText())
        val file = root.listFiles()!!.single()
        val unknown = file.readBytes().apply { this[7] = '2'.code.toByte() }
        file.writeBytes(unknown)
        assertThrows(Exception::class.java) { unlock(root) }
        assertArrayEquals(unknown, file.readBytes())
    }

    @Test
    fun onlyLatestThirtyRoundsAreSaved() = runBlocking {
        val root = folder.newFolder()
        val store = create(root)
        val session = DialogueV2Session(historyStore = store)
        repeat(DialogueV2HistoryLimit + 2) { index ->
            assertTrue(session.submit("天气闲聊 $index", defaults, DialogueTextEndpoint { "第 $index 轮。" }))
        }
        val stored = store.load().turns
        assertEquals(DialogueV2HistoryLimit, stored.size)
        assertEquals("天气闲聊 2", stored.first().user)
        session.close()
    }

    private fun create(root: File, name: String = selected): DialogueV2History =
        withPassword(passphrase) { DialogueV2History.create(root, name, it) }

    private fun unlock(root: File, name: String = selected, password: String = passphrase): DialogueV2History =
        withPassword(password) { DialogueV2History.unlock(root, name, it) }

    private fun withPassword(password: String, action: (CharArray) -> DialogueV2History): DialogueV2History {
        val chars = password.toCharArray()
        try {
            return action(chars)
        } finally {
            chars.fill('\u0000')
        }
    }
}
