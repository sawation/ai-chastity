package com.roulete.chastity

/** Only the reviewed chat projections are loaded. The general Ruriko asset tree can contain unrelated material. */
internal const val RurikoChatPack = "ruriko-chat/v1"

internal enum class RurikoV4TextModule(val file: String, val label: String, val reviewedSource: String) {
    System("SYSTEM", "角色身份", "SYSTEM.md"),
    Core("personality", "人格", "personality/SKILL.md"),
    Speech("speech-style", "语言风格", "speech-style/SKILL.md"),
    Relationship("relationship", "关系定位", "relationship/SKILL.md"),
    Natural("natural-dialogue", "自然对话", "natural-dialogue/SKILL.md"),
    SocialIntent("social-intent", "社交意图", "natural-dialogue/SKILL.md"),
    IndependentViews("values", "核心价值观", "worldview.md"),
    Daily("daily", "日常兴趣", "worldview.md"),
    Learning("learning", "一般学习", "natural-dialogue/SKILL.md"),
    ;

    val path get() = "$RurikoChatPack/$file.md"
}

internal data class PromptSelection(val name: String, val reason: String)

internal class PersonaConfigurationException(val asset: String) : IllegalStateException(asset)

internal class RurikoSkillRouter private constructor(
    private val workingCopy: SafeRoleVersion?,
    private val reviewedOriginal: Boolean,
    private val readAsset: (String) -> String,
) {
    constructor(readAsset: (String) -> String) : this(null, false, readAsset)

    val exactSource: Boolean get() = workingCopy?.exactSource == true || manifest != null

    val manifest: PersonaManifest? get() = workingCopy?.manifest

    val usesLocalMarkdown: Boolean get() = workingCopy?.pack?.markdown != null

    val versionLabel: String get() = when {
        usesLocalMarkdown -> requireNotNull(workingCopy).label
        reviewedOriginal -> RurikoReviewedOriginal.label + workingCopy?.id?.let { "/$it" }.orEmpty()
        else -> workingCopy?.label ?: RurikoChatPack
    }

    fun withWorkingCopy(version: SafeRoleVersion?): RurikoSkillRouter = RurikoSkillRouter(version, reviewedOriginal, readAsset)

    fun withReviewedOriginal(enabled: Boolean): RurikoSkillRouter = RurikoSkillRouter(workingCopy, enabled, readAsset)

    fun provenance(module: RurikoV4TextModule): String = when {
        usesLocalDocument(module) -> "${roleMarkdownPath(module)} · ${if (workingCopy?.exactSource == true) "D1 原文" else "本机用户版本"}"
        reviewedOriginal && RurikoReviewedOriginal.hasSource(module) -> "${module.reviewedSource} · 校验原稿选段"
        module == RurikoV4TextModule.SocialIntent -> "项目社交意图（原包无独立文件）"
        else -> "${module.reviewedSource} · 项目安全投影"
    }

    fun sourceDifferences(): List<PromptSelection> = when {
        usesLocalMarkdown -> listOf(PromptSelection("本机角色正文", "使用用户版本；七份内置常驻正文未载入"))
        reviewedOriginal -> RurikoReviewedOriginal.differences
        else -> emptyList()
    }

    fun usesLocalDocument(module: RurikoV4TextModule): Boolean = workingCopy?.pack?.markdown?.containsKey(module) == true

    fun required(): List<Pair<RurikoV4TextModule, String>> = requiredModules.map { module ->
        module to (load(module) ?: throw PersonaConfigurationException(module.path))
    }

    fun labModule(module: RurikoV4TextModule): String? = load(module)

    fun resolveLegacyDraft(version: LabVersion): SafeRolePack = SafeRolePack(
        markdown = withWorkingCopy(version.role(legacy = true)).required().toMap(),
    )

    fun relevantContinuityExample(input: String): ContinuityExample? =
        ContinuityExamples.match(input, ContinuityExamples.load(readAsset))

    fun isOptional(module: RurikoV4TextModule): Boolean = module in optionalModules

    fun optional(scene: DialogueScene): List<Pair<RurikoV4TextModule, String?>> = optionalModules.map { module ->
        module to if (applies(module, scene)) load(module) else null
    }

    fun applies(module: RurikoV4TextModule, scene: DialogueScene): Boolean = when (module) {
        RurikoV4TextModule.Daily -> scene == DialogueScene.DailyShare
        RurikoV4TextModule.Learning -> scene == DialogueScene.Study
        else -> false
    }

    private fun load(module: RurikoV4TextModule): String? {
        val local = workingCopy?.pack?.markdown
        if (local != null && module in requiredModules) {
            val body = local[module] ?: throw PersonaConfigurationException("${roleMarkdownPath(module)} 缺少本机正文")
            return if (exactSource) body else withStyle(module, body)
        }
        return loadBuiltIn(module)?.let { withStyle(module, it) }
    }

    private fun withStyle(module: RurikoV4TextModule, body: String): String {
        val additions = workingCopy?.pack?.additions(module).orEmpty().map { it.wording }
        val styles = if (module == RurikoV4TextModule.Core) workingCopy?.pack?.styleGuidance().orEmpty() else emptyList()
        return (listOf(body) + additions + styles).joinToString("\n")
    }

    private fun loadBuiltIn(module: RurikoV4TextModule): String? = try {
        val raw = readAsset(module.path)
        val title = raw.substringBefore('\n').trimEnd()
        val body = raw.substringAfter('\n', "").trim().takeIf {
            title == "# ${module.label}" && it.isNotBlank() && it.length <= 320
        }
        body?.let {
            if (reviewedOriginal && RurikoReviewedOriginal.hasSource(module)) RurikoReviewedOriginal.read(module, readAsset) else it
        }
    } catch (_: java.io.IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    companion object {
        val requiredModules = listOf(
            RurikoV4TextModule.System, RurikoV4TextModule.Core, RurikoV4TextModule.Speech,
            RurikoV4TextModule.Relationship, RurikoV4TextModule.Natural, RurikoV4TextModule.SocialIntent,
            RurikoV4TextModule.IndependentViews,
        )
        private val optionalModules = listOf(RurikoV4TextModule.Daily, RurikoV4TextModule.Learning)
    }
}

/** Reviewed writing examples with independent scenarios. They are never chat history or ready-made answers. */
internal object RurikoExampleRetriever {
    fun forLab(scene: DialogueScene): List<String> = listOfNotNull(
        example(scene),
        when (scene) {
            DialogueScene.Emotional, DialogueScene.Progress, DialogueScene.DailyShare ->
                "假设有人分享路上突然下雨：「那场雨选的时机还挺准。到家先换双干袜子吧。」"
            DialogueScene.Study, DialogueScene.Technical, DialogueScene.Discussion ->
                "假设有人想弄懂一个新概念：「先拿一个能对照的例子。我也想看看它在哪儿失效。」"
            else -> "假设有人说甜点只带了一块：「分我一半就行。另一半我靠猜。」"
        },
    )

    fun example(scene: DialogueScene): String? = when (scene) {
        DialogueScene.Casual, DialogueScene.Playful, DialogueScene.Brief, DialogueScene.Continue ->
            "假设有人炫耀刚学会下棋：「那先别急着给自己颁奖。我倒想看看你怎么开局。」"
        DialogueScene.Emotional, DialogueScene.DailyShare, DialogueScene.Progress ->
            "假设有人说刚搬完家，累得不想拆纸箱：「那堆箱子又不会连夜造反。今晚先找得到杯子就行。」"
        DialogueScene.Discussion, DialogueScene.Technical ->
            "假设讨论把古籍的成书时间认错了：「这条你抓得准。我把流传时间当成成书时间了，前面的推断得重来。」"
        DialogueScene.Study -> null
    }
}

internal fun isKnownRurikoPack(label: String): Boolean = listOf(RurikoChatPack, RurikoReviewedOriginal.label, UserRoleMarkdownLabel, "$RurikoChatPack/d1-source").any { base ->
    label == base || (label.startsWith("$base/") && runCatching {
        val id = label.removePrefix("$base/")
        java.util.UUID.fromString(id).toString() == id
    }.getOrDefault(false))
}
