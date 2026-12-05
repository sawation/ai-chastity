package com.roulete.chastity

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.ServerSocket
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
    private const val Subject = "subject"
    private const val Host = "host"
    private const val Model = "model"
    private const val Effort = "effort"
    private const val Confirmed = "confirmed"
    private val clientPattern = Regex("^oaiapp_[A-Za-z0-9_-]{1,200}$")

    fun isLinked(context: Context): Boolean = prefs(context).getString(Refresh, null).orEmpty().isNotBlank()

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
        store.edit().clear().apply()
        if (host != null) store.edit().putString(Host, host).apply()
    }

    fun signIn(context: Context) {
        val store = prefs(context)
        val host = store.getString(Host, null) ?: "urn:uuid:${UUID.randomUUID()}".also {
            store.edit().putString(Host, it).apply()
        }
        val state = nonce()
        val nonce = nonce()
        val verifier = nonce()
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val knownClient = store.getString(ClientId, null)?.takeIf { clientPattern.matches(it) }
        val server = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 4 * 60 * 1000
        val redirect = "http://127.0.0.1:${server.localPort}/auth/callback"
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
        val url = "$Issuer/api/accounts/authorize?" + query.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        val callback = try {
            server.accept().use { socket ->
                val request = socket.getInputStream().bufferedReader().readLine().orEmpty()
                val path = request.substringAfter(' ').substringBefore(' ')
                val response = "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nConnection: close\r\n\r\n可以回到 betalocker 了。"
                socket.getOutputStream().write(response.toByteArray())
                path
            }
        } finally {
            server.close()
        }
        val parsed = Uri.parse("http://127.0.0.1$callback")
        if (parsed.getQueryParameter("state") != state || parsed.path != "/auth/callback") {
            throw IllegalStateException("ChatGPT 授权回调对不上。")
        }
        if (!parsed.getQueryParameter("error").isNullOrBlank()) {
            throw IllegalStateException("ChatGPT 授权被拒绝。")
        }
        val code = parsed.getQueryParameter("code").orEmpty()
        val client = parsed.getQueryParameter("client_id") ?: knownClient.orEmpty()
        if (code.isBlank() || code.length > 4096 || !clientPattern.matches(client)) {
            throw IllegalStateException("ChatGPT 没有返回完整的授权码。")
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
        if (token.first !in 200..299) throw IllegalStateException("ChatGPT 换票失败（${token.first}）")
        val json = JSONObject(token.second)
        val identity = json.optString("id_token")
        verifyIdentity(identity, nonce, client)
        saveSession(context, client, json, requireScope = true)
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
        complete(context, model, effort, JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))

    fun completeImage(context: Context, prompt: String, bitmap: Bitmap, model: String, effort: String): String =
        completeImages(context, prompt, listOf(bitmap), model, effort)

    fun completeImages(context: Context, prompt: String, bitmaps: List<Bitmap>, model: String, effort: String): String {
        val content = JSONArray().put(JSONObject().put("type", "input_text").put("text", prompt))
        bitmaps.forEach { bitmap ->
            content.put(JSONObject().put("type", "input_image").put("image_url", "data:image/jpeg;base64,${bitmap.scaledForUpload().toJpegBase64()}"))
        }
        val input = JSONArray().put(JSONObject().put("role", "user").put("content", content))
        return complete(context, model, effort, input)
    }

    fun verifyImage(context: Context, prompt: String, bitmap: Bitmap, model: String, effort: String): ProofVerdict =
        parseProofVerdict(completeImage(context, prompt, bitmap, model, effort))

    private fun complete(context: Context, model: String, effort: String, input: JSONArray): String {
        if (!confirmed(context)) throw IllegalStateException("先在设置里确认会使用 ChatGPT 订阅额度。")
        if (model.isBlank()) throw IllegalStateException("先在设置里选择 ChatGPT 模型。")
        val body = JSONObject()
            .put("model", model)
            .put("store", false)
            .put("stream", false)
            .put("input", asMessages(input))
        if (effort.isNotBlank()) body.put("reasoning", JSONObject().put("effort", effort))
        val response = postJson("$Resource/responses", body, accessToken(context))
        if (response.first !in 200..299) throw IllegalStateException(failure(response.first, response.second))
        return extractReply(response.second).ifBlank { response.second }
    }

    private fun accessToken(context: Context): String {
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
        return saveSession(context, client, JSONObject(response.second), requireScope = false)
    }

    private fun saveSession(context: Context, client: String, json: JSONObject, requireScope: Boolean): String {
        val access = json.optString("access_token")
        val refresh = json.optString("refresh_token").ifBlank { prefs(context).getString(Refresh, null).orEmpty() }
        val scope = json.optString("scope")
        val granted = scope.split(' ').contains("chatgpt.tokens.use.direct")
        if (access.isBlank() || refresh.isBlank() || (scope.isNotBlank() && !granted) || (requireScope && !granted)) {
            throw IllegalStateException("这个 ChatGPT 账号没有授予订阅用量。")
        }
        val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
        prefs(context).edit()
            .putString(ClientId, client)
            .putString(Access, access)
            .putString(Refresh, refresh)
            .putLong(ExpiresAt, System.currentTimeMillis() + expiresIn * 1000L)
            .apply()
        return access
    }

    private fun verifyIdentity(jwt: String, nonce: String, clientId: String) {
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
        // subject is checked for presence; re-login may rotate the dynamic client.
    }

    private fun asMessages(input: JSONArray): JSONArray {
        val messages = JSONArray()
        for (index in 0 until input.length()) {
            val item = input.optJSONObject(index) ?: continue
            val source = when (val content = item.opt("content")) {
                is String -> JSONArray().put(JSONObject().put("type", "input_text").put("text", content))
                is JSONArray -> content
                else -> JSONArray().put(JSONObject().put("type", "input_text").put("text", content?.toString().orEmpty()))
            }
            val parts = JSONArray()
            for (partIndex in 0 until source.length()) {
                val part = source.optJSONObject(partIndex) ?: continue
                if (part.optString("type") == "input_image" && part.opt("image_url") is String) {
                    part.put("image_url", JSONObject().put("url", part.getString("image_url")))
                }
                parts.put(part)
            }
            messages.put(
                JSONObject()
                    .put("type", "message")
                    .put("role", item.optString("role", "user"))
                    .put("content", parts),
            )
        }
        return messages
    }

    private fun accountId(access: String): String? {
        val parts = access.split('.')
        if (parts.size < 2) return null
        val claims = runCatching { JSONObject(String(base64UrlDecode(parts[1]))) }.getOrNull() ?: return null
        val auth = claims.optJSONObject("https://api.openai.com/auth")
        return auth?.optString("chatgpt_account_id")?.takeIf { it.isNotBlank() }
            ?: claims.optString("chatgpt_account_id").takeIf { it.isNotBlank() }
    }

    private fun failure(status: Int, body: String = ""): String {
        val detail = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
            .replace(Regex("[A-Za-z0-9_\\-]{24,}"), "")
            .take(120)
        val base = when (status) {
            401 -> "ChatGPT 授权过期了，请重新登录。"
            402, 429 -> "ChatGPT 额度不可用，或请求太频繁。"
            403 -> "这个 ChatGPT 账号没有允许这次调用。"
            else -> "ChatGPT 返回 $status"
        }
        return if (detail.isBlank()) base else "$base：$detail"
    }

    private fun extractReply(raw: String): String {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return ""
        root.optString("output_text").takeIf { it.isNotBlank() }?.let { return it }
        val output = root.optJSONArray("output") ?: return ""
        val texts = mutableListOf<String>()
        for (index in 0 until output.length()) {
            val content = output.optJSONObject(index)?.optJSONArray("content") ?: continue
            for (part in 0 until content.length()) {
                val text = content.optJSONObject(part)?.optString("text").orEmpty()
                if (text.isNotBlank()) texts += text
            }
        }
        return texts.joinToString("")
    }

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

    private fun postJson(url: String, body: JSONObject, access: String): Pair<Int, String> =
        send(url, "POST", body.toString().toByteArray(Charsets.UTF_8), "application/json", access)

    private fun get(url: String, access: String? = null): Pair<Int, String> = send(url, "GET", null, null, access)

    private fun send(url: String, method: String, body: ByteArray?, contentType: String?, access: String?): Pair<Int, String> {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Accept", "application/json")
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (access != null) {
                setRequestProperty("Authorization", "Bearer $access")
                accountId(access)?.let { setRequestProperty("ChatGPT-Account-ID", it) }
            }
            if (body != null) doOutput = true
        }
        return try {
            if (body != null) connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            status to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            connection.disconnect()
        }
    }
}
