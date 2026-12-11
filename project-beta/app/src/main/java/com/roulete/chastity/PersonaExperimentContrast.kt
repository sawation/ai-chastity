package com.roulete.chastity

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class LabDimension(val label: String) {
    Persona("角色版本"), Arms("对照组数量／排序"), Model("模型"), Effort("推理"), Budget("输入预算"),
    ExampleLimit("例句数量"), ExampleSelection("人工例句选择"), ExampleOptIn("人工例句开关"), BuiltinExamples("内置例句开关"),
    Injection("完整／动态"), HistoryEnabled("历史开关"), HistoryLength("历史长度"), Summary("较早摘录"),
    SceneGuidance("场景说明"), StyleNote("自定义附加风格资料"), Memory("已授权记忆"), Expressions("已授权表达"), Tone("模拟语气"), TraceState("实际对话状态"), Study("普通练习"),
    Mode("实验模式"), Scenes("场景与用户输入"), Repeats("独立重复次数"), Order("执行顺序"),
    FreeSettings("自由轮覆盖结构／目标分支"), Pilot("R01 前置配置"), Collection("集合版本"),
}

internal data class LabContrast(val changes: Set<LabDimension>) {
    val label: String get() = when (changes.size) {
        0 -> "配置相同"
        1 -> "单变量 · ${changes.single().label}"
        else -> "混合变量 · ${changes.joinToString("、") { it.label }}"
    }
}

private fun MutableSet<LabDimension>.settingsDiff(before: LabSettings, after: LabSettings) {
    val left = before.context ?: LabContextOptions(legacyExamples = before.examples)
    val right = after.context ?: LabContextOptions(legacyExamples = after.examples)
    if (before.model != after.model) add(LabDimension.Model)
    if (before.effort != after.effort) add(LabDimension.Effort)
    if (before.tokens != after.tokens) add(LabDimension.Budget)
    if (left.exampleLimit != right.exampleLimit) add(LabDimension.ExampleLimit)
    if (left.preferenceExamples != right.preferenceExamples) add(LabDimension.ExampleSelection)
    if (left.approvedExamples != right.approvedExamples) add(LabDimension.ExampleOptIn)
    if (left.legacyExamples != right.legacyExamples) add(LabDimension.BuiltinExamples)
    if (left.injection != right.injection) add(LabDimension.Injection)
    if (left.history != right.history) add(LabDimension.HistoryEnabled)
    if (left.historyWindow != right.historyWindow) add(LabDimension.HistoryLength)
    if (left.earlierSummary != right.earlierSummary) add(LabDimension.Summary)
    if (left.scene != right.scene || left.replaceScene != right.replaceScene) add(LabDimension.SceneGuidance)
    if (left.styleNote != right.styleNote) add(LabDimension.StyleNote)
    if (left.memory != right.memory || left.memoryFacts != right.memoryFacts) add(LabDimension.Memory)
    if (left.expressions != right.expressions || left.expressionHints != right.expressionHints) add(LabDimension.Expressions)
    if (left.state != right.state) add(LabDimension.Tone)
    if (left.traceState != right.traceState) add(LabDimension.TraceState)
    if (left.business != right.business) add(LabDimension.Study)
}

internal fun contrastLab(source: LabExperiment, target: LabPlanDraft): LabContrast {
    fun roles(rows: List<LabVersion>) = rows.map { it.id to it.checkedManifest().content }
    fun targets(round: LabFreeRound, roles: List<LabVersion>) = round.roles.map { id -> roles.indexOfFirst { it.id == id } }.sorted()
    val nextRoles = roles(target.roles)
    val priorRoles = roles(source.roles)
    val nextScenes = if (target.mode == LabMode.Fixed) target.scenes.map { it.copy(turns = it.turns.take(target.turnLimit)) } else emptyList()
    val nextRounds = if (target.mode != LabMode.Free) emptyList() else target.clonedRounds.ifEmpty {
        if (target.freeInput.isNotBlank() && target.roles.isNotEmpty()) listOf(LabFreeRound(target.freeInput, target.roles.map(LabVersion::id).toSet()))
        else emptyList()
    }
    val nextPilot = nextScenes.size > 1 && nextRoles.size == 3 && nextScenes.any { it.id == "R01" && it.turns.size == 4 }
    return LabContrast(buildSet {
        if (source.collection?.id != target.collectionId) add(LabDimension.Collection)
        val changedArms = priorRoles.zip(nextRoles).count { (before, after) -> before != after }
        if (changedArms > 0 && priorRoles.toSet() != nextRoles.toSet()) add(LabDimension.Persona)
        if (priorRoles.size != nextRoles.size || changedArms > 1) add(LabDimension.Arms)
        settingsDiff(source.settings, target.settings)
        if (source.mode != target.mode) add(LabDimension.Mode)
        if (source.scenes != nextScenes || source.freeRounds.map(LabFreeRound::input) != nextRounds.map(LabFreeRound::input)) add(LabDimension.Scenes)
        if (source.repeats != target.repeats) add(LabDimension.Repeats)
        if (source.order != target.order) add(LabDimension.Order)
        if (source.pilot != nextPilot) add(LabDimension.Pilot)
        source.freeRounds.zip(nextRounds).forEach { (left, right) ->
            if (targets(left, source.roles) != targets(right, target.roles) || (left.overrides == null) != (right.overrides == null)) {
                add(LabDimension.FreeSettings)
            }
            if (left.overrides != null || right.overrides != null) {
                settingsDiff(left.overrides ?: source.settings, right.overrides ?: target.settings)
            }
        }
    })
}

internal data class LabCloneLink(val source: UUID, val changes: Set<LabDimension>) {
    fun json() = JSONObject().put("source", source.toString()).put("changes", JSONArray(changes.map(LabDimension::name)))
    companion object {
        fun from(row: JSONObject): LabCloneLink {
            val list = row.getJSONArray("changes")
            return LabCloneLink(UUID.fromString(row.getString("source")), (0 until list.length()).map { LabDimension.valueOf(list.getString(it)) }.toSet())
        }
    }
}

internal fun LabExperiment.comparisonDraft() = editableDraft().copy(source = id, clonedRounds = freeRounds)
