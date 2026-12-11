package com.roulete.chastity

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class LabMode(val label: String, val wire: String) { Fixed("连续场景", "fixed-user-turns"), Free("自由实验", "free-input") }
internal enum class LabOrder(val label: String) { RoundFirst("同一轮先跑各角色"), RoleFirst("每个角色先跑完所有轮") }
internal const val LabFreeScene = "FREE"

internal data class LabFreeRound(val input: String, val roles: Set<UUID>, val overrides: LabSettings? = null) {
    init {
        require(roles.isNotEmpty() && input.length <= DialogueV2InputLimit && LabText.accepts(input) && DialogueTextBoundary.acceptsUserText(input)) {
            "请输入普通聊天文字并选择至少一个角色。"
        }
    }
    fun json() = JSONObject().put("input", input).put("roles", JSONArray(roles.map(UUID::toString))).put("settings", overrides?.json())
    companion object {
        fun from(row: JSONObject): LabFreeRound = row.getJSONArray("roles").let { keys ->
            LabFreeRound(row.getString("input"), List(keys.length()) { UUID.fromString(keys.getString(it)) }.toSet(), row.optJSONObject("settings")?.let(LabSettings::from))
        }
    }
}

/** All supported extra sources are snapshots or inert labels. No runtime ERP, tools or live memory writer is available. */
internal data class LabContextOptions(
    val scene: Boolean = false,
    val history: Boolean = true,
    val legacyExamples: Boolean = false,
    val approvedExamples: Boolean = false,
    val expressions: Boolean = false,
    val memory: Boolean = false,
    val business: StudyPractice? = null,
    val state: DialogueRoleTone? = null,
    val earlierSummary: Boolean = false,
    val memoryFacts: List<RoleMemoryFact> = emptyList(),
    val expressionHints: List<DialogueStyleHint> = emptyList(),
    val historyWindow: Int = 20,
    val injection: LabInjection? = null,
    val exampleLimit: Int = 3,
    val preferenceExamples: List<LabPreferenceExample> = emptyList(),
    val styleNote: String? = null,
    val replaceScene: Boolean = false,
    val traceState: Boolean = false,
) {
    init {
        require(memoryFacts.size <= 2 && expressionHints.size <= 3 && historyWindow in 1..20 && exampleLimit in 0..5 &&
            preferenceExamples.size <= 5 && preferenceExamples.distinctBy { it.key }.size == preferenceExamples.size)
        require(!replaceScene || !styleNote.isNullOrBlank()) { "先提供用于替代场景说明的资料。" }
        styleNote?.let(RoleMarkdown::validateExperimentNote)
    }
    fun json() = JSONObject().put("scene", scene).put("history", history).put("legacyExamples", legacyExamples)
        .put("approvedExamples", approvedExamples).put("expressions", expressions).put("memory", memory)
        .put("business", business?.name).put("state", state?.name).put("earlierSummary", earlierSummary)
        .put("memoryFacts", JSONArray(memoryFacts.map { it.name })).put("expressionHints", JSONArray(expressionHints.map { it.name }))
        .put("historyWindow", historyWindow).put("injection", injection?.name).put("styleNote", styleNote).apply {
            if (replaceScene) put("replaceScene", true)
            if (traceState) put("traceState", true)
            if (exampleLimit != 3) put("exampleLimit", exampleLimit)
            if (preferenceExamples.isNotEmpty()) put("preferenceExamples", JSONArray(preferenceExamples.map(LabPreferenceExample::json)))
        }
    companion object {
        fun from(row: JSONObject) = LabContextOptions(row.optBoolean("scene"), row.optBoolean("history", true),
            row.optBoolean("legacyExamples"), row.optBoolean("approvedExamples"), row.optBoolean("expressions"), row.optBoolean("memory"),
            (row.opt("business") as? String)?.let(StudyPractice::valueOf), (row.opt("state") as? String)?.let(DialogueRoleTone::valueOf),
            row.optBoolean("earlierSummary"), row.optJSONArray("memoryFacts").readEnums<RoleMemoryFact>(),
            row.optJSONArray("expressionHints").readEnums<DialogueStyleHint>(), row.optInt("historyWindow", 20),
            (row.opt("injection") as? String)?.let(LabInjection::valueOf), row.optInt("exampleLimit", 3),
            row.optJSONArray("preferenceExamples")?.let { list -> List(list.length()) { LabPreferenceExample.from(list.getJSONObject(it)) } }.orEmpty(),
            row.opt("styleNote") as? String, row.optBoolean("replaceScene"), row.optBoolean("traceState"))
    }
}

private inline fun <reified T : Enum<T>> JSONArray?.readEnums(): List<T> =
    if (this == null) emptyList() else List(length()) { enumValueOf<T>(getString(it)) }

internal data class LabPlanDraft(
    val roles: List<LabVersion>, val scenes: List<LabScene>, val settings: LabSettings,
    val mode: LabMode = LabMode.Fixed, val repeats: Int = 1, val order: LabOrder = LabOrder.RoundFirst,
    val turnLimit: Int = 20, val freeInput: String = "",
    val source: UUID? = null, val clonedRounds: List<LabFreeRound> = emptyList(),
    val collectionId: UUID? = null,
) {
    init { require(repeats in 1..5 && turnLimit in 1..20 && freeInput.length <= DialogueV2InputLimit && LabText.accepts(freeInput)) }
    fun json() = JSONObject().put("roles", JSONArray(roles.map(LabVersion::json))).put("scenes", JSONArray(scenes.map(LabScene::json)))
        .put("settings", settings.json()).put("mode", mode.name).put("repeats", repeats).put("order", order.name)
        .put("turnLimit", turnLimit).put("freeInput", freeInput).put("source", source?.toString()).put("collectionId", collectionId?.toString())
        .apply { if (clonedRounds.isNotEmpty()) put("clonedRounds", JSONArray(clonedRounds.map(LabFreeRound::json))) }
    companion object {
        fun from(row: JSONObject): LabPlanDraft {
            val roles = row.getJSONArray("roles")
            val scenes = row.getJSONArray("scenes")
            return LabPlanDraft(List(roles.length()) { LabVersion.from(roles.getJSONObject(it)) },
                List(scenes.length()) { LabScene.from(scenes.getJSONObject(it)) }, LabSettings.from(row.getJSONObject("settings")),
                LabMode.valueOf(row.getString("mode")), row.getInt("repeats"), LabOrder.valueOf(row.getString("order")),
                row.optInt("turnLimit", 20), row.optString("freeInput"), (row.opt("source") as? String)?.let(UUID::fromString),
                row.optJSONArray("clonedRounds")?.let { list -> List(list.length()) { LabFreeRound.from(list.getJSONObject(it)) } }.orEmpty(),
                (row.opt("collectionId") as? String)?.let(UUID::fromString))
        }
    }
}

internal data class LabPreviewRevision(val request: String, val history: String, val instructions: String? = null,
    val current: String? = null, val model: String? = null) {
    fun json() = JSONObject().put("request", request).put("history", history).put("instructions", instructions)
        .put("current", current).put("model", model)
    companion object { fun from(row: JSONObject) = LabPreviewRevision(row.getString("request"), row.getString("history"),
        row.opt("instructions") as? String, row.opt("current") as? String, row.opt("model") as? String) }
}

internal data class LabWireRevision(val preview: LabPreviewRevision?, val sent: LabPreviewRevision) {
    val changed get() = preview != null && preview != sent
    val changedSections get() = preview?.let { before -> buildList {
        if (before.history != sent.history) add("已发送历史")
        if (before.instructions != sent.instructions) add("指令／上下文")
        if (before.current != sent.current) add("当前输入")
        if (before.model != sent.model) add("模型／推理")
        if (changed && isEmpty()) add("请求字节")
    } }.orEmpty()
    fun json() = JSONObject().put("preview", preview?.json()).put("sent", sent.json()).put("changed", changed)
        .put("changedSections", JSONArray(changedSections))
    companion object { fun from(row: JSONObject) = LabWireRevision(row.optJSONObject("preview")?.let(LabPreviewRevision::from), LabPreviewRevision.from(row.getJSONObject("sent"))) }
}
