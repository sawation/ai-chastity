package com.roulete.chastity

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Reserved for a future explicitly supplied interactive turn source. Only fixed scene turns are wired. */
internal fun interface LabTurnSource {
    fun userTurn(scene: LabScene, turn: Int, completed: List<DialogueV2Turn>): String
}

internal fun labWire(bytes: ByteArray, settings: LabSettings): JSONObject {
    val body = JSONObject(bytes.toString(Charsets.UTF_8))
    val fields = setOf("model", "store", "stream", "input", "instructions") + if (settings.effort.isNotBlank()) setOf("reasoning") else emptySet()
    check(body.keys().asSequence().toSet() == fields)
    check(body.getString("model") == settings.model && !body.getBoolean("store") && body.getBoolean("stream"))
    check(LabText.accepts(body.getString("instructions"))) { "角色正文含无法保存的内容" }
    if (settings.effort.isNotBlank()) {
        val reasoning = body.getJSONObject("reasoning")
        check(reasoning.length() == 1 && reasoning.getString("effort") == settings.effort)
    }
    val messages = body.getJSONArray("input")
    check(messages.length() in 1..41 && messages.length() % 2 == 1)
    for (index in 0 until messages.length()) {
        val item = messages.getJSONObject(index)
        check(item.keys().asSequence().toSet() == setOf("type", "role", "content") && item.getString("type") == "message")
        check(item.getString("role") == if (index % 2 == 0) "user" else "assistant")
        val text = if (index == messages.length() - 1) {
            val parts = item.getJSONArray("content")
            check(parts.length() == 1)
            val part = parts.getJSONObject(0)
            check(part.keys().asSequence().toSet() == setOf("type", "text") && part.getString("type") == "input_text")
            part.get("text") as String
        } else item.get("content") as String
        check(LabText.accepts(text)) { "消息含无法保存的内容" }
    }
    // Every field, type and nested entry was allowlisted. Use the original parsed wire structure.
    return body
}

internal class PersonaLabRunner(private val repository: PersonaLabRepository, private val chat: UnifiedChat) {
    private val fixedTurns = LabTurnSource { scene, turn, _ -> scene.turns[turn] }
    /** One invocation always owns at most one turn and never schedules its successor. */
    suspend fun sendOne(
        id: UUID,
        slot: LabSlot,
        retry: Boolean,
        authorizedForeground: () -> Boolean,
        endpoint: (LabSettings, PromptRequestCapture) -> DialogueTextEndpoint,
    ): LabWorkspace {
        check(authorizedForeground()) { "仅可在前台使用已确认的模型手动发送" }
        val (run, row) = repository.claim(id, slot, retry)
        val scene = run.scene(slot)
        val started = System.nanoTime()
        var actualBody: JSONObject? = null
        val capture = PromptRequestCapture(beforeProjection = { bytes -> actualBody = labWire(bytes, run.settings) }, beforeRequest = { record ->
            check(authorizedForeground())
            repository.recordWire(id, row.id, checkNotNull(actualBody), record)
        })
        fun finish(status: LabStatus, reply: String? = null) = repository.finish(id, row.id, status, reply, capture.snapshot,
            ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(0))
        val prompt = try {
            val history = run.completed.filter { it.slot.scene == slot.scene && it.slot.role == slot.role }
                .sortedBy { it.slot.turn }.map { previous ->
                    DialogueV2Turn(scene.turns[previous.slot.turn], listOf(checkNotNull(previous.reply)), atMillis = previous.started)
                }
            check(history.size == slot.turn)
            chat.experimentPrompt(fixedTurns.userTurn(scene, slot.turn, history), history, run.persona(slot).role(), run.settings)
        } catch (_: Exception) {
            return finish(LabStatus.Blocked)
        }
        val output = try {
            currentCoroutineContext().ensureActive()
            check(authorizedForeground())
            endpoint(run.settings, capture).completePrompt(prompt).also { currentCoroutineContext().ensureActive() }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { finish(LabStatus.Uncertain) }
            throw cancelled
        } catch (_: Exception) {
            val code = capture.snapshot?.httpStatus
            return finish(when {
                code in setOf(400, 403, 404) -> LabStatus.Blocked
                code != null && code !in 200..299 -> LabStatus.Failed
                actualBody != null -> LabStatus.Uncertain
                else -> LabStatus.Blocked
            })
        }
        if (!authorizedForeground()) return finish(LabStatus.Uncertain)
        val record = capture.snapshot
        if (record?.outcome != PromptWireOutcome.Completed || record.httpStatus?.let { it in 200..299 } != true) {
            return finish(LabStatus.Uncertain)
        }
        if (output.length > 16_384 || !LabText.accepts(output) || !DialogueTextBoundary.acceptsReply(output)) {
            return finish(LabStatus.Blocked, LabText.redact(output).take(16_384))
        }
        return finish(LabStatus.Completed, output)
    }
}
