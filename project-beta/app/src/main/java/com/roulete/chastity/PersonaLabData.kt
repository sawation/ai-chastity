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

internal data class LabVersion(val id: UUID, val label: String, val pack: SafeRolePack,
    val archived: Boolean = Regex("^(A1|B1|C1)(?:$|[-_ ·])").containsMatchIn(label),
    val exactSource: Boolean = false,
) {
    init { require(label.isNotBlank() && label.length <= 64 && LabText.accepts(label)) { "角色名称无效" } }
    fun role() = SafeRoleVersion(id, 0, pack, exactSource)
    fun json() = JSONObject().put("id", id.toString()).put("label", label).put("pack", pack.packageJson())
        .put("archived", archived).put("exactSource", exactSource)
    companion object {
        fun from(row: JSONObject): LabVersion {
            val parsed = LabVersion(row.uuid("id"), row.getString("label"), SafeRolePack.fromJson(row.getJSONObject("pack")))
            return parsed.copy(archived = row.optBoolean("archived", parsed.archived), exactSource = row.optBoolean("exactSource"))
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

internal data class LabSettings(val model: String, val effort: String, val tokens: Int, val examples: Boolean) {
    init {
        require(model.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) && LabText.accepts(model))
        require(effort in setOf("", "none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"))
        require(tokens in 2000..32000)
    }
    fun json() = JSONObject().put("model", model).put("effort", effort).put("tokens", tokens).put("examples", examples)
    companion object { fun from(row: JSONObject) = LabSettings(row.getString("model"), row.getString("effort"), row.getInt("tokens"), row.getBoolean("examples")) }
}

internal data class LabSlot(val role: UUID, val scene: String, val turn: Int) {
    fun json() = JSONObject().put("role", role.toString()).put("scene", scene).put("turn", turn)
    companion object { fun from(row: JSONObject) = LabSlot(row.uuid("role"), row.getString("scene"), row.getInt("turn")) }
}

internal enum class LabStatus { InFlight, Uncertain, Failed, Blocked, Completed }
internal data class LabAttempt(
    val id: UUID, val slot: LabSlot, val started: Long, val status: LabStatus,
    val request: JSONObject? = null, val snapshot: ReplyPromptSnapshot? = null,
    val reply: String? = null, val elapsed: Long? = null, val bodyWritten: Boolean? = null,
) {
    fun json() = JSONObject().put("id", id.toString()).put("slot", slot.json()).put("started", started).put("status", status.name)
        .put("request", request).put("snapshot", snapshot?.encodePromptSnapshot()).put("reply", reply).put("elapsed", elapsed)
        .put("bodyWritten", bodyWritten)
    companion object {
        fun from(row: JSONObject) = LabAttempt(row.uuid("id"), LabSlot.from(row.getJSONObject("slot")), row.getLong("started"),
            LabStatus.valueOf(row.getString("status")), row.optJSONObject("request"), row.optJSONObject("snapshot")?.decodePromptSnapshot(),
            row.opt("reply") as? String, (row.opt("elapsed") as? Number)?.toLong(), row.opt("bodyWritten") as? Boolean)
    }
}

internal enum class LabRunState { Ready, Paused, Cancelled }
internal data class LabExperiment(
    val id: UUID, val created: Long, val roles: List<LabVersion>, val scenes: List<LabScene>, val settings: LabSettings,
    val pilot: Boolean, val pilotApproved: Boolean = false, val state: LabRunState = LabRunState.Ready,
    val attempts: List<LabAttempt> = emptyList(), val reviews: List<LabHumanReview> = emptyList(),
    val dispatch: LabDispatch? = null,
) {
    val allSlots get() = scenes.flatMap { scene -> roles.flatMap { role -> scene.turns.indices.map { LabSlot(role.id, scene.id, it) } } }
    val allowedSlots get() = allSlots.filter { !pilot || pilotApproved || it.scene == "R01" }
    val completed get() = attempts.filter { it.status == LabStatus.Completed }
    val next get() = allowedSlots.firstOrNull { slot -> completed.none { it.slot == slot } }
    fun recentAttempt(slot: LabSlot) = attempts.lastOrNull { it.slot == slot }
    fun persona(slot: LabSlot) = roles.single { it.id == slot.role }
    fun scene(slot: LabSlot) = scenes.single { it.id == slot.scene }
    fun json() = JSONObject().put("id", id.toString()).put("created", created)
        .put("mode", "fixed-user-turns").put("roles", JSONArray(roles.map(LabVersion::json))).put("scenes", JSONArray(scenes.map(LabScene::json)))
        .put("settings", settings.json()).put("pilot", pilot).put("pilotApproved", pilotApproved).put("state", state.name)
        .put("attempts", JSONArray(attempts.map(LabAttempt::json))).put("humanReviews", JSONArray(reviews.map(LabHumanReview::json)))
        .put("dispatch", dispatch?.json())
    companion object {
        fun from(row: JSONObject) = LabExperiment(row.uuid("id"), row.getLong("created"),
            row.getJSONArray("roles").objects().map(LabVersion::from), row.getJSONArray("scenes").objects().map(LabScene::from),
            LabSettings.from(row.getJSONObject("settings")), row.getBoolean("pilot"), row.getBoolean("pilotApproved"),
            LabRunState.valueOf(row.getString("state")), row.getJSONArray("attempts").objects().map(LabAttempt::from),
            row.getJSONArray("humanReviews").objects().map(LabHumanReview::from), row.optJSONObject("dispatch")?.let(LabDispatch::from))
    }
}

internal data class LabWorkspace(
    val versions: List<LabVersion> = emptyList(), val scenes: List<LabScene> = emptyList(), val runs: List<LabExperiment> = emptyList(),
) {
    fun json() = JSONObject().put("format", 1).put("versions", JSONArray(versions.map(LabVersion::json)))
        .put("scenes", JSONArray(scenes.map(LabScene::json))).put("runs", JSONArray(runs.map(LabExperiment::json)))
    companion object {
        fun from(row: JSONObject): LabWorkspace {
            check(row.getInt("format") == 1)
            return LabWorkspace(row.getJSONArray("versions").objects().map(LabVersion::from),
                row.getJSONArray("scenes").objects().map(LabScene::from), row.getJSONArray("runs").objects().map(LabExperiment::from))
        }
    }
}

private fun JSONObject.uuid(name: String) = UUID.fromString(getString(name))
private fun JSONArray.strings() = List(length()) { get(it) as String }
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
