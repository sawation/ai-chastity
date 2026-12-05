package com.roulete.chastity

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.random.Random

internal object NovelAi {
    private val client = OkHttpClient.Builder()
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun generate(context: Context, scene: ScenePrompt): ByteArray {
        val quota = RurikoStore.quota(context)
        if (!quota.allowSpend) throw IllegalStateException("先在角色页确认会使用 NovelAI 额度。")
        val token = RurikoStore.token(context)
        if (token.isBlank()) throw IllegalStateException("还没有填写 NovelAI 令牌。")
        val today = LocalDate.now().toString()
        val used = if (quota.day == today) quota.used else 0
        if (used >= quota.limit) throw IllegalStateException("今天的生图次数已经用完。")
        val now = System.currentTimeMillis()
        if (quota.lastAt > 0L && now - quota.lastAt < quota.intervalSec * 1000L) {
            throw IllegalStateException("离上次生图太近，等一会儿再画。")
        }
        val pack = RurikoStore.snapshot(context)
        val inherited = if (scene.mode == "continue_scene") {
            runCatching { JSONObject(pack.memoryVisual).optString("tags") }.getOrDefault("")
        } else {
            ""
        }
        val positive = RurikoLogic.mergePositive(pack.appearance, pack.style, inherited, RurikoLogic.dynamicTags(scene))
        if (positive.isBlank()) throw IllegalStateException("还没有可以画的提示词。先写外貌，或让她给出画面。")
        val negative = pack.negative
        val model = quota.model
        val seed = Random.nextInt(1, Int.MAX_VALUE)
        val parameters = JSONObject()
            .put("params_version", 3)
            .put("width", 832)
            .put("height", 1216)
            .put("scale", 5)
            .put("sampler", "k_euler_ancestral")
            .put("steps", 23)
            .put("n_samples", 1)
            .put("ucPreset", 0)
            .put("qualityToggle", true)
            .put("sm", false)
            .put("sm_dyn", false)
            .put("dynamic_thresholding", false)
            .put("controlnet_strength", 1)
            .put("legacy", false)
            .put("add_original_image", false)
            .put("cfg_rescale", 0)
            .put("noise_schedule", "karras")
            .put("seed", seed)
            .put("negative_prompt", negative)
        if (model.startsWith("nai-diffusion-4")) {
            parameters
                .put("v4_prompt", captionBlock(positive))
                .put("v4_negative_prompt", captionBlock(negative).put("legacy_uc", false))
        }
        val body = JSONObject()
            .put("input", positive)
            .put("model", model)
            .put("action", "generate")
            .put("parameters", parameters)
        val request = Request.Builder()
            .url("https://image.novelai.net/ai/generate-image")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/zip, application/json")
            .post(body.toString().toRequestBody(jsonType))
            .build()
        client.newCall(request).execute().use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) throw IllegalStateException(failure(response.code, bytes))
            val image = extractPng(bytes)
            RurikoStore.saveQuota(context, quota.copy(used = used + 1, day = today, lastAt = now))
            RurikoStore.saveVisual(context, scene)
            return image
        }
    }

    fun saveImage(context: Context, bytes: ByteArray): String {
        val dir = java.io.File(context.filesDir, "ruriko-images").apply { mkdirs() }
        val file = java.io.File(dir, "${System.currentTimeMillis()}.png")
        file.writeBytes(bytes)
        return file.absolutePath
    }

    private fun captionBlock(text: String): JSONObject =
        JSONObject()
            .put("caption", JSONObject().put("base_caption", text).put("char_captions", JSONArray()))
            .put("use_coords", false)
            .put("use_order", true)

    private fun extractPng(bytes: ByteArray): ByteArray {
        if (bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) return bytes
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.substringAfterLast('.').equals("png", true)) {
                    return zip.readBytes()
                }
                entry = zip.nextEntry
            }
        }
        throw IllegalStateException("NovelAI 没有返回图片。")
    }

    private fun failure(status: Int, body: ByteArray): String {
        val detail = runCatching { JSONObject(String(body)).optString("message") }.getOrDefault("").take(80)
        val base = when (status) {
            401 -> "NovelAI 令牌无效。"
            402 -> "NovelAI 额度不够。"
            429 -> "NovelAI 请求太频繁。"
            else -> "NovelAI 返回 $status。"
        }
        return if (detail.isBlank()) base else "$base$detail"
    }
}
