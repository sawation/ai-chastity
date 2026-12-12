package com.roulete.chastity.bridge

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.roulete.chastity.requirePersonaJson
import java.security.Key
import java.security.KeyPair
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

private const val OfferType = "projectbeta-bridge-site+jwe"
private const val OfferFormat = "projectbeta-bridge-provisioning-v1"
private const val MaxEnvelopeChars = 16_384
private val b64url = Base64.getUrlEncoder().withoutPadding()
private val compactPart = Regex("[A-Za-z0-9_-]+")
private val oaep = OAEPParameterSpec("SHA-1", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

internal class BridgeSealedSiteToken(val origin: BridgeOrigin, val token: String, val expires: Instant) {
    override fun toString() = "BridgeSealedSiteToken(redacted)"
}

/** A one-time offer is held in the current screen. Only its public JWK and routing metadata may leave the app. */
internal class BridgeProvisioning(
    private val keys: KeyPair,
    val origin: BridgeOrigin,
    private val device: UUID,
    private val deadline: Instant,
    private val nonce: UUID = UUID.randomUUID(),
) {
    private val keyId = b64url.encodeToString(MessageDigest.getInstance("SHA-256").digest(keys.public.encoded))

    fun publicOffer(): String = secure {
        assertCompatible()
        val rsa = keys.public as RSAPublicKey
        fun java.math.BigInteger.unsigned() = toByteArray().let { raw -> if (raw.first() == 0.toByte()) raw.copyOfRange(1, raw.size) else raw }
        JSONObject().put("format", OfferFormat).put("origin", origin.value).put("device_id", device.toString())
            .put("nonce", nonce.toString()).put("expires_at", deadline.toString())
            .put("jwk", JSONObject().put("kty", "RSA").put("alg", "RSA-OAEP").put("use", "enc").put("kid", keyId)
                .put("n", b64url.encodeToString(rsa.modulus.unsigned())).put("e", b64url.encodeToString(rsa.publicExponent.unsigned())))
            .toString(2)
    }

    /** RFC 7516 compact serialization using JCA RSA-OAEP and AES/GCM primitives. No compressed or fallback formats. */
    fun importSiteToken(input: String, now: Instant): BridgeSealedSiteToken = secure {
        check(now < deadline && input.length in 32..MaxEnvelopeChars)
        val parts = input.trim().split('.')
        check(parts.size == 5 && parts.all(compactPart::matches))
        fun decode(index: Int) = Base64.getUrlDecoder().decode(parts[index]).also { check(b64url.encodeToString(it) == parts[index]) }
        val headerText = decode(0).toString(Charsets.UTF_8)
        requirePersonaJson(headerText, 512)
        val header = JSONObject(headerText)
        check(header.keys().asSequence().toSet() == setOf("alg", "enc", "typ", "kid"))
        check(header.get("alg") == "RSA-OAEP" && header.get("enc") == "A256GCM" && header.get("typ") == OfferType && header.get("kid") == keyId)
        val iv = decode(2)
        val tag = decode(4)
        check(iv.size == 12 && tag.size == 16)
        val wrapped = decode(1)
        check(wrapped.size == 256)
        val key = rsaCipher(Cipher.DECRYPT_MODE, keys.private).doFinal(wrapped)
        try {
            check(key.size == 32)
            val clear = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                updateAAD(parts[0].toByteArray(Charsets.US_ASCII))
                doFinal(decode(3) + tag)
            }
            try {
                val payload = clear.toString(Charsets.UTF_8)
                requirePersonaJson(payload, MaxEnvelopeChars)
                val body = JSONObject(payload)
                check(body.keys().asSequence().toSet() == setOf("origin", "device_id", "nonce", "expires_at", "site_token"))
                check(body.get("origin") == origin.value && body.get("device_id") == device.toString() && body.get("nonce") == nonce.toString())
                val expiry = Instant.parse(body.get("expires_at") as String)
                val token = body.get("site_token") as String
                check(expiry > now && expiry <= deadline && bridgeTokenValid(token))
                BridgeSealedSiteToken(origin, token, expiry)
            } finally { clear.fill(0) }
        } finally { key.fill(0) }
    }

    private fun assertCompatible() {
        val marker = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            val softwarePublic = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keys.public.encoded))
            val envelope = rsaCipher(Cipher.ENCRYPT_MODE, softwarePublic).doFinal(marker)
            val opened = rsaCipher(Cipher.DECRYPT_MODE, keys.private).doFinal(envelope)
            try { check(MessageDigest.isEqual(opened, marker)) } finally { opened.fill(0) }
        } finally { marker.fill(0) }
    }

    private fun rsaCipher(mode: Int, key: Key) = Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
        init(mode, key, oaep)
    }

    private inline fun <T> secure(action: () -> T): T = try { action() } catch (_: Exception) {
        throw BridgeException(BridgeIssue.Provisioning)
    }
}

private val keyGuard = Any()
internal fun androidBridgeProvisioning(origin: BridgeOrigin, device: UUID): BridgeProvisioning {
    val key = synchronized(keyGuard) {
        val alias = "project-beta-bridge-provisioning-v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
        if (existing != null) KeyPair(existing.certificate.publicKey, existing.privateKey)
        else KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA1)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP).build())
            generateKeyPair()
        }
    }
    return BridgeProvisioning(key, origin, device, Instant.now().plusSeconds(600))
}
