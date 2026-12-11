package com.roulete.chastity

import java.io.File
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

internal enum class PreferenceSource { ArchivedHuman, LiveHuman, AiAssessment }
internal enum class LabInjection(val label: String) { Full("完整注入"), Dynamic("动态筛选") }

internal data class LabPreferenceExample(val sourceId: String, val candidateId: String, val topic: String, val reply: String) {
    init {
        require(sourceId.matches(Regex("[A-Za-z][A-Za-z0-9-]{0,23}")) && candidateId.matches(Regex("[A-Za-z][A-Za-z0-9-]{0,11}")))
        require(topic.length <= 500 && reply.length in 1..1000 && LabText.accepts(topic) && LabText.accepts(reply) &&
            DialogueTextBoundary.acceptsUserText(reply)) { "偏好例句未通过实验文字校验。" }
    }
    val key get() = "$sourceId/$candidateId"
    val prompt get() = "\n经人工明确喜欢的独立表达例句（仅作文字风格资料）：${JSONObject.quote(reply)}"
    fun json() = JSONObject().put("sourceId", sourceId).put("candidateId", candidateId).put("topic", topic).put("reply", reply)
    companion object {
        fun from(row: JSONObject) = LabPreferenceExample(row.getString("sourceId"), row.getString("candidateId"),
            row.getString("topic"), row.getString("reply"))
    }
}

internal data class ArchivedPreference(
    val id: String, val round: Int, val original: String, val at: Long? = null,
    val source: PreferenceSource = PreferenceSource.ArchivedHuman,
) {
    fun json() = JSONObject().put("id", id).put("round", round).put("original", JSONObject(original)).put("at", at).put("source", source.name)
    companion object {
        fun from(row: JSONObject) = ArchivedPreference(row.getString("id"), row.getInt("round"), canonicalPersonaJson(row.getJSONObject("original")),
            (row.opt("at") as? Number)?.toLong(), PreferenceSource.valueOf(row.getString("source")))
    }
}

internal enum class ArchiveEvidenceKind(val label: String) { Pair("关系材料"), Revision("修订材料") }

internal data class ArchiveEvidence(val sourceId: String, val kind: ArchiveEvidenceKind, val original: String, val exactLink: Boolean) {
    val key get() = dialogueFingerprint("${kind.name}:$original")
    fun json() = JSONObject().put("sourceId", sourceId).put("kind", kind.name).put("original", JSONObject(original)).put("exactLink", exactLink)
    companion object {
        fun from(row: JSONObject) = ArchiveEvidence(row.getString("sourceId"), ArchiveEvidenceKind.valueOf(row.getString("kind")),
            canonicalPersonaJson(row.getJSONObject("original")), row.getBoolean("exactLink"))
    }
}

internal data class PreferenceArchive(val records: List<ArchivedPreference> = emptyList(), val eligible: List<LabPreferenceExample> = emptyList(),
    val ambiguous: Int = 0,
    val evidence: List<ArchiveEvidence> = emptyList(),
) {
    fun json() = JSONObject().put("records", JSONArray(records.map(ArchivedPreference::json)))
        .put("eligible", JSONArray(eligible.map(LabPreferenceExample::json))).put("ambiguous", ambiguous)
        .apply { if (evidence.isNotEmpty()) put("evidence", JSONArray(evidence.map(ArchiveEvidence::json))) }
    companion object {
        fun from(row: JSONObject) = PreferenceArchive(row.getJSONArray("records").items().map(ArchivedPreference::from),
            row.getJSONArray("eligible").items().map(LabPreferenceExample::from), row.getInt("ambiguous"),
            row.optJSONArray("evidence")?.items()?.map(ArchiveEvidence::from).orEmpty())
    }
}

private fun JSONArray.items() = (0 until length()).map(::getJSONObject)
private const val ArchiveRoot = "Ruriko_Preference/preference"

internal fun readPreferenceArchive(file: File): PreferenceArchive = ZipFile(file).use { zip ->
    val entries = zip.entries().asSequence().take(151).toList()
    require(entries.size <= 150 && entries.map { it.name }.distinct().size == entries.size) { "偏好 ZIP 文件数过多或含重复条目。" }
    fun read(name: String, optional: Boolean = false): List<JSONObject> {
        val entry = zip.getEntry("$ArchiveRoot/$name")
        if (optional && (entry == null || entry.size == 0L)) return emptyList()
        requireNotNull(entry) { "偏好 ZIP 缺少 $name。" }
        val raw = zip.getInputStream(entry).use { it.readLabText() }
        return raw.lineSequence().filter(String::isNotBlank).map { line ->
            requirePersonaJson(line, 32 * 1024)
            JSONObject(line)
        }.take(201).toList().also { require(it.size in 1..200) { "偏好分组记录数无效。" } }
    }
    val candidates = mutableMapOf<Pair<String, String>, Pair<String, String>>()
    val originalReplies = mutableMapOf<Pair<String, String>, String>()
    val records = (1..4).flatMap { round ->
        read("raw/round-0$round.jsonl").map { row ->
            row.requireFields(if (round == 4) setOf("id", "round", "scene", "user_turns", "overall", "user_comment", "versions")
                else setOf("id", "round", "context", "candidates", "user_comment"))
            val id = row.get("id") as String
            require(id.matches(Regex("R$round-[0-9]{1,8}")) && row.get("round") == round)
            row.stringField("user_comment", 4000)
            val context = if (round == 4) {
                row.stringField("scene", 500)
                row.stringField("overall", 4000)
                val turns = row.getJSONArray("user_turns")
                require(turns.length() in 1..20)
                (0 until turns.length()).map { (turns.get(it) as String).also(::checkArchiveText) }
            } else listOf(row.stringField("context", 500))
            val variants = row.getJSONArray(if (round == 4) "versions" else "candidates").items()
            require(variants.size in 1..12)
            val variantIds = variants.map { it.get("id") as String }
            require(variantIds.distinct().size == variantIds.size && variantIds.all { it.matches(Regex("[A-Z]")) })
            variants.forEach { variant ->
                variant.requireFields(if (round == 4) setOf("id", "turns") else setOf("id", "reply", "label", "favorite"))
                val lane = variant.getString("id")
                val replies = if (round == 4) variant.getJSONArray("turns").items() else listOf(variant)
                require(replies.size == context.size)
                replies.forEachIndexed { index, turn ->
                    if (round == 4) turn.requireFields(setOf("reply", "label"))
                    val reply = turn.stringField("reply", 4000)
                    val label = turn.get("label") as String
                    require(label.length in 1..24 && LabText.accepts(label))
                    if (round != 4) require(turn.get("favorite") is Boolean)
                    val candidate = if (round == 4) "$lane${index+1}" else lane
                    check(originalReplies.put(id to candidate, reply) == null)
                    if (label == "liked") candidates[id to candidate] = reply to context[index]
                }
            }
            ArchivedPreference(id, round, canonicalPersonaJson(row))
        }
    }
    require(records.size <= 120 && records.map(ArchivedPreference::id).distinct().size == records.size)
    var ambiguous = 0
    val distinct = hashSetOf<String>()
    val eligible = read("positive-examples.jsonl", optional = true).mapNotNull { row ->
        row.requireFields(setOf("source_id", "candidate_id", "context", "reply", "label", "favorite", "user_comment", "source"))
        val id = row.stringField("source_id", 24)
        val candidate = row.stringField("candidate_id", 12)
        val reply = row.stringField("reply", 1000)
        when (val provenanceContext = row.get("context")) {
            is String -> row.stringField("context", 500)
            is JSONArray -> {
                val turns = provenanceContext.items()
                require(turns.size in 1..39) { "历史例句上下文过长。" }
                turns.forEach { turn ->
                    turn.requireFields(setOf("role", "content"))
                    require(turn.get("role") in setOf("user", "assistant")) { "历史例句上下文角色无效。" }
                    turn.stringField("content", 500)
                }
            }
            else -> error("历史例句上下文格式无效。")
        }
        row.stringField("user_comment", 4000)
        require(row.get("favorite") is Boolean)
        val match = candidates[id to candidate]
        val ratedHuman = row.get("label") == "liked" && row.get("source") == "AI-authored candidate; human rating"
        require(distinct.add("$id/$candidate")) { "偏好例句来源重复。" }
        if (ratedHuman && match?.first == reply) runCatching {
            LabPreferenceExample(id, candidate, match.second, reply)
        }.getOrNull().also { if (it == null) ambiguous++ }
        else { ambiguous++; null }
    }
    fun evidence(fileName: String, kind: ArchiveEvidenceKind): List<ArchiveEvidence> {
        return read(fileName, optional = true).map { row ->
            val expected = when (kind) {
                ArchiveEvidenceKind.Pair -> setOf("source_id", "context", "chosen", "rejected", "relation", "user_comment")
                ArchiveEvidenceKind.Revision -> if (row.has("candidate_id")) setOf("source_id", "candidate_id", "before", "after", "type", "rule")
                    else setOf("source_id", "after", "type", "user_comment")
            }
            row.requireFields(expected)
            expected.forEach { key ->
                if (key != "after" || !row.isNull(key)) row.stringField(key, 4000)
            }
            val id = row.getString("source_id")
            require(id.matches(Regex("R[1-4]-[0-9]{1,8}")))
            val exact = (row.opt("candidate_id") as? String)?.let { candidate ->
                originalReplies[id to candidate] == row.opt("before")
            } ?: false
            ArchiveEvidence(id, kind, canonicalPersonaJson(row), exact)
        }
    }
    val attachments = evidence("preference-pairs.jsonl", ArchiveEvidenceKind.Pair) +
        evidence("revision-examples.jsonl", ArchiveEvidenceKind.Revision)
    require(attachments.size <= 120 && attachments.distinctBy(ArchiveEvidence::key).size == attachments.size)
    PreferenceArchive(records, eligible, ambiguous, attachments)
}

private fun JSONObject.requireFields(allowed: Set<String>) {
    require(keys().asSequence().toSet() == allowed) { "旧偏好档案字段与 V0.4 不兼容。" }
}

private fun checkArchiveText(value: String) {
    require(value.length <= 4000 && LabText.accepts(value)) { "档案含过长或无法安全保存的文字。" }
}

private fun JSONObject.stringField(key: String, maximum: Int) = (get(key) as String).also {
    checkArchiveText(it)
    require(it.length <= maximum)
}

internal fun labRelevance(input: String, topic: String): Int {
    fun terms(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
        .filter(String::isNotBlank).flatMap { word -> if (word.length >= 2) word.windowed(2) else emptyList() }.toSet()
    val words = terms(input)
    return terms(topic).count(words::contains)
}
