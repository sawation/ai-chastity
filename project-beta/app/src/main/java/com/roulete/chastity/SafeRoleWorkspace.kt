package com.roulete.chastity

import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val SafeRolePackLimit = 48 * 1024
private const val SafeRoleHistoryLimit = 16
private const val SafeRoleHistoryBytes = 832 * 1024L
private const val SafeRoleFormat = "ruriko-safe-role-pack-v1"
private const val MarkdownRoleFormat = "ruriko-safe-role-pack-v2"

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

internal enum class ReviewedStyle(val label: String, val lighter: String, val stronger: String) {
    Firm("强势", "分歧时放平语气。", "有充分理由时明确表态，给出判断依据。"),
    Lead("主导", "让对方先决定话题方向。", "可以主动组织话题，给对方留选择余地。"),
    Lively("活泼", "尽量减少语气起伏。", "语气轻快，遇到有趣的细节可以接着发挥。"),
    Mischief("坏心眼", "少用逗趣的试探。", "可以用轻微的调侃和无害的小反转。"),
    Competitive("好胜", "谈输赢时保持平实。", "遇到轻松的比试可坦率说自己想赢。"),
    Wilful("任性", "少强调自己的小偏好。", "可以直说自己的小偏好，也允许对方不同意。"),
    Fond("宠溺", "关心时语气克制。", "可以用自然亲切的表达照顾对方的心情。"),
    DryHumour("冷幽默", "少用反差型玩笑。", "偶尔用简短的反差制造幽默。"),
    Patient("耐心", "解释尽量简洁。", "对方没听懂时，换一个角度并留时间回应。"),
    Proactive("主动", "允许话题自然收束。", "话题有空间时可主动接一个具体细节。"),
    Formal("助手客套", "减少套式开场和多余寒暄。", "正式场合措辞礼貌，说明必要的来龙去脉。");

    fun guidance(level: Int): String = when (level) {
        -1 -> lighter
        1 -> stronger
        else -> ""
    }
}

internal data class SafeRolePack(
    val lines: List<SafeRoleLine> = emptyList(),
    val styles: Map<ReviewedStyle, Int> = emptyMap(),
    val markdown: Map<RurikoV4TextModule, String>? = null,
) {
    init {
        require(lines.distinct().size == lines.size)
        require(styles.values.all { it == -1 || it == 1 })
        markdown?.let(RoleMarkdown::validate)
    }

    fun styleGuidance(): List<String> = ReviewedStyle.entries.mapNotNull { style ->
        styles[style]?.let(style::guidance)
    }

    fun additions(module: RurikoV4TextModule): List<SafeRoleLine> = lines.filter { it.module == module }

    fun withText(module: RurikoV4TextModule, text: String): SafeRolePack {
        require(text.length <= 180)
        val eligible = SafeRoleLine.entries.filter { it.module == module }
        val chosen = text.lineSequence().map(String::trim).filter(String::isNotEmpty).map { line ->
            eligible.firstOrNull { it.wording == line } ?: throw IllegalArgumentException("工作副本只接受对应模块的审核句式。")
        }.toList()
        return copy(lines = (lines.filterNot { it.module == module } + chosen).sortedBy { it.module.ordinal })
    }

    fun packageJson(): JSONObject = JSONObject().put("format", if (markdown == null) SafeRoleFormat else MarkdownRoleFormat).put("modules", JSONObject().apply {
        RurikoV4TextModule.entries.forEach { module ->
            val included = additions(module)
            if (included.isNotEmpty()) put(module.file, JSONArray(included.map { it.name }))
        }
    }).apply {
        markdown?.let { documents ->
            put("markdown", JSONObject().apply {
                RurikoSkillRouter.requiredModules.forEach { module -> put(module.file, documents.getValue(module)) }
            })
        }
        if (styles.isNotEmpty()) put("styles", JSONObject().apply {
            ReviewedStyle.entries.forEach { style -> styles[style]?.let { put(style.name, it) } }
        })
    }

    companion object {
        fun importPackage(raw: String): SafeRolePack {
            require(raw.toByteArray(Charsets.UTF_8).size <= SafeRolePackLimit)
            requirePersonaJson(raw, SafeRolePackLimit)
            return fromJson(JSONObject(raw))
        }

        internal fun fromJson(json: JSONObject): SafeRolePack {
            val fields = json.keys().asSequence().toSet()
            val requiredFields = when (json.optString("format")) {
                SafeRoleFormat -> setOf("format", "modules")
                MarkdownRoleFormat -> setOf("format", "modules", "markdown")
                else -> throw RoleMarkdownException("角色包版本不受支持")
            }
            if (fields != requiredFields && fields != requiredFields + "styles") {
                throw RoleMarkdownException("角色包缺少必要字段或含有额外字段")
            }
            val modules = json.getJSONObject("modules")
            val unknown = modules.keys().asSequence().filter { key -> RurikoV4TextModule.entries.none { it.file == key } }.toList()
            if (unknown.isNotEmpty()) throw unknownPersonaModules(unknown)
            val lines = RurikoV4TextModule.entries.flatMap { module ->
                if (!modules.has(module.file)) return@flatMap emptyList()
                val list = modules.getJSONArray(module.file)
                val allowed = SafeRoleLine.entries.filter { it.module == module }
                require(list.length() in 1..allowed.size)
                List(list.length()) { index ->
                    val id = list.get(index)
                    allowed.firstOrNull { it.name == id } ?: throw IllegalArgumentException("角色包含非白名单资源。")
                }
            }
            val styles = if (!json.has("styles")) emptyMap() else {
                val raw = json.getJSONObject("styles")
                require(raw.length() <= ReviewedStyle.entries.size)
                raw.keys().asSequence().associate { name ->
                    val style = ReviewedStyle.valueOf(name)
                    val value = raw.get(name)
                    require(value is Int && (value == -1 || value == 1))
                    style to value
                }
            }
            val markdown = json.optJSONObject("markdown")?.let { body ->
                val extra = body.keys().asSequence().filter { key -> RurikoSkillRouter.requiredModules.none { it.file == key } }.toList()
                if (extra.isNotEmpty()) throw unknownPersonaModules(extra)
                body.keys().asSequence().associate { key ->
                    val module = RurikoSkillRouter.requiredModules.firstOrNull { it.file == key }
                        ?: throw RoleMarkdownException("出现不可编辑的角色模块")
                    val text = body.opt(key) as? String ?: throw RoleMarkdownException("${roleMarkdownPath(module)} 必须是 Markdown 正文")
                    module to text
                }
            }
            if ("markdown" in requiredFields && markdown == null) throw RoleMarkdownException("缺少角色文件正文")
            return SafeRolePack(lines, styles, markdown)
        }
    }
}

internal data class SafeRoleVersion(val id: UUID, val at: Long, val pack: SafeRolePack, val exactSource: Boolean = false,
    val manifest: PersonaManifest? = null,
) {
    val label: String get() = "${when {
        exactSource -> "$RurikoChatPack/d1-source"
        pack.markdown != null -> UserRoleMarkdownLabel
        else -> RurikoChatPack
    }}/$id"
}

internal data class SafeRoleDiff(val before: List<String>, val after: List<String>)

internal fun SafeRolePack.diffFrom(previous: SafeRolePack): Map<RurikoV4TextModule, SafeRoleDiff> =
    RurikoV4TextModule.entries.mapNotNull { module ->
        val before = listOfNotNull(previous.markdown?.get(module)) + previous.additions(module).map { it.wording } +
            if (module == RurikoV4TextModule.Core) previous.styleGuidance() else emptyList()
        val after = listOfNotNull(markdown?.get(module)) + additions(module).map { it.wording } +
            if (module == RurikoV4TextModule.Core) styleGuidance() else emptyList()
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
        val version = SafeRoleVersion(UUID.randomUUID(), now, pack.copy(lines = pack.lines.sortedBy { it.module.ordinal }))
        if (version.pack.packageJson().toString().toByteArray(Charsets.UTF_8).size > SafeRolePackLimit) {
            throw RoleMarkdownException("角色包超过 ${SafeRolePackLimit / 1024} KiB")
        }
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
