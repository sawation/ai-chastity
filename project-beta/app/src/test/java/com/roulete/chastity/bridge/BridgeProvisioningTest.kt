package com.roulete.chastity.bridge

import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeProvisioningTest {
    @get:Rule val files = TemporaryFolder()
    private val fixtureTime = Instant.parse("2026-01-01T12:00:00Z")
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    @Test
    fun jweInteropBindsOriginDeviceNonceAndExpiryAndRejectsTampering() {
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val site = BridgeOrigin.parse(BridgeSandboxOrigin)
        val device = UUID.randomUUID()
        val offer = BridgeProvisioning(key, site, device, fixtureTime.plusSeconds(600))
        val exported = JSONObject(offer.publicOffer())
        val candidate = "synthetic-sealed-site-token"
        val payload = JSONObject().put("origin", exported.getString("origin")).put("device_id", device.toString())
            .put("nonce", exported.getString("nonce")).put("expires_at", fixtureTime.plusSeconds(200).toString())
            .put("site_token", candidate)
        val ciphertext = seal(exported, payload)
        assertFalse(exported.toString().contains(candidate) || ciphertext.contains(candidate))
        assertEquals(candidate, offer.importSiteToken(ciphertext, fixtureTime).token)
        assertThrows(BridgeException::class.java) { offer.importSiteToken(ciphertext, fixtureTime.plusSeconds(200)) }
        assertThrows(BridgeException::class.java) {
            offer.importSiteToken(seal(exported, JSONObject(payload.toString()).put("origin", "https://other.invalid")), fixtureTime)
        }
        assertThrows(BridgeException::class.java) {
            offer.importSiteToken(seal(exported, JSONObject(payload.toString()).put("device_id", UUID.randomUUID().toString())), fixtureTime)
        }
        assertThrows(BridgeException::class.java) {
            BridgeProvisioning(key, site, device, fixtureTime.plusSeconds(600)).importSiteToken(ciphertext, fixtureTime)
        }
        val pieces = ciphertext.split('.').toMutableList()
        pieces[4] = (if (pieces[4][0] == 'A') "B" else "A") + pieces[4].substring(1)
        assertThrows(BridgeException::class.java) { offer.importSiteToken(pieces.joinToString("."), fixtureTime) }
        assertThrows(BridgeException::class.java) { offer.importSiteToken(seal(exported, payload, digest = "SHA-256"), fixtureTime) }
    }

    @Test
    fun actualLoopbackHttpsRejectsRedirectAndWorksOnlyWithItsTrustedCertificate() : Unit = runBlocking {
        val storeFile = File(files.newFolder(), "test-tls.p12")
        val password = UUID.randomUUID().toString()
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val proc = ProcessBuilder(keytool.path, "-genkeypair", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "2", "-storetype", "PKCS12",
            "-keystore", storeFile.path, "-storepass", password, "-keypass", password).redirectErrorStream(true).start()
        proc.inputStream.use { it.readBytes() }
        assertEquals(0, proc.waitFor())
        val ks = KeyStore.getInstance("PKCS12").apply { storeFile.inputStream().use { load(it, password.toCharArray()) } }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, password.toCharArray()) }
        val roots = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }.trustManagers
        val trust = roots.filterIsInstance<X509TrustManager>().single()
        val tls = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, roots, null) }
        val hits = AtomicInteger()
        val escaped = AtomicInteger()
        val device = UUID.randomUUID()
        val server = (tls.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val worker = Thread {
            while (!server.isClosed) try {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val first = reader.readLine() ?: return@use
                    val fields = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.take(32)
                        .map { it.split(':', limit = 2) }.associate { it.first().lowercase() to it.last().trim() }
                    val permitted = fields["oai-sites-authorization"] == "Bearer synthetic-loop-site" &&
                        fields["x-projectbeta-device"] == "synthetic-loop-device" &&
                        "authorization" !in fields && "cookie" !in fields
                    val status: String
                    var payload = ""
                    var extra = ""
                    if (!first.startsWith("GET /bridge/v1/state ")) {
                        escaped.incrementAndGet()
                        status = "404 Not Found"
                    } else if (!permitted) {
                        status = "403 Forbidden"
                    } else if (hits.incrementAndGet() == 1) {
                        status = "200 OK"
                        payload = """{"protocol":1,"device_id":"$device","state_version":0,"points":100,"updated_at":"$fixtureTime","online":true}"""
                    } else {
                        status = "302 Found"
                        extra = "Location: https://127.0.0.1:${server.localPort}/escaped\r\n"
                    }
                    val reply = "HTTP/1.1 $status\r\nConnection: close\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${payload.length}\r\n$extra\r\n$payload"
                    socket.getOutputStream().apply { write(reply.toByteArray(Charsets.US_ASCII)); flush() }
                }
            } catch (_: IOException) { /* Includes the intentionally untrusted TLS handshake. */ }
        }.apply { isDaemon = true; start() }
        try {
            val pinned = BridgeOrigin.parse("https://localhost:${server.localPort}")
            val auth = BridgePairing(pinned, "synthetic-loop-site", "synthetic-loop-device", fixtureTime)
            val normal = BridgeApi(OkHttpClient()) { true }
            assertEquals(BridgeIssue.Temporary, (runCatching { normal.state(auth) }.exceptionOrNull() as BridgeException).issue)
            assertEquals(0, hits.get())
            val localTrust = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust).build()
            val api = BridgeApi(localTrust) { true }
            assertEquals(device, api.state(auth)!!.device)
            assertEquals(BridgeIssue.Origin, (runCatching { api.state(auth) }.exceptionOrNull() as BridgeException).issue)
            assertEquals(2, hits.get())
            assertEquals(0, escaped.get())
        } finally {
            server.close()
            worker.join(3000)
        }
    }

    private fun seal(offer: JSONObject, payload: JSONObject, digest: String = "SHA-1"): String {
        // This producer reconstructs the public key from the exported JWK, as an independent provisioner would.
        val jwk = offer.getJSONObject("jwk")
        val decoder = Base64.getUrlDecoder()
        val key = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(
            BigInteger(1, decoder.decode(jwk.getString("n"))), BigInteger(1, decoder.decode(jwk.getString("e"))),
        ))
        val header = b64.encodeToString(JSONObject().put("alg", "RSA-OAEP").put("enc", "A256GCM")
            .put("typ", "projectbeta-bridge-site+jwe").put("kid", jwk.getString("kid")).toString().toByteArray())
        val secret = ByteArray(32).also(SecureRandom()::nextBytes)
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val wrapped = Cipher.getInstance("RSA/ECB/OAEPPadding").run {
            init(Cipher.ENCRYPT_MODE, key, OAEPParameterSpec(digest, "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
            doFinal(secret)
        }
        val body = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret, "AES"), GCMParameterSpec(128, iv))
            updateAAD(header.toByteArray(Charsets.US_ASCII))
            doFinal(payload.toString().toByteArray())
        }
        return listOf(header, b64.encodeToString(wrapped), b64.encodeToString(iv),
            b64.encodeToString(body.copyOfRange(0, body.size - 16)), b64.encodeToString(body.takeLast(16).toByteArray())).joinToString(".")
    }
}
