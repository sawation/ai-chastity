package com.roulete.chastity

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader

internal class SiwcIncompleteResponse : IllegalStateException("ChatGPT 生成的回复未完成，请重试。")
internal class SiwcEmptyResponse : IllegalStateException("ChatGPT 没有返回可显示的文字。")

internal object SiwcResponses {
    fun text(prompt: String): JSONObject = JSONObject().put("type", "input_text").put("text", prompt)

    fun image(url: String): JSONObject = JSONObject().put("type", "input_image").put("image_url", url)

    fun request(model: String, effort: String, content: JSONArray, instructions: String? = null, history: List<DialogueV2Turn> = emptyList()): JSONObject {
        val message = JSONObject().put("type", "message").put("role", "user").put("content", content)
        val input = JSONArray()
        history.forEach { turn ->
            input.put(JSONObject().put("type", "message").put("role", "user").put("content", turn.user))
            input.put(JSONObject().put("type", "message").put("role", "assistant").put("content", turn.reply))
        }
        return JSONObject()
            .put("model", model)
            .put("store", false)
            .put("stream", true)
            .put("input", input.put(message))
            .apply {
                if (effort.isNotBlank()) put("reasoning", JSONObject().put("effort", effort))
                if (instructions != null) put("instructions", instructions)
            }
    }

    fun dialogueBody(
        model: String,
        effort: String,
        prompt: DialoguePrompt,
        images: List<String> = emptyList(),
    ): ByteArray {
        val content = JSONArray()
        prompt.earlierSummary?.let { content.put(text(it)) }
        content.put(text(prompt.userContent))
        images.forEach { content.put(image(it)) }
        val bytes = request(model, effort, content, instructions = prompt.instructions, history = prompt.nativeHistory)
            .toString().toByteArray(Charsets.UTF_8)
        if (prompt.diagnostics.personaManifest != null) {
            verifyPersonaInstructions(JSONObject(bytes.toString(Charsets.UTF_8)).getString("instructions"), prompt.diagnostics)
        }
        return bytes
    }

    fun dialogueEndpoint(
        model: String,
        effort: String,
        images: () -> List<String> = { emptyList() },
        imageSizes: () -> List<PromptImageSize> = { emptyList() },
        capture: PromptRequestCapture? = null,
        send: suspend (ByteArray) -> String,
    ): DialogueTextEndpoint = object : DialogueTextEndpoint {
        override suspend fun completeText(prompt: String): String =
            error("Unified dialogue requires separate instructions and user content.")

        override suspend fun completePrompt(prompt: DialoguePrompt): String {
            val bytes = dialogueBody(model, effort, prompt, images())
            capture?.prepare(bytes, prompt.diagnostics, imageSizes(), prompt.nativeHistory.map { it.atMillis })
            return try {
                capture?.beforeTransport()
                send(bytes).also { capture?.finish(PromptWireOutcome.Completed) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                capture?.finish(PromptWireOutcome.Cancelled)
                throw cancelled
            } catch (failure: Exception) {
                capture?.finish(PromptWireOutcome.Unfinished)
                throw failure
            }
        }
    }

    fun read(reader: BufferedReader): String = read(reader) { }

    fun read(reader: BufferedReader, onUsage: (PromptUsage?) -> Unit): String = read(reader, onUsage) { _, _ -> }

    fun read(reader: BufferedReader, onUsage: (PromptUsage?) -> Unit, onCompleted: (String, PromptUsage?) -> Unit): String {
        val data = StringBuilder()
        val deltas = StringBuilder()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
            }
            if (line.isNotEmpty() || data.isEmpty()) continue
            val payload = data.toString()
            data.clear()
            if (payload == "[DONE]") break
            val event = JSONObject(payload)
            when (event.optString("type")) {
                "response.output_text.delta" -> deltas.append(event.optString("delta"))
                "response.completed" -> {
                    val response = event.getJSONObject("response")
                    val reply = replyText(response).ifBlank { deltas.toString() }
                    val usage = response.optJSONObject("usage")?.promptUsage()
                    onUsage(usage)
                    if (reply.isBlank()) throw SiwcEmptyResponse()
                    onCompleted(reply, usage)
                    return reply
                }
                "response.failed", "error" -> {
                    val error = event.optJSONObject("response") ?: event
                    error.optJSONObject("usage")?.promptUsage()?.let(onUsage)
                    throw IllegalStateException(failure(null, error))
                }
                "response.incomplete" -> {
                    event.optJSONObject("response")?.optJSONObject("usage")?.promptUsage()?.let(onUsage)
                    throw SiwcIncompleteResponse()
                }
            }
        }
        throw IllegalStateException("ChatGPT 回复连接提前结束，请重试。")
    }

    fun failure(status: Int?, body: JSONObject?): String {
        val error = body?.optJSONObject("error") ?: body
        val resolvedStatus = status ?: when (error?.optString("code")) {
            "subscription_sharing_invalid_user" -> 401
            "subscription_sharing_user_not_eligible" -> 403
            "subscription_sharing_unsupported_capability" -> 400
            "subscription_sharing_usage_limit_exceeded" -> 429
            "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" -> 503
            else -> null
        }
        val base = when (resolvedStatus) {
            401 -> "ChatGPT 授权过期了，请重新登录。"
            402, 429 -> "ChatGPT 额度不可用，或请求太频繁。"
            403 -> "这个 ChatGPT 账号没有允许这次调用。"
            503 -> "ChatGPT 订阅服务暂时不可用，请稍后重试。"
            null -> "ChatGPT 未能完成请求。"
            else -> "ChatGPT 返回 $resolvedStatus"
        }
        val detail = (error?.opt("message") as? String ?: body?.opt("error_description") as? String)
            .orEmpty()
            .replace(Regex("[A-Za-z0-9_\\-]{24,}"), "")
            .take(120)
        return if (detail.isBlank()) base else "$base：$detail"
    }

    private fun replyText(response: JSONObject): String = buildString {
        val output = response.optJSONArray("output") ?: return@buildString
        for (index in 0 until output.length()) {
            val content = output.optJSONObject(index)?.optJSONArray("content") ?: continue
            for (part in 0 until content.length()) {
                val item = content.optJSONObject(part) ?: continue
                when (item.optString("type")) {
                    "output_text" -> append(item.optString("text"))
                    "refusal" -> append(item.optString("refusal"))
                }
            }
        }
    }
}
