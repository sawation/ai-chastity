package com.roulete.chastity

/** The inspector stores only reviewed fixed text, plus lengths for private sections. */
internal enum class PromptSectionKind(val label: String) {
    System("对话规则"), Scene("当前场景"), Skill("角色技能选段"), Tone("角色语气"),
    Growth("成长风格"), Example("风格示例"), Expression("表达资料"), Memory("已确认记忆"), History("历史摘录"),
    StudyTask("学习任务"), CurrentInput("当前输入"), Photos("图片说明"), Candidate("候选模式"),
}

internal data class PromptInspectionSection(
    val kind: PromptSectionKind,
    val name: String,
    val characters: Int,
    val preview: String?,
)

internal class PromptInspectionWriter {
    private val content = StringBuilder()
    private val sections = mutableListOf<PromptInspectionSection>()

    val text: String get() = content.toString()
    fun inspection(): List<PromptInspectionSection> = sections.toList()

    // Call this only for fixed app text and for values selected from local allowlisted enums.
    fun reviewed(kind: PromptSectionKind, name: String, actual: String) {
        content.append(actual)
        val filtered = actual.trimStart('\n').lineSequence().joinToString("\n") { line ->
            if (excluded.containsMatchIn(line)) "〔敏感行已隐藏〕" else line
        }
        sections += PromptInspectionSection(kind, name, actual.length, filtered)
    }

    fun privateContent(kind: PromptSectionKind, actual: String) {
        content.append(actual)
        sections += PromptInspectionSection(kind, kind.label, actual.length, preview = null)
    }

    private companion object {
        val excluded = Regex(
            """(?i)bearer\s+|authorization|api[_ -]?key|token|密码|口令|凭证|隐私|私密|访问权|设备|限制人身|处罚|钥匙""",
        )
    }
}
