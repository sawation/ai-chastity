package com.roulete.chastity

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal enum class ProofSubject(val storage: String, val label: String, val instruction: String) {
    CAGE(
        "cage",
        "佩戴照片",
        "Required subject: a chastity device visibly worn and closed. Judge only the hardware that is visible. Do not require a lockbox.",
    ),
    LOCKBOX(
        "lockbox",
        "锁盒照片",
        "Required subject: a closed lockbox with a key visibly inside it. Do not require a worn device.",
    ),
    ;

    companion object {
        fun fromStorage(value: String?): ProofSubject =
            entries.firstOrNull { it.storage == value || it.name == value } ?: LOCKBOX
    }
}

internal object GrokSubscription {
    private const val Prefs = "grok_subscription"
    private const val Refresh = "refresh"
    private const val Access = "access"
    private const val ExpiresAt = "expires_at"
    private const val ClientId = "b1a00492-073a-47ea-816f-4c329264a828"
    private const val Scope = "openid profile email offline_access grok-cli:access api:access"
    private const val DeviceUrl = "https://auth.x.ai/oauth2/device/code"
    private const val TokenUrl = "https://auth.x.ai/oauth2/token"
    private const val Proxy = "https://cli-chat-proxy.grok.com/v1/responses"
    private const val DeviceGrant = "urn:ietf:params:oauth:grant-type:device_code"
    private const val FallbackVersion = "1.0.100"

    data class DeviceLogin(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val intervalMs: Long,
    )

    fun isLinked(context: Context): Boolean = prefs(context).getString(Refresh, null).orEmpty().isNotBlank()

    fun logout(context: Context) {
        prefs(context).edit().clear().apply()
    }

    fun startLogin(): DeviceLogin {
        val first = postForm(DeviceUrl, mapOf("client_id" to ClientId, "scope" to Scope, "referrer" to "betalocker"))
        val response = if (first.status in 200..299) first else postForm(DeviceUrl, mapOf("client_id" to ClientId, "scope" to Scope))
        if (response.status !in 200..299) {
            throw IllegalStateException("登录服务返回 ${response.status}")
        }
        val json = JSONObject(response.body)
        val deviceCode = json.optString("device_code")
        val userCode = json.optString("user_code")
        val verification = json.optString("verification_uri_complete").ifBlank { json.optString("verification_uri") }
        if (deviceCode.isBlank() || userCode.isBlank() || !allowedVerification(verification)) {
            throw IllegalStateException("登录服务没有返回可用的设备码。")
        }
        val interval = json.optLong("interval", 5L).coerceAtLeast(5L) * 1000L
        return DeviceLogin(deviceCode, userCode, verification, interval)
    }

    fun pollLogin(context: Context, deviceCode: String): String {
        val response = postForm(
            TokenUrl,
            mapOf(
                "grant_type" to DeviceGrant,
                "client_id" to ClientId,
                "device_code" to deviceCode,
            ),
        )
        if (response.status in 200..299) {
            saveTokens(context, JSONObject(response.body))
            return "linked"
        }
        val error = runCatching { JSONObject(response.body).optString("error") }.getOrDefault("")
        return when (error) {
            "authorization_pending", "slow_down" -> "pending"
            "access_denied", "authorization_denied" -> "denied"
            "expired_token" -> "expired"
            else -> throw IllegalStateException("登录没有完成（${response.status}）")
        }
    }

    fun completeText(context: Context, prompt: String): String {
        val version = clientVersion()
        val access = accessToken(context)
        val models = listOf("grok-4.7", "grok-4.5")
        var lastError: Exception? = null
        for (model in models) {
            val body = JSONObject()
                .put("model", model)
                .put("input", prompt)
                .put("stream", false)
            val response = postJson(Proxy, body, access, version)
            if (response.status == 404 || response.body.contains("model", ignoreCase = true) && response.status !in 200..299) {
                lastError = IllegalStateException("HTTP ${response.status}")
                continue
            }
            if (response.status !in 200..299) {
                throw IllegalStateException("Grok 返回 ${response.status}")
            }
            return extractReply(response.body).ifBlank { response.body }
        }
        throw lastError ?: IllegalStateException("Grok 没有可用模型")
    }

    fun verifyProof(context: Context, code: String, subject: ProofSubject, bitmap: Bitmap): ProofVerdict {
        val prompt = """
            Evaluate this proof check.
            Required code: $code
            ${subject.instruction}
            The required code must be visible in the photo itself, handwritten or displayed on another device. Do not count the prompt text as code visibility.
            challenge_satisfied should be true when both the required code and required subject are visible.
            Return JSON only with code_matches, required_subject_visible, challenge_satisfied, confidence, verdict, reason.
            Write reason in Simplified Chinese.
            verdict must be PASSED only if code_matches, required_subject_visible, and challenge_satisfied are all true.
        """.trimIndent()
        val image = bitmap.scaledForUpload().toJpegBase64()
        val version = clientVersion()
        val access = accessToken(context)
        val content = JSONArray()
            .put(JSONObject().put("type", "input_text").put("text", prompt))
            .put(JSONObject().put("type", "input_image").put("image_url", "data:image/jpeg;base64,$image"))
        val input = JSONArray().put(
            JSONObject().put("role", "user").put("content", content),
        )
        var lastStatus = 0
        for (model in listOf("grok-4.7", "grok-4.5")) {
            val body = JSONObject().put("model", model).put("input", input).put("stream", false)
            val response = postJson(Proxy, body, access, version)
            lastStatus = response.status
            if (response.status == 404) continue
            if (response.status !in 200..299) {
                throw IllegalStateException("Grok 返回 ${response.status}")
            }
            return parseProofVerdict(extractReply(response.body).ifBlank { response.body })
        }
        throw IllegalStateException("Grok 没有接受这张照片（$lastStatus）")
    }

    private fun accessToken(context: Context): String {
        val store = prefs(context)
        val expiry = store.getLong(ExpiresAt, 0L)
        val current = store.getString(Access, null).orEmpty()
        if (current.isNotBlank() && expiry - System.currentTimeMillis() > 120_000L) return current
        val refresh = store.getString(Refresh, null).orEmpty()
        if (refresh.isBlank()) throw IllegalStateException("还没有登录 Grok。")
        val response = postForm(
            TokenUrl,
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to refresh,
                "client_id" to ClientId,
            ),
        )
        if (response.status !in 200..299) throw IllegalStateException("刷新登录失败（${response.status}）")
        return saveTokens(context, JSONObject(response.body))
    }

    private fun saveTokens(context: Context, json: JSONObject): String {
        val access = json.optString("access_token")
        if (access.isBlank()) throw IllegalStateException("登录响应里没有访问令牌。")
        val refresh = json.optString("refresh_token").ifBlank { prefs(context).getString(Refresh, null).orEmpty() }
        val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
        prefs(context).edit()
            .putString(Access, access)
            .putString(Refresh, refresh)
            .putLong(ExpiresAt, System.currentTimeMillis() + expiresIn * 1000L)
            .apply()
        return access
    }

    private fun prefs(context: Context) = EncryptedSharedPreferences.create(
        context.applicationContext,
        Prefs,
        MasterKey.Builder(context.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    private fun clientVersion(): String {
        return try {
            val response = get(URL("https://x.ai/cli/stable"))
            val text = response.body.trim()
            if (response.status in 200..299 && text.matches(Regex("""\d+\.\d+\.\d+"""))) text else FallbackVersion
        } catch (_: Exception) {
            FallbackVersion
        }
    }

    private fun allowedVerification(value: String): Boolean {
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return false
        return uri.scheme == "https" && (uri.host == "accounts.x.ai" || uri.host == "auth.x.ai")
    }

    private data class HttpResult(val status: Int, val body: String)

    private fun postForm(url: String, fields: Map<String, String>): HttpResult {
        val encoded = fields.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
        }
        return send(url, "POST", encoded.toByteArray(), "application/x-www-form-urlencoded", emptyMap())
    }

    private fun postJson(url: String, body: JSONObject, access: String, version: String): HttpResult =
        send(
            url,
            "POST",
            body.toString().toByteArray(Charsets.UTF_8),
            "application/json",
            mapOf(
                "Authorization" to "Bearer $access",
                "X-XAI-Token-Auth" to "xai-grok-cli",
                "x-grok-client-identifier" to "grok-shell",
                "x-grok-client-version" to version,
                "User-Agent" to "grok-shell/$version",
            ),
        )

    private fun get(url: URL): HttpResult = send(url.toString(), "GET", null, null, emptyMap())

    private fun send(
        url: String,
        method: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
    ): HttpResult {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Accept", "application/json")
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
            if (body != null) {
                doOutput = true
            }
        }
        return try {
            if (body != null) connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            HttpResult(status, text)
        } finally {
            connection.disconnect()
        }
    }

    private fun extractReply(raw: String): String {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return ""
        root.optString("output_text").takeIf { it.isNotBlank() }?.let { return it }
        val output = root.optJSONArray("output")
        if (output != null) {
            val texts = mutableListOf<String>()
            for (index in 0 until output.length()) {
                val content = output.optJSONObject(index)?.optJSONArray("content") ?: continue
                for (partIndex in 0 until content.length()) {
                    val text = content.optJSONObject(partIndex)?.optString("text").orEmpty()
                    if (text.isNotBlank()) texts += text
                }
            }
            if (texts.isNotEmpty()) return texts.joinToString("")
        }
        return root.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
            .orEmpty()
    }
}

private fun Bitmap.scaledForUpload(): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= 1024) return this
    val scale = 1024f / longest
    return Bitmap.createScaledBitmap(this, (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), true)
}

private fun Bitmap.toJpegBase64(): String {
    val output = ByteArrayOutputStream()
    compress(Bitmap.CompressFormat.JPEG, 82, output)
    return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
}

internal fun parseProofVerdict(text: String): ProofVerdict {
    val cleaned = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    val start = cleaned.indexOf('{')
    val end = cleaned.lastIndexOf('}')
    val json = if (start >= 0 && end > start) JSONObject(cleaned.substring(start, end + 1)) else JSONObject(cleaned)
    val verdict = json.optString("verdict", "FAILED").uppercase()
    return ProofVerdict(
        passed = verdict == "PASSED" || verdict == "PASS",
        confidence = json.optDouble("confidence", 0.0).coerceIn(0.0, 1.0),
        reason = json.optString("reason", "没有返回原因。"),
    )
}
