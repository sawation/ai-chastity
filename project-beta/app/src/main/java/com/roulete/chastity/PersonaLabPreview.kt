package com.roulete.chastity

import org.json.JSONArray
import org.json.JSONObject

internal data class LabRequestPreview(
    val role: LabVersion, val request: JSONObject, val diagnostics: DialoguePromptDiagnostics, val revision: LabPreviewRevision,
) {
    /** This exports only the validated application body, never headers or hidden service instructions. */
    fun json(): JSONObject {
        val instructions = request.getString("instructions")
        var offset = 0
        val sections = diagnostics.inspectedSections.filterNot { it.kind in setOf(PromptSectionKind.CurrentInput, PromptSectionKind.History) }.mapIndexed { index, part ->
            val exact = instructions.substring(offset, offset + part.characters)
            offset += part.characters
            JSONObject().put("order", index + 1).put("kind", part.kind.name).put("source", part.name)
                .put("characters", part.characters).put("sha256", dialogueFingerprint(exact))
        }
        check(offset == instructions.length)
        return JSONObject().put("mode", "offline-no-dispatch").put("role", role.label).put("roleVersion", role.id.toString())
            .put("revision", revision.json()).put("inputLimit", diagnostics.inputTokenBudget)
            .put("outputReserve", diagnostics.outputTokenReserve).put("inputEstimate", diagnostics.estimatedInputTokens)
            .put("personaIntegrity", diagnostics.personaManifest?.json()).put("actualUsage", JSONObject.NULL).put("sections", JSONArray(sections))
            .put("skipped", JSONArray(diagnostics.skippedSections.map { JSONObject().put("source", it.name).put("reason", it.reason) }))
            .put("sourceChoices", JSONArray(diagnostics.sourceChoices.map { JSONObject().put("source", it.name).put("reason", it.reason) }))
            .put("request", request)
    }
}

internal fun labPreviewRevision(bytes: ByteArray, body: JSONObject): LabPreviewRevision {
    val input = body.getJSONArray("input")
    val sentHistory = JSONArray(List(input.length() - 1) { input.getJSONObject(it) })
    val config = JSONArray().put(body.getString("model")).put(body.optJSONObject("reasoning")?.optString("effort").orEmpty())
    return LabPreviewRevision(dialogueFingerprint(bytes), dialogueFingerprint(sentHistory.toString()),
        dialogueFingerprint(body.getString("instructions")), dialogueFingerprint(input.getJSONObject(input.length() - 1).toString()),
        dialogueFingerprint(config.toString()))
}

internal fun previewPrompt(chat: UnifiedChat, input: String, history: List<DialogueV2Turn>, role: LabVersion, settings: LabSettings): LabRequestPreview {
    require(input.length <= DialogueV2InputLimit && LabText.accepts(input) && DialogueTextBoundary.acceptsUserText(input)) {
        "请输入普通聊天文字。"
    }
    val prompt = chat.experimentPrompt(input, history, role.role(), settings)
    val bytes = SiwcResponses.dialogueBody(settings.model, settings.effort, prompt)
    val wire = labWire(bytes, settings)
    return LabRequestPreview(role, wire, prompt.diagnostics, labPreviewRevision(bytes, wire))
}
