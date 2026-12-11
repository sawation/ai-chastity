package com.roulete.chastity

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface PromptBodyProtection {
    fun seal(plaintext: ByteArray, binding: ByteArray): ByteArray
    fun open(envelope: ByteArray, binding: ByteArray): ByteArray
}

private const val PromptBodyNonceBytes = 12
private const val PromptBodyTagBits = 128

internal class AesPromptBodyProtection(private val key: () -> SecretKey) : PromptBodyProtection {
    override fun seal(plaintext: ByteArray, binding: ByteArray): ByteArray = cipher().run {
        init(Cipher.ENCRYPT_MODE, key())
        check(iv.size == PromptBodyNonceBytes)
        updateAAD(binding)
        iv + doFinal(plaintext)
    }

    override fun open(envelope: ByteArray, binding: ByteArray): ByteArray = cipher().run {
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(PromptBodyTagBits, envelope, 0, PromptBodyNonceBytes))
        updateAAD(binding)
        doFinal(envelope, PromptBodyNonceBytes, envelope.size - PromptBodyNonceBytes)
    }

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")
}

internal object DevicePromptBodyProtection : PromptBodyProtection by AesPromptBodyProtection({ deviceKey("project-beta-prompt-inspector-v1") })
internal object PersonaLabDeviceProtection : PromptBodyProtection by AesPromptBodyProtection({ deviceKey("project-beta-persona-lab-v1") })

private val promptKeyLock = Any()
private fun deviceKey(alias: String): SecretKey = synchronized(promptKeyLock) {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(
        KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
    ).run {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        generateKey()
    }
}
