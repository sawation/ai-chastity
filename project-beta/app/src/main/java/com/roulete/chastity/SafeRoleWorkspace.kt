package com.roulete.chastity

import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val SafeRolePackLimit = 8 * 1024
private const val SafeRoleHistoryLimit = 16
private const val SafeRoleHistoryBytes = 64 * 1024L
private const val SafeRoleFormat = "ruriko-safe-role-pack-v1"

/** Fixed, reviewed style additions. Pack files can reference only matching IDs for their own module. */
internal enum class SafeRoleLine(val module: RurikoV4TextModule, val wording: String) {
    SpecificOpening(RurikoV4TextModule.Speech, "开头先接具体细节，省去套话。"),
    DirectReply(RurikoV4TextModule.Speech, "用明白的短句保留必要的解释。"),
    LightTeasing(RurikoV4TextModule.Core, "玩笑轻一点，给对方留下接梗的余地。"),
    AdmitError(RurikoV4TextModule.Core, "发现自己说错时，简洁地承认并修正。"),
    FriendlyDistance(RurikoV4TextModule.Relationship, "亲切感可以来自共同话题，尊重对方选择的距离。"),
    ContinueTopic(RurikoV4TextModule.Natural, "有具体话题可接时，再自然地往下聊。"),
    QuietCompany(RurikoV4TextModule.SocialIntent, "对方在分享感受时，先回应具体的事。"),
    CalmDisagreement(RurikoV4TextModule.IndependentViews, "不同意见说出理由，也接受自己可能漏看细节。"),
    OrdinaryDetail(RurikoV4TextModule.Daily, "日常闲谈可从普通的小细节展开。"),
    LearningExamples(RurikoV4TextModule.Learning, "只有聊到学习时，优先考虑一个简单的例子。"),
}

internal data class SafeRolePack(val lines: List<SafeRoleLine> = emptyList()) {
    init { require(lines.distinct().size == lines.size) }

    fun additions(module: RurikoV4TextModule): List<SafeRoleLine> = lines.filter { it.module == module }

    fun withText(module: RurikoV4TextModule, text: String): SafeRolePack {
        require(text.length <= 180)
        val eligible = SafeRoleLine.entries.filter { it.module == module }
        val chosen = text.lineSequence().map(String::trim).filter(String::isNotEmpty).map { line ->
            eligible.firstOrNull { it.wording == line } ?: throw IllegalArgumentException("工作副本只接受对应模块的审核句式。")
        }.toList()
        return SafeRolePack((lines.filterNot { it.module == module } + chosen).sortedBy { it.module.ordinal })
    }

    fun packageJson(): JSONObject = JSONObject().put("format", SafeRoleFormat).put("modules", JSONObject().apply {
        RurikoV4TextModule.entries.forEach { module ->
            val included = additions(module)
            if (included.isNotEmpty()) put(module.file, JSONArray(included.map { it.name }))
        }
    })

    companion object {
        fun importPackage(raw: String): SafeRolePack {
            require(raw.toByteArray(Charsets.UTF_8).size <= SafeRolePackLimit)
            return fromJson(JSONObject(raw))
        }

        internal fun fromJson(json: JSONObject): SafeRolePack {
            require(json.keys().asSequence().toSet() == setOf("format", "modules"))
            require(json.get("format") == SafeRoleFormat)
            val modules = json.getJSONObject("modules")
            require(modules.keys().asSequence().all { key -> RurikoV4TextModule.entries.any { it.file == key } })
            return SafeRolePack(RurikoV4TextModule.entries.flatMap { module ->
                if (!modules.has(module.file)) return@flatMap emptyList()
                val list = modules.getJSONArray(module.file)
                val allowed = SafeRoleLine.entries.filter { it.module == module }
                require(list.length() in 1..allowed.size)
                List(list.length()) { index ->
                    val id = list.get(index)
                    allowed.firstOrNull { it.name == id } ?: throw IllegalArgumentException("角色包含非白名单资源。")
                }
            })
        }
    }
}

internal data class SafeRoleVersion(val id: UUID, val at: Long, val pack: SafeRolePack) {
    val label: String get() = "$RurikoChatPack/$id"
}

internal data class SafeRoleDiff(val before: List<String>, val after: List<String>)

internal fun SafeRolePack.diffFrom(previous: SafeRolePack): Map<RurikoV4TextModule, SafeRoleDiff> =
    RurikoV4TextModule.entries.mapNotNull { module ->
        val before = previous.additions(module).map { it.wording }
        val after = additions(module).map { it.wording }
        if (before == after) null else module to SafeRoleDiff(before, after)
    }.toMap()

internal class SafeRoleWorkspace(private val file: File) {
    fun history(): List<SafeRoleVersion> = synchronized(fileLock) {
        if (!file.exists()) return@synchronized emptyList()
        require(file.length() in 1..SafeRoleHistoryBytes)
        val root = JSONObject(file.readText())
        require(root.getInt("format") == 1)
        val revisions = root.getJSONArray("revisions")
        require(revisions.length() in 1..SafeRoleHistoryLimit)
        List(revisions.length()) { index ->
            val row = revisions.getJSONObject(index)
            SafeRoleVersion(UUID.fromString(row.getString("id")), row.getLong("at"), SafeRolePack.fromJson(row.getJSONObject("pack")))
        }.also { list -> require(list.map { it.id }.distinct().size == list.size) }
    }

    fun current(): SafeRoleVersion? = history().firstOrNull()

    fun save(pack: SafeRolePack, expectedHead: UUID?, now: Long = System.currentTimeMillis()): SafeRoleVersion = synchronized(fileLock) {
        val old = history()
        check(old.firstOrNull()?.id == expectedHead) { "角色工作副本已有更新。" }
        val version = SafeRoleVersion(UUID.randomUUID(), now, SafeRolePack(pack.lines.sortedBy { it.module.ordinal }))
        val rows = (listOf(version) + old).take(SafeRoleHistoryLimit).map {
            JSONObject().put("id", it.id.toString()).put("at", it.at).put("pack", it.pack.packageJson())
        }
        writeDialogueLocalFile(file, JSONObject().put("format", 1).put("revisions", JSONArray(rows)), SafeRoleHistoryBytes)
        version
    }

    companion object {
        private val fileLock = Any()
    }
}
