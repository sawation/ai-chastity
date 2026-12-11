package com.roulete.chastity

/** Exact public asset revisions reviewed against the supplied archive. Changes require a new review. */
internal object RurikoReviewedOriginal {
    const val label = "$RurikoChatPack/source-v4"

    private enum class Source(val path: String, val digest: String) {
        System("SYSTEM.md", "2b869678bfb4c72daa5dcc4aba64c5c8952f45a6d4c5d03e70b3a5e75665e985"),
        Core("skills/personality/SKILL.md", "bd842b8f9a8c82bfe063fbfcebf76eea231f768726dd403f119090e536fc707e"),
        Speech("skills/speech-style/SKILL.md", "15989e56c7e80de87694e83aa8d2fb807061266485b67ab6b4143f40e1620234"),
        Relationship("skills/relationship/SKILL.md", "bfc970f5d40d5d0faa3e3ebd3108165c0c39123b95e4be5116ee5f19dd9e088d"),
        Natural("skills/natural-dialogue/SKILL.md", "0c70da5b3796f8325d6c80f0ac650d53b970fe72c7c9ccceb2e8c9b0deee3443"),
        Worldview("worldview.md", "3d8c882c35e191e3822e0821317d438457c47488c5bdca6e3532eee1bccb257c"),
    }

    private val sources = mapOf(
        RurikoV4TextModule.System to Source.System,
        RurikoV4TextModule.Core to Source.Core,
        RurikoV4TextModule.Speech to Source.Speech,
        RurikoV4TextModule.Relationship to Source.Relationship,
        RurikoV4TextModule.Natural to Source.Natural,
        RurikoV4TextModule.IndependentViews to Source.Worldview,
    )

    fun hasSource(module: RurikoV4TextModule): Boolean = module in sources

    fun read(module: RurikoV4TextModule, readAsset: (String) -> String): String {
        val source = sources.getValue(module)
        val path = "ruriko/${source.path}"
        val raw = try { readAsset(path) } catch (_: java.io.IOException) { throw PersonaConfigurationException(path) }
        if (dialogueFingerprint(raw) != source.digest) throw PersonaConfigurationException("$path（原稿未通过版本校验）")
        val lines = raw.lines()
        return when (source) {
            Source.System -> lines[1]
            Source.Core -> lines.subList(7, 10).joinToString("\n").replace("奖惩分明、", "")
            Source.Speech -> lines[7].sentences(0, 1, 3, 4, 5, 6, 7, 8) + "\n" + lines[8]
            Source.Relationship -> lines[7].sentences(0, 1, 3, 4, 6)
            Source.Natural -> lines[7]
            Source.Worldview -> lines[1]
        }
    }

    val differences = listOf(
        PromptSelection("SYSTEM.md", "载入原身份及比例；独立业务规则和隔离段落省略"),
        PromptSelection("personality/SKILL.md", "载入原人格正文；省略奖惩表述"),
        PromptSelection("speech-style/SKILL.md", "载入原口语段落；省略管理句和固定问答示例"),
        PromptSelection("relationship/SKILL.md", "载入自愿虚构关系段落；省略任务及隔离条款"),
        PromptSelection("social-intent/SKILL.md", "原包无独立文件；使用明确标记的项目投影"),
    )

    private fun String.sentences(vararg indices: Int): String {
        val sentences = split(Regex("(?<=[。！？；])"))
        return indices.joinToString("") { sentences[it] }
    }
}
