package com.roulete.chastity

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val PersonaLabImportLimit = 256 * 1024
internal const val LabStoreLimit = 32L * 1024 * 1024

internal object LabText {
    private val sensitive = Regex(
        """(?i)\bbearer\s+[^\s，。]+|\b(?:authorization|cookie|set-cookie|api[_ -]?key|access[_ -]?token|refresh[_ -]?token|password|client[_ -]?secret)\s*[:=]|(?:密钥|口令|凭据|密码)\s*[:：=]|(?:sk-proj-|ghp_|gho_|github_pat_)[A-Za-z0-9_-]+|eyJ[A-Za-z0-9_-]+\.|data:[^\s]+|-----BEGIN|[A-Za-z0-9+/_=-]{36,}""",
    )

    fun redact(text: String): String = text.splitToSequence('\n').joinToString("\n") { line ->
        val normalized = java.text.Normalizer.normalize(line, java.text.Normalizer.Form.NFKC)
            .filterNot { Character.getType(it) == Character.FORMAT.toInt() }
        if (sensitive.containsMatchIn(normalized)) "〔敏感行已隐藏〕" else line
    }

    fun accepts(text: String) = redact(text) == text && text.none { it.isISOControl() && it !in "\n\r\t" }
}

internal fun retiredLabLabel(label: String) = Regex("^(A1|B1|C1)(?:$|[-_ ·])").containsMatchIn(label)

internal data class LabVersion(val id: UUID, val label: String, val pack: SafeRolePack,
    val archived: Boolean = retiredLabLabel(label),
    val exactSource: Boolean = false,
    val at: Long = 0,
    val origin: PersonaOrigin = PersonaOrigin.PreviousLab,
    val parent: UUID? = null,
    val notes: String = "",
    val importedFrom: UUID? = null,
    val importedSource: PersonaImportSource? = null,
    val manifest: PersonaManifest? = null,
    val builtIn: Boolean = false,
    val retiredLegacy: Boolean = retiredLabLabel(label),
) {
    init {
        require(label.isNotBlank() && label.length <= 64 && LabText.accepts(label)) { "角色名称无效" }
        require(notes.length <= 800 && LabText.accepts(notes)) { "版本说明过长或含敏感内容。" }
    }
    fun role(legacy: Boolean = false): SafeRoleVersion {
        val check = checkedManifest()
        val pinned = !legacy && manifest != null && check.modules.size == RurikoSkillRouter.requiredModules.size &&
            pack.lines.isEmpty() && pack.styles.isEmpty()
        if (pinned) {
            val duplicates = preflight(check)
            if (duplicates.isNotEmpty()) throw RoleMarkdownException(duplicates.joinToString("\n"))
        }
        return SafeRoleVersion(id, at, pack, exactSource, if (pinned || exactSource) check else null)
    }
    fun json() = JSONObject().put("id", id.toString()).put("label", label).put("pack", pack.packageJson())
        .put("archived", archived).put("exactSource", exactSource).apply {
            if (at != 0L) put("at", at)
            if (origin != PersonaOrigin.PreviousLab) put("origin", origin.name)
            if (notes.isNotEmpty()) put("notes", notes)
            put("parent", parent?.toString()).put("importedFrom", importedFrom?.toString()).put("integrity", manifest?.json())
            put("importedSource", importedSource?.json())
            if (builtIn) put("builtIn", true)
            if (retiredLegacy != retiredLabLabel(label)) put("retiredLegacy", retiredLegacy)
        }
    companion object {
        fun from(row: JSONObject): LabVersion {
            val parsed = LabVersion(row.uuid("id"), row.getString("label"), SafeRolePack.fromJson(row.getJSONObject("pack")))
            return parsed.copy(archived = row.optBoolean("archived", parsed.archived), exactSource = row.optBoolean("exactSource"),
                at = row.optLong("at"), origin = (row.opt("origin") as? String)?.let(PersonaOrigin::valueOf) ?: PersonaOrigin.PreviousLab,
                parent = (row.opt("parent") as? String)?.let(UUID::fromString), notes = row.optString("notes"),
                importedFrom = (row.opt("importedFrom") as? String)?.let(UUID::fromString),
                importedSource = row.optJSONObject("importedSource")?.let(PersonaImportSource::from),
                manifest = row.optJSONObject("integrity")?.let(PersonaManifest::from), builtIn = row.optBoolean("builtIn"),
                retiredLegacy = row.optBoolean("retiredLegacy", parsed.retiredLegacy))
        }
    }
}

internal data class LabScene(val id: String, val label: String, val turns: List<String>) {
    init {
        require(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,39}").matches(id)) { "场景 ID 无效" }
        require(label.isNotBlank() && label.length <= 120 && LabText.accepts(label)) { "$id 场景名称无效" }
        require(turns.size in 1..20) { "$id 须有 1–20 个固定用户轮次" }
        turns.forEachIndexed { index, text ->
            require(text.length <= DialogueV2InputLimit && LabText.accepts(text) && DialogueTextBoundary.acceptsUserText(text)) {
                "$id 第 ${index + 1} 轮不是可用的普通实验文字"
            }
        }
    }
    fun json() = JSONObject().put("scene", id).put("label", label).put("user_turns", JSONArray(turns))
    companion object {
        fun from(row: JSONObject): LabScene {
            val id = (row.opt("scene") as? String) ?: row.getString("scene_id")
            val labels = row.opt("labels")
            val label = row.opt("label") as? String ?: when (labels) {
                is JSONArray -> labels.strings().joinToString(" · ").ifBlank { id }
                is String -> labels
                else -> id
            }
            return LabScene(id, label, row.getJSONArray("user_turns").strings())
        }
    }
}

internal fun parseLabScenes(raw: String): List<LabScene> {
    require(raw.toByteArray().size <= PersonaLabImportLimit)
    val start = raw.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    val rows = when {
        start.startsWith("[") -> JSONArray(start).objects()
        start.startsWith("{") -> {
            // JSONObject accepts trailing content, so a single object is parsed strictly at EOF.
            val parser = org.json.JSONTokener(start)
            val first = parser.nextValue() as JSONObject
            if (parser.nextClean() == '\u0000') first.optJSONArray("scenes")?.objects() ?: listOf(first)
            else start.lineSequence().filter(String::isNotBlank).map { line ->
                val item = org.json.JSONTokener(line)
                (item.nextValue() as JSONObject).also { require(item.nextClean() == '\u0000') }
            }.toList()
        }
        else -> throw IllegalArgumentException("请选择固定场景的 JSON 或 JSONL")
    }
    require(rows.size in 1..24) { "每次可导入 1–24 个场景" }
    return rows.map(LabScene::from).also { require(it.map(LabScene::id).distinct().size == it.size) { "场景 ID 重复" } }
}

internal data class LabSettings(val model: String, val effort: String, val tokens: Int, val examples: Boolean,
    val context: LabContextOptions? = null,
) {
    init {
        require(model.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) && LabText.accepts(model))
        require(effort in setOf("", "none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"))
        require(tokens in 2000..32000)
    }
    fun json() = JSONObject().put("model", model).put("effort", effort).put("tokens", tokens).put("examples", examples).put("context", context?.json())
    companion object { fun from(row: JSONObject) = LabSettings(row.getString("model"), row.getString("effort"), row.getInt("tokens"), row.getBoolean("examples"), row.optJSONObject("context")?.let(LabContextOptions::from)) }
}

internal data class LabSlot(val role: UUID, val scene: String, val turn: Int, val repeat: Int = 0, val generation: Int = 0) {
    fun original() = copy(generation = 0)
    fun json() = JSONObject().put("role", role.toString()).put("scene", scene).put("turn", turn).put("repeat", repeat).put("generation", generation)
    companion object { fun from(row: JSONObject) = LabSlot(row.uuid("role"), row.getString("scene"), row.getInt("turn"), row.optInt("repeat"), row.optInt("generation")) }
}

internal enum class LabStatus { InFlight, Uncertain, Failed, Blocked, Completed, Cancelled }
internal data class LabAttempt(
    val id: UUID, val slot: LabSlot, val started: Long, val status: LabStatus,
    val request: JSONObject? = null, val snapshot: ReplyPromptSnapshot? = null,
    val reply: String? = null, val elapsed: Long? = null, val bodyWritten: Boolean? = null, val revision: LabWireRevision? = null,
    val step: LabDispatchStep? = null, val clientCancelled: Boolean = false, val retryOf: UUID? = null, val regenerates: UUID? = null,
    val historyAttempts: List<UUID>? = null,
) {
    fun json() = JSONObject().put("id", id.toString()).put("slot", slot.json()).put("started", started).put("status", status.name)
        .put("request", request).put("snapshot", snapshot?.encodePromptSnapshot()).put("reply", reply).put("elapsed", elapsed)
        .put("bodyWritten", bodyWritten).put("revision", revision?.json()).put("step", step?.name)
        .put("retryOf", retryOf?.toString()).put("regenerates", regenerates?.toString()).apply {
            if (clientCancelled) put("clientCancelled", true)
            historyAttempts?.let { put("historyAttempts", JSONArray(it.map(UUID::toString))) }
        }
    companion object {
        fun from(row: JSONObject) = LabAttempt(row.uuid("id"), LabSlot.from(row.getJSONObject("slot")), row.getLong("started"),
            LabStatus.valueOf(row.getString("status")), row.optJSONObject("request"), row.optJSONObject("snapshot")?.decodePromptSnapshot(),
            row.opt("reply") as? String, (row.opt("elapsed") as? Number)?.toLong(), row.opt("bodyWritten") as? Boolean, row.optJSONObject("revision")?.let(LabWireRevision::from),
            (row.opt("step") as? String)?.let(LabDispatchStep::valueOf), row.optBoolean("clientCancelled"),
            (row.opt("retryOf") as? String)?.let(UUID::fromString), (row.opt("regenerates") as? String)?.let(UUID::fromString),
            row.optJSONArray("historyAttempts")?.strings()?.map(UUID::fromString))
    }
}

internal enum class LabRunState { Ready, Paused, Cancelled }
internal data class LabExperiment(
    val id: UUID, val created: Long, val roles: List<LabVersion>, val scenes: List<LabScene>, val settings: LabSettings,
    val pilot: Boolean, val pilotApproved: Boolean = false, val state: LabRunState = LabRunState.Ready,
    val attempts: List<LabAttempt> = emptyList(), val reviews: List<LabHumanReview> = emptyList(),
    val dispatch: LabDispatch? = null,
    val mode: LabMode = LabMode.Fixed, val repeats: Int = 1, val order: LabOrder = LabOrder.RoleFirst,
    val freeRounds: List<LabFreeRound> = emptyList(),
    val previews: Map<LabSlot, LabPreviewRevision> = emptyMap(),
    val selectedReplies: Map<LabSlot, Int> = emptyMap(),
    val contrast: LabCloneLink? = null,
    val collection: LabCollectionRef? = null,
) {
    val allSlots: List<LabSlot> get() {
        if (mode == LabMode.Free) return freeRounds.flatMapIndexed { turn, round ->
            roles.filter { it.id in round.roles }.map { LabSlot(it.id, LabFreeScene, turn) }
        }
        return (0 until repeats).flatMap { repeat -> scenes.flatMap { scene ->
            if (order == LabOrder.RoundFirst) scene.turns.indices.flatMap { turn -> roles.map { LabSlot(it.id, scene.id, turn, repeat) } }
            else roles.flatMap { role -> scene.turns.indices.map { LabSlot(role.id, scene.id, it, repeat) } }
        } }
    }
    val allowedSlots get() = allSlots.filter { !pilot || pilotApproved || (it.scene == "R01" && it.repeat == 0) }
    val completed get() = attempts.filter { it.status == LabStatus.Completed }
    val completedRounds get() = completed.filter { it.slot.generation == 0 }
    val next get() = allowedSlots.firstOrNull { slot -> completedRounds.none { it.slot == slot } }
    val phaseLabel get() = when {
        state == LabRunState.Cancelled -> "已取消"
        attempts.any { it.status == LabStatus.InFlight } -> "运行中"
        state == LabRunState.Paused -> "已暂停"
        next != null -> "计划已锁定 · 待确认"
        pilot && !pilotApproved -> "待 R01 验收"
        mode == LabMode.Free -> "当前轮次完成 · 可继续输入"
        else -> "已完成"
    }
    fun ready(slot: LabSlot): Boolean = slot in allowedSlots && completedRounds.none { it.slot == slot } &&
        allowedSlots.filter { it.sameLane(slot) && it.turn < slot.turn }.all { item -> completedRounds.any { it.slot == item } }
    fun recentAttempt(slot: LabSlot) = attempts.lastOrNull { it.slot == slot }
    fun persona(slot: LabSlot) = roles.single { it.id == slot.role }
    fun scene(slot: LabSlot) = scenes.single { it.id == slot.scene }
    fun input(slot: LabSlot): String = if (mode == LabMode.Free) freeRounds[slot.turn].input else scene(slot).turns[slot.turn]
    fun settingsFor(slot: LabSlot): LabSettings = if (mode == LabMode.Free) freeRounds[slot.turn].overrides ?: settings else settings
    fun historyFor(slot: LabSlot): List<LabAttempt> = completed.filter { it.slot.sameLane(slot) && it.slot.turn < slot.turn }
        .groupBy { it.slot.turn }.toSortedMap().values.map { versions ->
            val selected = selectedReplies[versions.first().slot.original()]
            versions.firstOrNull { it.slot.generation == selected } ?: versions.minBy { it.slot.generation }
        }
    fun nextRegeneration(base: LabSlot): LabSlot? {
        if (collection?.kind == LabCollectionKind.Holdout || base.generation != 0 || completedRounds.none { it.slot == base }) return null
        val latest = attempts.lastOrNull { it.slot.original() == base && it.slot.generation > 0 }
        return when (latest?.status) {
            null -> base.copy(generation = 1)
            LabStatus.Completed -> base.copy(generation = latest.slot.generation + 1)
            LabStatus.Failed, LabStatus.Uncertain, LabStatus.Cancelled -> latest.slot
            else -> null
        }
    }
    fun editableDraft() = LabPlanDraft(roles, scenes, settings, mode, repeats, order,
        scenes.maxOfOrNull { it.turns.size } ?: 20, collectionId = collection?.id)
    fun json() = JSONObject().put("id", id.toString()).put("created", created)
        .put("mode", mode.wire).put("repeats", repeats).put("order", order.name)
        .put("freeRounds", JSONArray(freeRounds.map(LabFreeRound::json))).put("roles", JSONArray(roles.map(LabVersion::json))).put("scenes", JSONArray(scenes.map(LabScene::json)))
        .put("settings", settings.json()).put("pilot", pilot).put("pilotApproved", pilotApproved).put("state", state.name)
        .put("attempts", JSONArray(attempts.map(LabAttempt::json))).put("humanReviews", JSONArray(reviews.map(LabHumanReview::json)))
        .put("dispatch", dispatch?.json()).put("phase", phaseLabel).put("contrast", contrast?.json()).put("collection", collection?.json())
        .put("previews", JSONArray(previews.map { (slot, proof) -> JSONObject().put("slot", slot.json()).put("proof", proof.json()) }))
        .put("selectedReplies", JSONArray(selectedReplies.map { (slot, generation) -> JSONObject().put("slot", slot.json()).put("generation", generation) }))
    companion object {
        fun from(row: JSONObject) = LabExperiment(row.uuid("id"), row.getLong("created"),
            row.getJSONArray("roles").objects().map(LabVersion::from), row.getJSONArray("scenes").objects().map(LabScene::from),
            LabSettings.from(row.getJSONObject("settings")), row.getBoolean("pilot"), row.getBoolean("pilotApproved"),
            LabRunState.valueOf(row.getString("state")), row.getJSONArray("attempts").objects().map(LabAttempt::from),
            row.getJSONArray("humanReviews").objects().map(LabHumanReview::from), row.optJSONObject("dispatch")?.let(LabDispatch::from),
            LabMode.entries.firstOrNull { it.wire == row.optString("mode") } ?: LabMode.Fixed, row.optInt("repeats", 1),
            row.optString("order").takeIf(String::isNotBlank)?.let(LabOrder::valueOf) ?: LabOrder.RoleFirst,
            row.optJSONArray("freeRounds")?.objects()?.map(LabFreeRound::from).orEmpty(),
            row.optJSONArray("previews")?.objects()?.associate {
                LabSlot.from(it.getJSONObject("slot")) to LabPreviewRevision.from(it.getJSONObject("proof"))
            }.orEmpty(), row.optJSONArray("selectedReplies")?.objects()?.associate {
                LabSlot.from(it.getJSONObject("slot")) to it.getInt("generation")
            }.orEmpty(), row.optJSONObject("contrast")?.let(LabCloneLink::from), row.optJSONObject("collection")?.let(LabCollectionRef::from))
    }
}

private fun LabSlot.sameLane(other: LabSlot) = role == other.role && scene == other.scene && repeat == other.repeat

internal data class LabWorkspace(
    val versions: List<LabVersion> = emptyList(), val scenes: List<LabScene> = emptyList(), val runs: List<LabExperiment> = emptyList(),
    val draft: LabPlanDraft? = null,
    val publications: List<PersonaPublication> = emptyList(),
    val preferences: PreferenceArchive = PreferenceArchive(),
    val collections: List<LabScenarioCollection> = emptyList(),
) {
    fun json() = JSONObject().put("format", 1).put("versions", JSONArray(versions.map(LabVersion::json)))
        .put("scenes", JSONArray(scenes.map(LabScene::json))).put("runs", JSONArray(runs.map(LabExperiment::json))).put("draft", draft?.json())
        .put("publications", JSONArray(publications.map(PersonaPublication::json)))
        .apply {
            if (preferences.records.isNotEmpty()) put("preferences", preferences.json())
            if (collections.isNotEmpty()) put("collections", JSONArray(collections.map(LabScenarioCollection::json)))
        }
    companion object {
        fun from(row: JSONObject): LabWorkspace {
            check(row.getInt("format") == 1)
            return LabWorkspace(row.getJSONArray("versions").objects().map(LabVersion::from),
                row.getJSONArray("scenes").objects().map(LabScene::from), row.getJSONArray("runs").objects().map(LabExperiment::from),
                row.optJSONObject("draft")?.let(LabPlanDraft::from), row.optJSONArray("publications")?.objects()?.map(PersonaPublication::from).orEmpty(),
                row.optJSONObject("preferences")?.let(PreferenceArchive::from) ?: PreferenceArchive(),
                row.optJSONArray("collections")?.objects()?.map(LabScenarioCollection::from).orEmpty())
        }
    }
}

private fun JSONObject.uuid(name: String) = UUID.fromString(getString(name))
private fun JSONArray.strings() = List(length()) { get(it) as String }
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
