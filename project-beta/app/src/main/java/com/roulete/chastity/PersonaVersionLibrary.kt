package com.roulete.chastity

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class PersonaOrigin(val label: String) {
    PreviousLab("旧实验"), Import("导入"), Edited("编辑"), Copy("副本"), Draft("实验草稿"), Ablation("实验消融"),
    OfficialD1("私人 D1 原包"), PreviousOfficial("升级前正式角色"),
}

internal enum class PersonaProfile { Legacy, D1, Published }

internal data class PersonaManifest(val content: String, val modules: Map<String, String>) {
    fun json() = JSONObject().put("sha256", content).put("moduleSha256", JSONObject(modules))

    companion object {
        fun of(pack: SafeRolePack) = PersonaManifest(
            dialogueFingerprint(canonicalPersonaJson(pack.packageJson())),
            RurikoSkillRouter.requiredModules.mapNotNull { module ->
                pack.markdown?.get(module)?.let { module.file to dialogueFingerprint(it) }
            }.toMap(),
        )

        fun from(row: JSONObject): PersonaManifest {
            val modules = row.getJSONObject("moduleSha256")
            val keys = modules.keys().asSequence().toList()
            val extra = keys - RurikoSkillRouter.requiredModules.map(RurikoV4TextModule::file).toSet()
            if (extra.isNotEmpty()) throw unknownPersonaModules(extra)
            val hashes = keys.associateWith(modules::getString)
            val content = row.getString("sha256")
            val digestPattern = Regex("[0-9a-f]{64}")
            require(digestPattern.matches(content) && hashes.values.all(digestPattern::matches)) { "角色清单的 SHA-256 格式无效。" }
            return PersonaManifest(content, hashes)
        }
    }
}

internal fun canonicalPersonaJson(value: Any): String = when (value) {
    is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { key ->
        canonicalPersonaString(key) + ":" + canonicalPersonaJson(value.get(key))
    }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalPersonaJson(value.get(it)) }
    is String -> canonicalPersonaString(value)
    else -> value.toString()
}

private fun canonicalPersonaString(value: String) = buildString {
    append('"')
    value.forEach { ch ->
        when {
            ch == '"' || ch == '\\' -> append('\\').append(ch)
            ch < ' ' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            else -> append(ch)
        }
    }
    append('"')
}

internal fun LabVersion.seal() = copy(manifest = checkedManifest())

internal fun LabVersion.checkedManifest(): PersonaManifest {
    val actual = PersonaManifest.of(pack)
    if (manifest != null && manifest != actual) {
        val affected = (actual.modules.keys + manifest.modules.keys).filter { actual.modules[it] != manifest.modules[it] }
        throw RoleMarkdownException("角色完整性校验失败 · " + affected.ifEmpty { listOf("角色结构") }.joinToString())
    }
    return actual
}

internal fun LabVersion.preflight(check: PersonaManifest = checkedManifest()): List<String> {
    val results = mutableListOf<String>()
    if (check.modules.size != RurikoSkillRouter.requiredModules.size) results += "旧角色依赖内置投影，缺少独立七模块正文。"
    if (pack.lines.isNotEmpty() || pack.styles.isNotEmpty()) results += "包含旧式风格设置，完整正文发布前需另存独立七模块。"
    val redundant = check.modules.entries.groupBy { it.value }.values.filter { it.size > 1 }
    redundant.forEach { results += "模块正文重复 · " + it.joinToString { module -> module.key } }
    return results
}

internal data class PersonaPublication(val version: UUID, val profile: PersonaProfile, val at: Long) {
    fun json() = JSONObject().put("version", version.toString()).put("profile", profile.name).put("at", at)

    companion object {
        fun from(row: JSONObject) = PersonaPublication(UUID.fromString(row.getString("version")),
            PersonaProfile.valueOf(row.getString("profile")), row.getLong("at"))
    }
}

internal data class PersonaSelection(val version: LabVersion, val profile: PersonaProfile) {
    fun role(): SafeRoleVersion? = if (profile == PersonaProfile.Legacy && version.builtIn) null else version.role(profile == PersonaProfile.Legacy)
}

internal data class PersonaReview(
    val current: PersonaSelection,
    val target: PersonaSelection,
    val changed: Map<RurikoV4TextModule, SafeRoleDiff>,
    val estimatedCoreTokens: Int?,
    val experiments: Int,
    val reviewed: Int,
    val rollback: Boolean,
) {
    val intent get() = PersonaPublicationIntent(current.version.id, current.version.checkedManifest().content,
        target.version.id, target.version.checkedManifest().content, rollback)
}

internal data class PersonaPublicationIntent(
    val expectedCurrent: UUID, val expectedHash: String, val target: UUID, val targetHash: String, val rollback: Boolean,
)

internal fun LabWorkspace.personaSelection(initial: PersonaSelection): PersonaSelection {
    val current = publications.lastOrNull()
    if (current == null) {
        val stored = versions.firstOrNull { it.id == initial.version.id } ?: return initial
        check(stored.checkedManifest() == initial.version.checkedManifest()) { "升级前正式角色与已存版本不一致。" }
        return initial.copy(version = stored)
    }
    val version = versions.firstOrNull { it.id == current.version } ?: error("正式角色版本缺失，本次未发送。")
    version.checkedManifest()
    return PersonaSelection(version, current.profile)
}

internal fun LabWorkspace.reviewPersona(id: UUID, initial: PersonaSelection, rollback: Boolean): PersonaReview {
    val current = personaSelection(initial)
    val target = versions.firstOrNull { it.id == id } ?: error("找不到这个角色版本。")
    val warnings = target.preflight()
    check(target.id != current.version.id) { "这个版本已在正式聊天使用。" }
    val previous = publications.lastOrNull { it.version == id }
    if (rollback) check(previous != null || target.origin == PersonaOrigin.PreviousOfficial) { "该版本没有正式发布记录。" }
    else {
        check(!target.archived) { "请先取消归档。" }
        check(target.origin != PersonaOrigin.Ablation) { "实验消融版本只用于 Persona Lab。" }
        check(warnings.isEmpty()) { warnings.joinToString("\n") }
    }
    val targetProfile = previous?.profile ?: when {
        target.origin == PersonaOrigin.PreviousOfficial -> PersonaProfile.Legacy
        target.exactSource -> PersonaProfile.D1
        else -> PersonaProfile.Published
    }
    val related = runs.filter { run -> run.roles.any { it.id == id } }
    return PersonaReview(current, PersonaSelection(target, targetProfile), target.pack.diffFrom(current.version.pack),
        target.pack.markdown?.values?.sumOf(::estimateDialogueTokens), related.size, related.sumOf { it.reviews.size }, rollback)
}

internal data class PersonaImportSource(val at: Long, val parent: UUID?, val origin: PersonaOrigin?) {
    fun json() = JSONObject().put("at", at).put("parent", parent?.toString()).put("origin", origin?.name)

    companion object {
        fun from(row: JSONObject) = PersonaImportSource(row.optLong("at"),
            (row.opt("parent") as? String)?.let(UUID::fromString),
            (row.opt("origin") as? String)?.let(PersonaOrigin::valueOf),
        )
    }
}

internal const val PersonaVersionDocument = "project-beta-persona-version-1"

/** Exchange only persona content and metadata. Experiments, credentials and publication are local. */
internal fun LabVersion.exportPersona(): JSONObject = JSONObject().put("format", PersonaVersionDocument)
    .put("id", id.toString()).put("label", label).put("at", at).put("origin", origin.name).put("parent", parent?.toString())
    .put("notes", notes).put("pack", pack.packageJson()).put("integrity", checkedManifest().json())
    .put("sourceId", importedFrom?.toString()).put("source", importedSource?.json())
    .apply { if (retiredLegacy) put("retiredLegacy", true) }

internal fun importPersona(raw: String, fallbackLabel: String): LabVersion {
    requirePersonaJson(raw, PersonaLabImportLimit)
    val row = JSONObject(raw)
    if (row.optString("format") != PersonaVersionDocument) {
        return LabVersion(UUID.randomUUID(), fallbackLabel, SafeRolePack.importPackage(raw), origin = PersonaOrigin.Import,
            at = System.currentTimeMillis()).seal()
    }
    require(row.keys().asSequence().toSet().all { it in setOf("format", "id", "label", "at", "origin", "parent", "notes", "pack", "integrity", "sourceId", "source", "retiredLegacy") }) {
        "版本文件包含未知字段。"
    }
    val source = UUID.fromString(row.getString("id"))
    val label = row.getString("label")
    val retired = row.optBoolean("retiredLegacy") || retiredLabLabel(label)
    val attribution = row.optJSONObject("source")?.let(PersonaImportSource::from) ?: PersonaImportSource.from(row)
    val importedOrigin = if (row.opt("origin") == PersonaOrigin.Ablation.name || attribution.origin == PersonaOrigin.Ablation) PersonaOrigin.Ablation else PersonaOrigin.Import
    return LabVersion(UUID.randomUUID(), label, SafeRolePack.fromJson(row.getJSONObject("pack")),
        archived = retired, retiredLegacy = retired,
        at = System.currentTimeMillis(), origin = importedOrigin, notes = row.optString("notes"),
        importedFrom = (row.opt("sourceId") as? String)?.let(UUID::fromString) ?: source,
        importedSource = attribution,
        manifest = PersonaManifest.from(row.getJSONObject("integrity"))).seal()
}

/** Android's JSON reader permits repeated keys. Reject them before decoding a supplied persona. */
internal fun requirePersonaJson(raw: String, limit: Int) {
    require(raw.toByteArray(Charsets.UTF_8).size in 1..limit) { "角色文件为空或超过大小上限。" }
    val primitive = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?|true|false|null""")
    var offset = 0
    fun next(): String? {
        while (offset < raw.length && raw[offset] in " \t\r\n") offset++
        if (offset == raw.length) return null
        val start = offset++
        val first = raw[start]
        if (first in "{}[]:,") return first.toString()
        if (first != '"') {
            val token = primitive.matchAt(raw, start) ?: throw RoleMarkdownException("角色文件不是有效 JSON。")
            offset = token.range.last + 1
            return token.value
        }
        while (offset < raw.length) {
            val ch = raw[offset++]
            if (ch == '"') return raw.substring(start, offset)
            if (ch == '\\') {
                val escaped = raw.getOrNull(offset++) ?: break
                require(escaped in "\"\\/bfnrtu") { "角色文件不是有效 JSON。" }
                if (escaped == 'u') {
                    require(offset + 4 <= raw.length && raw.substring(offset, offset + 4).all { it in "0123456789abcdefABCDEF" }) {
                        "角色文件不是有效 JSON。"
                    }
                    offset += 4
                }
            } else require(ch >= ' ') { "角色文件不是有效 JSON。" }
        }
        throw RoleMarkdownException("角色文件不是有效 JSON。")
    }
    fun read(token: String?, depth: Int) {
        require(depth <= 12 && token != null) { "角色文件不是有效 JSON。" }
        when (token) {
            "{" -> {
                val keys = hashSetOf<String>()
                var key = next()
                if (key != "}") while (true) {
                    require(key?.startsWith('"') == true) { "角色文件不是有效 JSON。" }
                    val decoded = JSONArray("[$key]").getString(0)
                    require(keys.add(decoded)) { "角色文件含重复 JSON 字段。" }
                    require(next() == ":") { "角色文件不是有效 JSON。" }
                    read(next(), depth + 1)
                    val end = next()
                    if (end == "}") break
                    require(end == ",") { "角色文件不是有效 JSON。" }
                    key = next()
                }
            }
            "[" -> {
                var item = next()
                if (item != "]") while (true) {
                    read(item, depth + 1)
                    val end = next()
                    if (end == "]") break
                    require(end == ",") { "角色文件不是有效 JSON。" }
                    item = next()
                }
            }
            "}", "]", ":", "," -> throw RoleMarkdownException("角色文件不是有效 JSON。")
        }
    }
    val root = next()
    require(root == "{") { "角色文件不是有效 JSON 对象。" }
    read(root, 0)
    require(next() == null) { "角色文件不是有效 JSON。" }
}

internal fun unknownPersonaModules(keys: List<String>): RoleMarkdownException = RoleMarkdownException(
    "含未映射模块（原文件保留，本次未导入）：" + keys.joinToString { key ->
        key.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9._/-]{0,40}")) && LabText.accepts(it) } ?: "隐藏的键名"
    },
)


/** Verify the seven exact module spans and their order independently of optional sections. */
internal fun verifyPersonaInstructions(instructions: String, diagnostics: DialoguePromptDiagnostics): PersonaManifest? {
    val manifest = diagnostics.personaManifest ?: return null
    val required = RurikoSkillRouter.requiredModules
    var position = 0
    val sent = mutableListOf<String>()
    diagnostics.inspectedSections.forEach { section ->
        if (section.kind !in setOf(PromptSectionKind.CurrentInput, PromptSectionKind.History)) {
            val end = position + section.characters
            if (end > instructions.length) throw PersonaConfigurationException("请求角色区块边界不一致")
            if (section.kind == PromptSectionKind.UserRole) {
                val module = required.getOrNull(sent.size) ?: throw PersonaConfigurationException("请求出现额外角色模块")
                val prefix = "\n${module.label}："
                val body = instructions.substring(position, end)
                if (!section.name.startsWith("${module.file} · ") || !body.startsWith(prefix) ||
                    dialogueFingerprint(body.removePrefix(prefix)) != manifest.modules[module.file]
                ) throw PersonaConfigurationException("${roleMarkdownPath(module)} 的请求正文哈希不一致")
                sent += module.file
            }
            position = end
        }
    }
    if (sent != required.map(RurikoV4TextModule::file) || position != instructions.length) {
        throw PersonaConfigurationException("请求缺少完整角色模块或区块顺序不一致")
    }
    return manifest
}
