package com.roulete.chastity

import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationRepositoryTest {
    @get:Rule val directory = TemporaryFolder()
    private val password = "orchard-under-clouds"

    @Test
    fun preferenceImportBacksUpBeforeAnyWriteAndKeepsIdsRolesTimesAndAttachments() {
        val root = directory.newFolder()
        val image = File(root, "synthetic-generated.png").apply { writeBytes(byteArrayOf(1, 8, 3)) }
        val backupDir = File(root, "backups")
        val source = JSONArray()
            .put(JSONObject(mapOf("id" to "collision", "role" to "user", "text" to "嗨", "at" to 11)))
            .put(JSONObject(mapOf("id" to "collision", "role" to "assistant", "text" to "画好了", "at" to 14, "imagePath" to image.path)))
        val fixture = LegacyFixture()
        fixture.beforeInsert = {
            assertEquals(source.toString(), backupDir.listFiles()!!.single().readText())
            error("synthetic rollback before commit")
        }
        assertThrows(IllegalStateException::class.java) { fixture.repository.importLegacyPreferences(source, backupDir) }
        assertTrue(fixture.rows.isEmpty())
        val expectedIds = fixture.lastAttempt.map { it.messageId }
        fixture.beforeInsert = {}
        fixture.repository.importLegacyPreferences(source, backupDir)
        fixture.repository.importLegacyPreferences(source, backupDir)
        assertEquals(expectedIds, fixture.rows.map { it.messageId })
        assertEquals(2, expectedIds.distinct().size)
        assertEquals(1, backupDir.listFiles()!!.size)

        val saved = fixture.repository.legacyConversation(10, setOf(expectedIds.last()))
        assertEquals(listOf("collision", "collision", expectedIds.last()), saved.messages.map { it.originalId })
        assertEquals(listOf(11L, 14L, null), saved.messages.map { it.atMillis })
        assertEquals(listOf(ConversationRole.User, ConversationRole.Model, ConversationRole.User), saved.messages.map { it.role })
        assertEquals(ConversationMessageKind.GeneratedImage, saved.messages[1].kind)
        assertEquals(image.path, saved.messages[1].attachmentRef)
        assertEquals(saved.messages[1].id, saved.messages[2].relatedMessageId)
        assertArrayEquals(byteArrayOf(1, 8, 3), image.readBytes())
        assertTrue(fixture.repository.recentLegacy(10).last().imagePath == image.path)
    }

    @Test
    fun completeLegacyBackupDoesNotExpandTheActiveMemoryWindow() {
        val source = JSONArray()
        repeat(ChatHistoryWindow + 4) {
            source.put(JSONObject(mapOf("role" to "user", "text" to "合成 $it", "at" to it)))
        }
        val fixture = LegacyFixture()
        val backup = directory.newFolder()
        fixture.repository.importLegacyPreferences(source, backup)
        assertEquals(source.length(), JSONArray(backup.listFiles()!!.single().readText()).length())
        assertEquals(ChatHistoryWindow, fixture.rows.size)
        assertEquals("合成 4", fixture.rows.first().text)
    }

    @Test
    fun anExistingRoomConversationIsKeptInPlace() {
        val fixture = LegacyFixture()
        fixture.rows += ChatMessageEntity(4, "old-u", "user", "合成图", 5, "opaque-image-ref")
        fixture.rows += ChatMessageEntity(5, "other-row", "event", "普通的合成事件", 6, null)
        fixture.rows += ChatMessageEntity(6, "old-a", "assistant", "收到", 7, null, "synthetic-provider", "synthetic-model")
        val old = fixture.rows.toList()
        val backupDir = File(directory.newFolder(), "backups")
        fixture.repository.importLegacyPreferences(JSONArray().put(mapOf("role" to "user", "text" to "合成")), backupDir)
        assertEquals(old, fixture.rows)
        assertFalse(backupDir.exists())
        val messages = fixture.repository.legacyConversation(10).messages
        assertEquals(listOf("old-u", "old-a"), messages.map { it.originalId })
        assertEquals("opaque-image-ref", messages.first().attachmentRef)
        assertEquals("synthetic-model", messages.last().model)
        assertEquals(3, fixture.repository.recentLegacy(10).size)
    }

    @Test
    fun vaultImportPreservesCiphertextBackupAndReadOnlyConversationId() = runBlocking {
        val root = directory.newFolder()
        val repository = ConversationRepository(root)
        val source = DialogueV2History.create(repository.legacyArchives, "源档案", password.toCharArray())
        val session = DialogueV2Session(historyStore = source)
        assertTrue(session.submit("SYNTHETIC_INPUT", DialogueV2Options(), DialogueTextEndpoint { "合成原回复。" }))
        assertTrue(session.regenerateLatest(DialogueV2Options(), DialogueTextEndpoint { "合成候选。" }))
        assertTrue(session.chooseVersion(0, 1))
        val existing = repository.legacyArchives.listFiles()!!.single()
        val sourceBytes = existing.readBytes()
        assertEquals(ArchiveImportResult.Imported, repository.importArchive(source, "历史副本"))
        val target = File(root, "conversation-imports").listFiles()!!.single()
        val first = target.readBytes()
        assertEquals(ArchiveImportResult.AlreadyImported, repository.importArchive(source, "历史副本"))
        assertArrayEquals(first, target.readBytes())
        val backup = File(root, "conversation-import-backups").walkTopDown().single { it.isFile }
        assertArrayEquals(sourceBytes, backup.readBytes())
        assertArrayEquals(sourceBytes, existing.readBytes())
        assertFalse(first.toString(Charsets.UTF_8).contains("SYNTHETIC_INPUT"))

        assertThrows(Exception::class.java) { repository.openImportedArchive("历史副本", "synthetic-wrong-password".toCharArray()) }
        val read = repository.openImportedArchive("历史副本", password.toCharArray())
        assertEquals(listOf("SYNTHETIC_INPUT", "合成原回复。", "合成候选。"), read.messages.map { it.text })
        assertTrue(read.messages.last().selected)
        assertEquals(ConversationMessageKind.Revision, read.messages.last().kind)
        assertEquals(read.messages[1].id, read.messages[2].relatedMessageId)
        read.messages.forEach { assertNull(it.originalId); assertNull(it.atMillis) }
        assertEquals(read, ConversationRepository(root).openImportedArchive("历史副本", password.toCharArray()))
        session.close()
    }

    @Test
    fun failedVaultPublishKeepsBackupAndRetryDoesNotOverwriteAnotherSource() {
        val root = directory.newFolder()
        val repository = ConversationRepository(root)
        val blocker = File(root, "conversation-imports").apply { writeText("synthetic blocked destination") }
        val source = DialogueV2History.create(repository.legacyArchives, "一", password.toCharArray())
        source.use {
            assertThrows(IllegalStateException::class.java) { repository.importArchive(source, "结果") }
            assertTrue(blocker.isFile)
            assertEquals(1, File(root, "conversation-import-backups").walkTopDown().count { it.isFile })
            val moved = File(root, "test-blocker")
            assertTrue(blocker.renameTo(moved))
            assertEquals(ArchiveImportResult.Imported, repository.importArchive(source, "结果"))
        }
        val original = repository.openImportedArchive("结果", password.toCharArray())
        DialogueV2History.create(repository.legacyArchives, "二", password.toCharArray()).use { second ->
            assertEquals(ArchiveImportResult.NameTaken, repository.importArchive(second, "结果"))
            assertEquals(original, repository.openImportedArchive("结果", password.toCharArray()))
            assertEquals(ArchiveImportResult.Imported, repository.importArchive(second, "另一结果"))
            assertNotEquals(original.id, repository.openImportedArchive("另一结果", password.toCharArray()).id)
        }
    }

    private class LegacyFixture {
        val rows = mutableListOf<ChatMessageEntity>()
        var lastAttempt: List<ChatMessageEntity> = emptyList()
        var beforeInsert: () -> Unit = {}
        private val dao = Proxy.newProxyInstance(
            BetalockerDao::class.java.classLoader,
            arrayOf(BetalockerDao::class.java),
        ) { _, method, arguments ->
            when (method.name) {
                "getLatestChatId" -> rows.lastOrNull()?.messageId
                "getRecentChat" -> rows.asReversed().take(arguments.single() as Int)
                "insertChatMessages" -> {
                    @Suppress("UNCHECKED_CAST")
                    lastAttempt = arguments.single() as List<ChatMessageEntity>
                    beforeInsert()
                    lastAttempt.forEach { rows.add(it.copy(sequence = rows.size + 1L)) }
                    null
                }
                else -> error("Unexpected DAO call")
            }
        } as BetalockerDao
        val repository = MessageRepository(dao)
    }
}
