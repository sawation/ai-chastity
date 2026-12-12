package com.roulete.chastity.bridge

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.roulete.chastity.AesPromptBodyProtection
import com.roulete.chastity.PromptBodyProtection
import com.roulete.chastity.writeDialogueLocalFile
import java.io.Closeable
import java.io.File
import java.security.KeyStore
import java.time.Instant
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject

// The simulator's UI and WorkManager use the default application process.
internal val bridgeSyncLock = Mutex()
internal fun bridgeDirectory(context: Context) = File(context.noBackupFilesDir, "bridge-simulator-v1")

internal class AndroidBridgeSql(directory: File?) : BridgeSql, Closeable {
    private val database: SQLiteDatabase
    init {
        database = (if (directory == null) SQLiteDatabase.create(null) else {
            check(directory.isDirectory || directory.mkdirs())
            SQLiteDatabase.openOrCreateDatabase(File(directory, "simulator.db"), null)
        }).apply {
            setForeignKeyConstraintsEnabled(true)
        }
    }

    override fun <T> transaction(block: () -> T): T {
        database.beginTransaction()
        try {
            val result = block()
            database.setTransactionSuccessful()
            return result
        } finally {
            database.endTransaction()
        }
    }

    override fun execute(sql: String, vararg args: Any?) = database.execSQL(sql, args)
    override fun query(sql: String, vararg args: String): List<List<String?>> =
        database.rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(List(cursor.columnCount) { index ->
                    if (cursor.isNull(index)) null else cursor.getString(index)
                })
            }
        }

    override fun close() = database.close()
}

internal interface BridgeVault {
    fun read(): BridgePairing?
    fun save(pairing: BridgePairing)
    fun clear()
}

internal class LocalBridgeVault(private val file: File, private val protection: PromptBodyProtection = BridgeDeviceProtection) : BridgeVault {
    private val binding = "project-beta-bridge-simulator-v1:paired-credentials".toByteArray()

    override fun read(): BridgePairing? = protected {
        if (!file.exists()) return@protected null
        check(file.length() in 28..MaxEnvelope)
        val plain = protection.open(file.readBytes(), binding)
        try {
            val row = JSONObject(plain.toString(Charsets.UTF_8))
            BridgePairing(BridgeOrigin.parse(row.getString("origin")), row.getString("site"), row.getString("device"),
                Instant.parse(row.getString("expires")))
        } finally { plain.fill(0) }
    }

    override fun save(pairing: BridgePairing) = protected {
        val bytes = JSONObject().put("origin", pairing.origin.value).put("site", pairing.siteToken).put("device", pairing.deviceToken)
            .put("expires", pairing.expires.toString()).toString().toByteArray()
        try { writeDialogueLocalFile(file, protection.seal(bytes, binding), MaxEnvelope) }
        finally { bytes.fill(0) }
    }

    override fun clear() = protected { check(!file.exists() || file.delete()) }

    private inline fun <T> protected(block: () -> T): T = try { block() }
    catch (_: Exception) { throw BridgeException(BridgeIssue.CredentialStore) }

    private companion object { const val MaxEnvelope = 16_384L }
}

private object BridgeDeviceProtection : PromptBodyProtection by AesPromptBodyProtection({ bridgeDeviceKey() })

private val keyLock = Any()
private fun bridgeDeviceKey(): SecretKey = synchronized(keyLock) {
    val alias = "project-beta-bridge-simulator-v1"
    val vault = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (vault.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).setKeySize(256).build())
        generateKey()
    }
}
