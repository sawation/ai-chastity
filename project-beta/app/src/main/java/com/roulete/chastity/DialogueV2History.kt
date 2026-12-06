package com.roulete.chastity

import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

internal const val DialogueV2HistoryLimit = 30

internal data class ArchiveImportSource(val archiveId: String)
internal enum class ArchiveImportResult { Imported, AlreadyImported, NameTaken }

internal data class DialogueHistorySnapshot(
    val revision: UUID? = null,
    val turns: List<DialogueV2Turn> = emptyList(),
    val importSource: ArchiveImportSource? = null,
)

internal class DialogueV2History private constructor(
    private val file: File,
    private val salt: ByteArray,
    private val key: ByteArray,
) : AutoCloseable {
    private val keyLock = Any()
    private var closed = false

    fun load(): DialogueHistorySnapshot = synchronized(lock) { read() }

    fun save(expectedRevision: UUID?, turns: List<DialogueV2Turn>): DialogueHistorySnapshot? = synchronized(lock) {
        if (read().revision != expectedRevision) return@synchronized null
        write(turns)
    }

    // An empty snapshot retains a new revision, so a request opened before clearing cannot restore old text.
    fun clear(): DialogueHistorySnapshot = synchronized(lock) {
        read()
        write(emptyList())
    }

    fun delete() = synchronized(lock) {
        read()
        Files.delete(file.toPath())
        close()
    }

    fun importSnapshot(sourceDir: File, destinationDir: File, backupDir: File, name: String): ArchiveImportResult = synchronized(lock) {
        check(file.parentFile?.canonicalFile == sourceDir.canonicalFile)
        val envelope = readEnvelope(file)
        val snapshot = read(envelope)
        check(snapshot.importSource == null)
        val sourceId = dialogueFingerprint(file.name.toByteArray(Charsets.US_ASCII) + salt)
        val imported = snapshot.copy(importSource = ArchiveImportSource(sourceId))
        val target = archiveFile(destinationDir, name)
        check(target.canonicalFile != file.canonicalFile)
        val targetKey = synchronized(keyLock) {
            check(!closed)
            key.copyOf()
        }
        DialogueV2History(target, salt, targetKey).use { destination ->
            if (target.exists()) {
                val existing = runCatching { destination.read() }.getOrNull()
                return@synchronized if (existing == imported) ArchiveImportResult.AlreadyImported
                else ArchiveImportResult.NameTaken
            }
            val backup = File(File(File(backupDir, sourceId), snapshot.revision.toString()), file.name)
            check(backup.canonicalFile != target.canonicalFile && backup.canonicalFile != file.canonicalFile)
            if (backup.exists()) check(readEnvelope(backup).contentEquals(envelope))
            else writeDialogueLocalFile(backup, envelope, MaxBytes)
            // Only the atomic publication of the sealed destination commits the import. On failure, a
            // previously completed backup is kept and verified by a later retry.
            destination.writeSnapshot(imported)
            ArchiveImportResult.Imported
        }
    }

    override fun close() {
        synchronized(keyLock) {
            closed = true
            key.fill(0)
        }
    }

    private fun read(envelope: ByteArray = readEnvelope(file)): DialogueHistorySnapshot {
        check(envelope.copyOfRange(Magic.size, HeaderSize).contentEquals(salt))
        val nonce = envelope.copyOfRange(HeaderSize, HeaderSize + NonceSize)
        val plaintext = cipher(Cipher.DECRYPT_MODE, nonce).doFinal(
            envelope, HeaderSize + NonceSize, envelope.size - HeaderSize - NonceSize,
        )
        val root = try {
            JSONObject(plaintext.toString(Charsets.UTF_8))
        } finally {
            plaintext.fill(0)
        }
        check(root.getInt("format") == 1)
        val rows = root.getJSONArray("turns")
        check(rows.length() <= DialogueV2HistoryLimit)
        val turns = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val replies = row.getJSONArray("versions")
            check(replies.length() in 1..DialogueV2VersionLimit)
            DialogueV2Turn(
                user = row.get("user") as String,
                versions = List(replies.length()) { replies.get(it) as String },
                selectedVersion = row.getInt("selectedVersion"),
            ).also(::validateTurn)
        }
        val source = root.optString("importSource").takeIf { it.isNotEmpty() }?.let { id ->
            check(id.length == 64 && id.all { it in "0123456789abcdef" })
            ArchiveImportSource(id)
        }
        return DialogueHistorySnapshot(UUID.fromString(root.getString("revision")), turns, source)
    }

    private fun write(turns: List<DialogueV2Turn>): DialogueHistorySnapshot {
        return DialogueHistorySnapshot(UUID.randomUUID(), turns).also(::writeSnapshot)
    }

    private fun writeSnapshot(snapshot: DialogueHistorySnapshot) {
        val turns = snapshot.turns
        check(turns.size <= DialogueV2HistoryLimit)
        val rows = turns.map { turn ->
            validateTurn(turn)
            JSONObject().put("user", turn.user)
                .put("versions", JSONArray(turn.versions))
                .put("selectedVersion", turn.selectedVersion)
        }
        val json = JSONObject().put("format", 1).put("revision", snapshot.revision.toString()).put("turns", JSONArray(rows))
        snapshot.importSource?.let { json.put("importSource", it.archiveId) }
        val plaintext = json.toString().toByteArray(Charsets.UTF_8)
        val nonce = randomBytes(NonceSize)
        val encrypted = try {
            cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }
        writeDialogueLocalFile(file, Magic + salt + nonce + encrypted, MaxBytes)
    }

    private fun cipher(mode: Int, nonce: ByteArray): Cipher {
        val secret = synchronized(keyLock) {
            check(!closed)
            SecretKeySpec(key, "AES")
        }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, secret, GCMParameterSpec(TagBits, nonce))
            updateAAD(Magic)
            updateAAD(salt)
            updateAAD(file.name.toByteArray(Charsets.US_ASCII))
        }
    }

    private fun validateTurn(turn: DialogueV2Turn) {
        check(turn.user.length <= DialogueV2InputLimit && DialogueTextBoundary.acceptsUserText(turn.user))
        check(turn.versions.size in 1..DialogueV2VersionLimit && turn.selectedVersion in turn.versions.indices)
        check(turn.versions.all { it.length <= DialogueV2ReplyLimit && DialogueTextBoundary.acceptsReply(it) })
        check(turn.versions.distinctBy(DialogueAntiSlop::fingerprint).size == turn.versions.size)
    }

    companion object {
        // V1 fixes the KDF, salt, nonce and tag sizes. A future scheme gets its own format version.
        private val Magic = "PRBVLT01".toByteArray(Charsets.US_ASCII)
        private const val SaltSize = 16
        private const val NonceSize = 12
        private const val TagBits = 128
        private const val Iterations = 600_000
        private const val MaxBytes = 3 * 1024 * 1024L
        private val HeaderSize = Magic.size + SaltSize
        private val lock = Any()
        private val random = SecureRandom()

        fun create(directory: File, name: String, passphrase: CharArray): DialogueV2History {
            val file = archiveFile(directory, name)
            val salt = randomBytes(SaltSize)
            val archive = DialogueV2History(file, salt, deriveKey(passphrase, salt))
            return archive.initialize {
                check(!file.exists())
                archive.write(emptyList())
            }
        }

        fun unlock(directory: File, name: String, passphrase: CharArray): DialogueV2History {
            val file = archiveFile(directory, name)
            val salt = synchronized(lock) { readEnvelope(file).copyOfRange(Magic.size, HeaderSize) }
            val archive = DialogueV2History(file, salt, deriveKey(passphrase, salt))
            return archive.initialize { archive.read() }
        }

        fun validName(name: String): Boolean = name.trim().let { trimmed ->
            trimmed.length in 1..32 && trimmed.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
        }

        private fun archiveFile(directory: File, name: String): File {
            require(validName(name))
            val id = dialogueFingerprint("local-dialogue-archive:${name.trim()}")
            return File(directory, "$id.vault")
        }

        private fun deriveKey(passphrase: CharArray, salt: ByteArray): ByteArray {
            require(passphrase.size in 12..128 && passphrase.all { it in ' '..'~' })
            val spec = PBEKeySpec(passphrase, salt, Iterations, 256)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }

        private fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

        private fun readEnvelope(file: File): ByteArray {
            check(file.length() in (HeaderSize + NonceSize + TagBits / 8).toLong()..MaxBytes)
            return file.readBytes().also {
                check(it.copyOfRange(0, Magic.size).contentEquals(Magic))
            }
        }

        private fun DialogueV2History.initialize(action: () -> Unit): DialogueV2History {
            var ready = false
            try {
                synchronized(lock, action)
                ready = true
                return this
            } finally {
                if (!ready) close()
            }
        }
    }
}
