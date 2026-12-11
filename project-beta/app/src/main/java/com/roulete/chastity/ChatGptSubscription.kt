package com.roulete.chastity

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.UUID

internal data class ChatModelChoice(val id: String, val label: String, val efforts: List<String>)

internal object ChatGptSubscription {
    private const val Issuer = "https://auth.openai.com"
    private const val Resource = "https://api.openai.com/v1"
    private const val Scope = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    private const val Prefs = "chatgpt_subscription"
    private const val ClientId = "client_id"
    private const val Refresh = "refresh"
    private const val Access = "access"
    private const val ExpiresAt = "expires_at"
    private const val Host = "host"
    private const val Model = "model"
    private const val Effort = "effort"
    private const val Confirmed = "confirmed"
    private const val ChatScope = "verified_chat_scope"
    private val clientPattern = Regex("^oaiapp_[A-Za-z0-9_-]{1,200}$")

    fun isLinked(context: Context): Boolean = prefs(context).getString(Refresh, null).orEmpty().isNotBlank()

    private val chatScopeLock = Any()

    // Already-linked installations did not retain a verified subject. Keep that authorization
    // isolated under a random local scope until a future verified sign-in.
    fun chatScope(context: Context): String? = synchronized(chatScopeLock) {
        val store = prefs(context)
        store.getString(ChatScope, null)?.takeIf(::validChatScope)?.let { return@synchronized it }
        if (!isLinked(context)) return@synchronized null
        val provisional = dialogueFingerprint("project-beta:siwc:prior-session:${UUID.randomUUID()}")
        if (store.edit().putString(ChatScope, provisional).commit()) provisional else null
    }

    fun model(context: Context): String = prefs(context).getString(Model, null).orEmpty()

    fun effort(context: Context): String = prefs(context).getString(Effort, null).orEmpty()

    fun confirmed(context: Context): Boolean = prefs(context).getBoolean(Confirmed, false)

    fun confirm(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(Confirmed, value).apply()
    }

    fun logout(context: Context) {
        val store = prefs(context)
        val host = store.getString(Host, null)
        val client = store.getString(ClientId, null).orEmpty()
        val refresh = store.getString(Refresh, null).orEmpty()
        if (client.isNotBlank() && refresh.isNotBlank()) {
            runCatching {
                val revocation = JSONObject(get("$Issuer/.well-known/openid-configuration").second)
                    .optString("revocation_endpoint")
                if (revocation.startsWith(Issuer)) {
                    postForm(
                        revocation,
                        mapOf("token" to refresh, "token_type_hint" to "refresh_token", "client_id" to client),
                    )
                }
            }
        }
        synchronized(chatScopeLock) {
            store.edit().clear().apply()
            if (host != null) store.edit().putString(Host, host).apply()
        }
    }

    suspend fun signIn(context: Context) {
        val store = prefs(context)
        val host = store.getString(Host, null) ?: "urn:uuid:${UUID.randomUUID()}".also {
            store.edit().putString(Host, it).apply()
        }
        val state = nonce()
        val nonce = nonce()
        val verifier = nonce()
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val knownClient = store.getString(ClientId, null)?.takeIf { clientPattern.matches(it) }
        val (redirect, callback) = SiwcLoopback().use { listener ->
            withContext(Dispatchers.Main) {
                openSignInPage(context, authorizationUrl(listener.redirectUri, knownClient, host, state, nonce, challenge))
            }
            listener.redirectUri to listener.await(state)
        }
        if (callback.error != null) throw IllegalStateException("ChatGPT 授权未完成，请返回设置后重试。")
        val code = callback.code
        val client = callback.clientId ?: knownClient.orEmpty()
        if (code.isNullOrBlank() || code.length > 4096 || !clientPattern.matches(client)) {
            throw IllegalStateException("ChatGPT 没有返回完整的授权码。")
        }
        if (knownClient != null && client != knownClient) {
            throw IllegalStateException("ChatGPT 返回的客户端与本次授权不一致。")
        }
        val token = postForm(
            "$Issuer/api/accounts/oauth/token",
            mapOf(
                "grant_type" to "authorization_code",
                "client_id" to client,
                "code" to code,
                "code_verifier" to verifier,
                "redirect_uri" to redirect,
                "resource" to Resource,
            ),
        )
        if (token.first !in 200..299) {
            throw IllegalStateException("ChatGPT 换票失败（${failure(token.first, token.second)}）")
        }
        val json = JSONObject(token.second)
        val identity = json.optString("id_token")
        val subject = verifyIdentity(identity, nonce, client)
        saveSession(context, client, json, requireScope = true, chatScope = verifiedSiwcChatScope(subject))
    }

    private fun authorizationUrl(
        redirect: String,
        knownClient: String?,
        host: String,
        state: String,
        nonce: String,
        challenge: String,
    ): String {
        val query = linkedMapOf(
            "client_id" to (knownClient ?: "dynamic_agent_client"),
            "response_type" to "code",
            "redirect_uri" to redirect,
            "scope" to Scope,
            "resource" to Resource,
            "state" to state,
            "nonce" to nonce,
            "code_challenge_method" to "S256",
            "code_challenge" to challenge,
            "ext_agent_host_id" to host,
        )
        if (knownClient == null) query["agent_name_hint"] = "betalocker"
        return "$Issuer/api/accounts/authorize?" + query.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
        }
    }

    private fun openSignInPage(context: Context, url: String) {
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val browsers = context.packageManager.queryIntentActivities(browserIntent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }
        val browser = CustomTabsClient.getPackageName(context, browsers)
            ?: throw IllegalStateException("请启用支持自定义标签页的浏览器，然后重新登录 ChatGPT。")
        val tab = CustomTabsIntent.Builder()
            .setSendToExternalDefaultHandlerEnabled(false)
            .build()
        tab.intent.setPackage(browser)
        try {
            tab.launchUrl(context, Uri.parse(url))
        } catch (_: ActivityNotFoundException) {
            throw IllegalStateException("无法打开登录浏览器，请检查浏览器设置后重试。")
        }
    }

    fun models(context: Context): List<ChatModelChoice> {
        val response = get("$Resource/models", accessToken(context))
        if (response.first !in 200..299) throw IllegalStateException(failure(response.first, response.second))
        val models = JSONObject(response.second).optJSONArray("models") ?: JSONArray()
        return buildList {
            for (index in 0 until models.length()) {
                val model = models.optJSONObject(index) ?: continue
                if (model.optString("visibility") != "list") continue
                val id = model.optString("slug")
                if (id.isBlank()) continue
                val levels = model.optJSONArray("supported_reasoning_levels") ?: JSONArray()
                val efforts = buildList {
                    for (level in 0 until levels.length()) {
                        val effort = levels.optJSONObject(level)?.optString("effort").orEmpty()
                        if (effort.isNotBlank()) add(effort)
                    }
                }
                add(ChatModelChoice(id, model.optString("display_name").ifBlank { id }, efforts))
            }
        }
    }

    fun select(context: Context, model: String, effort: String) {
        val choices = models(context)
        val chosen = choices.firstOrNull { it.id == model } ?: throw IllegalStateException("这个模型当前不可用。")
        if (effort.isNotBlank() && effort !in chosen.efforts) throw IllegalStateException("这个思考强度当前不可用。")
        prefs(context).edit().putString(Model, model).putString(Effort, effort).apply()
    }

    fun completeText(context: Context, prompt: String, model: String, effort: String): String =
        complete(context, model, effort, JSONArray().put(SiwcResponses.text(prompt)))

    fun completeImage(context: Context, prompt: String, bitmap: Bitmap, model: String, effort: String): String =
        completeImages(context, prompt, listOf(bitmap), model, effort)

    fun completeImages(context: Context, prompt: String, bitmaps: List<Bitmap>, model: String, effort: String): String {
        val content = JSONArray().put(SiwcResponses.text(prompt))
        bitmaps.forEach { bitmap ->
            content.put(SiwcResponses.image("data:image/jpeg;base64,${bitmap.scaledForUpload().toJpegBase64()}"))
        }
        return complete(context, model, effort, content)
    }

    fun verifyImage(context: Context, prompt: String, bitmap: Bitmap, model: String, effort: String): ProofVerdict =
        parseProofVerdict(completeImage(context, prompt, bitmap, model, effort))

    internal fun dialogueEndpoint(
        context: Context,
        model: String,
        effort: String,
        bitmaps: List<Bitmap> = emptyList(),
        capture: PromptRequestCapture? = null,
        expectedScope: String? = chatScope(context),
        maySend: () -> Boolean = { true },
        onAuthorizationUnavailable: () -> Unit = {},
        beforeSend: suspend () -> Unit,
    ): DialogueTextEndpoint {
        val selected = lazy { bitmaps.map { it.scaledForUpload() } }
        return SiwcResponses.dialogueEndpoint(
            model, effort,
            images = { selected.value.map { "data:image/jpeg;base64,${it.toJpegBase64()}" } },
            imageSizes = { selected.value.map { PromptImageSize(it.width, it.height) } },
            capture = capture,
        ) { body ->
            beforeSend()
            sendCompletion(context, model, body, capture, onAuthorizationUnavailable) { check(maySend() && chatScope(context) == expectedScope) }
        }
    }

    private fun complete(context: Context, model: String, effort: String, content: JSONArray): String =
        sendCompletion(context, model, SiwcResponses.request(model, effort, content).toString().toByteArray(Charsets.UTF_8))

    private fun sendCompletion(context: Context, model: String, body: ByteArray, capture: PromptRequestCapture? = null,
        onAuthorizationUnavailable: () -> Unit = {},
        checkScope: () -> Unit = {}): String {
        if (!confirmed(context)) throw IllegalStateException("先在设置里确认会使用 ChatGPT 订阅额度。")
        if (model.isBlank()) throw IllegalStateException("先在设置里选择 ChatGPT 模型。")
        checkScope()
        val access = try { accessToken(context) }
        catch (failure: Exception) { onAuthorizationUnavailable(); throw failure }
        checkScope()
        val response = send(
            "$Resource/responses", "POST", body,
            "application/json", access, "text/event-stream",
            readSuccess = { reader -> SiwcResponses.read(reader, { capture?.completedUsage(it) }) { reply, usage ->
                capture?.streamCompleted(reply, usage)
            } },
            afterBody = { capture?.bodyWritten() },
            onStatus = { capture?.httpStatus(it) },
        )
        if (response.first !in 200..299) throw IllegalStateException(failure(response.first, response.second))
        return response.second
    }

    private fun accessToken(context: Context): String {
        val expectedScope = chatScope(context)
        val store = prefs(context)
        val expiry = store.getLong(ExpiresAt, 0L)
        val current = store.getString(Access, null).orEmpty()
        if (current.isNotBlank() && expiry - System.currentTimeMillis() > 90_000L) return current
        val client = store.getString(ClientId, null).orEmpty()
        val refresh = store.getString(Refresh, null).orEmpty()
        if (client.isBlank() || refresh.isBlank()) throw IllegalStateException("还没有登录 ChatGPT。")
        val response = postForm(
            "$Issuer/api/accounts/oauth/token",
            mapOf(
                "grant_type" to "refresh_token",
                "client_id" to client,
                "refresh_token" to refresh,
                "resource" to Resource,
            ),
        )
        if (response.first !in 200..299) throw IllegalStateException(failure(response.first, response.second))
        return saveSession(context, client, JSONObject(response.second), requireScope = false, chatScope = expectedScope)
    }

    private fun saveSession(context: Context, client: String, json: JSONObject, requireScope: Boolean, chatScope: String? = null): String {
        val access = json.optString("access_token")
        val refresh = json.optString("refresh_token").ifBlank { prefs(context).getString(Refresh, null).orEmpty() }
        val scope = json.optString("scope")
        val granted = scope.split(' ').contains("chatgpt.tokens.use.direct")
        if (access.isBlank() || refresh.isBlank() || (scope.isNotBlank() && !granted) || (requireScope && !granted)) {
            throw IllegalStateException("这个 ChatGPT 账号没有授予订阅用量。")
        }
        val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
        synchronized(chatScopeLock) {
            if (!requireScope && this.chatScope(context) != chatScope) {
                throw IllegalStateException("ChatGPT 会话已切换。")
            }
            prefs(context).edit()
                .putString(ClientId, client)
                .putString(Access, access)
                .putString(Refresh, refresh)
                .putLong(ExpiresAt, System.currentTimeMillis() + expiresIn * 1000L)
                .apply { if (requireScope) putString(ChatScope, chatScope) }
                .apply()
        }
        return access
    }

    private fun verifyIdentity(jwt: String, nonce: String, clientId: String): String {
        val parts = jwt.split('.')
        if (parts.size != 3) throw IllegalStateException("ChatGPT 身份凭据无效。")
        val header = JSONObject(String(base64UrlDecode(parts[0])))
        if (header.optString("alg") != "RS256") throw IllegalStateException("ChatGPT 身份凭据算法无效。")
        val jwks = JSONObject(get("$Issuer/.well-known/openid-configuration").second)
        val jwksUri = jwks.optString("jwks_uri")
        if (!jwksUri.startsWith(Issuer)) throw IllegalStateException("ChatGPT 公钥地址无法验证。")
        val keys = JSONObject(get(jwksUri).second).optJSONArray("keys") ?: JSONArray()
        val signed = "${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII)
        val signatureBytes = base64UrlDecode(parts[2])
        val kid = header.optString("kid")
        var verified = false
        for (index in 0 until keys.length()) {
            val key = keys.optJSONObject(index) ?: continue
            if (key.optString("kty") != "RSA") continue
            if (kid.isNotBlank() && key.optString("kid") != kid) continue
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(
                RSAPublicKeySpec(BigInteger(1, base64UrlDecode(key.getString("n"))), BigInteger(1, base64UrlDecode(key.getString("e")))),
            )
            val signature = Signature.getInstance("SHA256withRSA")
            signature.initVerify(publicKey)
            signature.update(signed)
            if (signature.verify(signatureBytes)) {
                verified = true
                break
            }
        }
        if (!verified) throw IllegalStateException("ChatGPT 身份签名验证失败。")
        val claims = JSONObject(String(base64UrlDecode(parts[1])))
        val audience = claims.opt("aud")
        val audiences = when (audience) {
            is JSONArray -> buildList { for (index in 0 until audience.length()) add(audience.optString(index)) }
            is String -> listOf(audience)
            else -> emptyList()
        }
        val expiry = claims.optLong("exp", 0L)
        if (claims.optString("iss") != Issuer || clientId !in audiences || expiry * 1000L <= System.currentTimeMillis() || claims.optString("nonce") != nonce) {
            throw IllegalStateException("ChatGPT 身份验证失败。")
        }
        val subject = claims.optString("sub")
        if (subject.isBlank()) throw IllegalStateException("ChatGPT 身份里没有账号编号。")
        return subject
    }

    private fun failure(status: Int, body: String): String =
        SiwcResponses.failure(status, runCatching { JSONObject(body) }.getOrNull())

    private fun prefs(context: Context) = EncryptedSharedPreferences.create(
        context.applicationContext,
        Prefs,
        MasterKey.Builder(context.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    private fun nonce(): String = base64Url(ByteArray(32).also { SecureRandom().nextBytes(it) })

    private fun base64Url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun base64UrlDecode(value: String): ByteArray {
        val padded = value.padEnd(value.length + (4 - value.length % 4) % 4, '=')
        return Base64.decode(padded, Base64.URL_SAFE)
    }

    private fun postForm(url: String, fields: Map<String, String>): Pair<Int, String> {
        val body = fields.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
        }
        return send(url, "POST", body.toByteArray(), "application/x-www-form-urlencoded", null)
    }

    private fun get(url: String, access: String? = null): Pair<Int, String> = send(url, "GET", null, null, access)

    private fun send(
        url: String,
        method: String,
        body: ByteArray?,
        contentType: String?,
        access: String?,
        accept: String = "application/json",
        readSuccess: (BufferedReader) -> String = { it.readText() },
        afterBody: () -> Unit = {},
        onStatus: (Int) -> Unit = {},
    ): Pair<Int, String> {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = if (accept == "text/event-stream") 120_000 else 60_000
            setRequestProperty("Accept", accept)
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (access != null) {
                setRequestProperty("Authorization", "Bearer $access")
            }
            if (body != null) doOutput = true
        }
        return try {
            if (body != null) {
                connection.outputStream.use { it.write(body) }
                afterBody()
            }
            val status = connection.responseCode
            onStatus(status)
            val response = if (status in 200..299) {
                connection.inputStream.bufferedReader().use(readSuccess)
            } else {
                connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            }
            status to response
        } finally {
            connection.disconnect()
        }
    }
}
