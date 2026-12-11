package com.roulete.chastity

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
            check(parts.length() == 1 || (parts.length() == 2 && settings.context?.earlierSummary == true))
            List(parts.length()) { partIndex ->
                val part = parts.getJSONObject(partIndex)
                check(part.keys().asSequence().toSet() == setOf("type", "text") && part.getString("type") == "input_text")
                part.get("text") as String
            }.joinToString("\n")
        } else item.get("content") as String
        check(LabText.accepts(text)) { "消息含无法保存的内容" }
    }
    // Every field, type and nested entry was allowlisted. Use the original parsed wire structure.
    return body
}

internal class PersonaLabRunner(private val repository: PersonaLabRepository, private val chat: UnifiedChat) {
    fun preview(run: LabExperiment, slot: LabSlot): LabRequestPreview {
        require(slot.original() in run.allowedSlots) { "此轮不在当前实验范围内。" }
        return previewPrompt(chat, run.input(slot), history(run, slot).map { it.second }, run.persona(slot), run.settingsFor(slot))
    }

    private fun history(run: LabExperiment, slot: LabSlot) = run.historyFor(slot).map { previous ->
        previous.id to DialogueV2Turn(run.input(previous.slot), listOf(checkNotNull(previous.reply)), atMillis = previous.started)
    }
    /** A saved confirmation is consumed once. This never schedules another turn. */
    suspend fun sendOne(
        ticket: LabSendTicket,
        gate: () -> LabDispatchStep?,
        progress: (LabDispatchStep) -> Unit = {},
        endpoint: (LabSettings, PromptRequestCapture) -> DialogueTextEndpoint,
    ): LabWorkspace {
        fun rejected(step: LabDispatchStep): Nothing {
            runCatching { repository.noteDispatch(ticket.runId, step, ticket) }
            throw LabDispatchRejected(step)
        }
        gate()?.let(::rejected)
        val (run, row) = try {
            repository.claim(ticket)
        } catch (failure: LabDispatchRejected) {
            rejected(failure.step)
        } catch (_: Exception) {
            rejected(LabDispatchStep.StorageFailure)
        }
        progress(LabDispatchStep.Preparing)
        val slot = ticket.slot
        val settings = run.settingsFor(slot)
        val started = System.nanoTime()
        var actualBody: JSONObject? = null
        var wireRevision: LabWireRevision? = null
        var bodyWritten = false
        var boundaryGate: LabDispatchStep? = null
        var terminalObserved = false
        var savedTerminal: LabWorkspace? = null
        var terminalWrite: ((String, ReplyPromptSnapshot) -> Unit)? = null
        var sentHistory: List<UUID>? = null
        val capture = PromptRequestCapture(
            beforeProjection = { bytes ->
                actualBody = labWire(bytes, settings)
                wireRevision = LabWireRevision(ticket.preview, labPreviewRevision(bytes, checkNotNull(actualBody)))
            },
            beforeRequest = { record ->
                boundaryGate = gate()
                boundaryGate?.let { throw LabDispatchRejected(it) }
                repository.recordWire(run.id, row.id, checkNotNull(actualBody), record, wireRevision, sentHistory)
                progress(LabDispatchStep.Connecting)
            },
            onBodyWritten = { bodyWritten = true; progress(LabDispatchStep.AwaitingSse) },
            onStreamCompleted = { reply, snapshot -> terminalWrite?.invoke(reply, snapshot) },
        )
        fun finish(status: LabStatus, step: LabDispatchStep, reply: String? = null, snapshot: ReplyPromptSnapshot? = capture.snapshot,
            requiredTokens: Int? = null, detail: String? = null, clientCancelled: Boolean = false) = repository.finish(
            run.id, row.id, status, reply, snapshot, ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(0), step, bodyWritten, requiredTokens, detail, clientCancelled,
        )
        fun saveOutput(reply: String, snapshot: ReplyPromptSnapshot): LabWorkspace =
            if (reply.length > 16_384 || !LabText.accepts(reply) || !DialogueTextBoundary.acceptsReply(reply)) {
                finish(LabStatus.Blocked, LabDispatchStep.OutputRejected, LabText.redact(reply).take(16_384), snapshot)
            } else finish(LabStatus.Completed, LabDispatchStep.Completed, reply, snapshot)
        terminalWrite = { reply, snapshot ->
            terminalObserved = true
            savedTerminal = saveOutput(reply, snapshot)
        }
        val prompt = try {
            val localHistory = history(run, slot)
            chat.experimentPrompt(run.input(slot), localHistory.map { it.second }, run.persona(slot).role(), settings).also { built ->
                sentHistory = built.nativeHistory.map { sent -> localHistory.first { it.second === sent }.first }
            }
        } catch (budget: LabBudgetExceeded) {
            return finish(LabStatus.Blocked, LabDispatchStep.BudgetTooSmall, requiredTokens = budget.requiredTokens)
        } catch (invalid: RoleMarkdownException) {
            return finish(LabStatus.Blocked, LabDispatchStep.PromptRejected, detail = invalid.detail)
        } catch (invalid: PersonaConfigurationException) {
            return finish(LabStatus.Blocked, LabDispatchStep.PromptRejected, detail = invalid.asset)
        } catch (_: Exception) {
            return finish(LabStatus.Blocked, LabDispatchStep.PromptRejected)
        }
        val output = try {
            currentCoroutineContext().ensureActive()
            gate()?.let { throw LabDispatchRejected(it) }
            endpoint(settings, capture).completePrompt(prompt).also { currentCoroutineContext().ensureActive() }
        } catch (cancelled: CancellationException) {
            if (!terminalObserved) withContext(NonCancellable) {
                if (actualBody != null || bodyWritten) finish(LabStatus.Uncertain, LabDispatchStep.Incomplete, clientCancelled = true)
                else finish(LabStatus.Cancelled, LabDispatchStep.ClientCancelled, clientCancelled = true)
            }
            throw cancelled
        } catch (rejection: LabDispatchRejected) {
            return finish(LabStatus.Failed, rejection.step)
        } catch (_: SiwcIncompleteResponse) {
            return finish(LabStatus.Failed, LabDispatchStep.ProviderIncomplete)
        } catch (_: SiwcEmptyResponse) {
            return finish(LabStatus.Blocked, LabDispatchStep.OutputRejected)
        } catch (invalid: PersonaConfigurationException) {
            return finish(LabStatus.Blocked, LabDispatchStep.PromptRejected, detail = invalid.asset)
        } catch (_: PromptJournalException) {
            val step = boundaryGate ?: if (actualBody == null) LabDispatchStep.PromptRejected else LabDispatchStep.StorageFailure
            return finish(if (step == LabDispatchStep.PromptRejected) LabStatus.Blocked else LabStatus.Failed, step)
        } catch (_: Exception) {
            if (terminalObserved) return savedTerminal ?: repository.recover()
            val code = capture.snapshot?.httpStatus
            return when {
                code in setOf(400, 403, 404) -> finish(LabStatus.Blocked, LabDispatchStep.ProviderError)
                code != null && code !in 200..299 -> finish(LabStatus.Failed, LabDispatchStep.ProviderError)
                actualBody != null -> finish(LabStatus.Uncertain, LabDispatchStep.Incomplete)
                else -> finish(LabStatus.Blocked, LabDispatchStep.PromptRejected)
            }
        }
        savedTerminal?.let { return it }
        if (gate() != null) return finish(LabStatus.Uncertain, LabDispatchStep.Incomplete)
        val record = capture.snapshot
        if (!bodyWritten || record?.outcome != PromptWireOutcome.Completed || record.httpStatus?.let { it in 200..299 } != true) {
            return finish(LabStatus.Uncertain, LabDispatchStep.Incomplete)
        }
        return saveOutput(output, record)
    }
}
