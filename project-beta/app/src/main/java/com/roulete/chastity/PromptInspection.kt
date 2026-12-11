package com.roulete.chastity

/** The inspector stores only reviewed fixed text, plus lengths for private sections. */
internal enum class PromptSectionKind(val label: String) {
    System("对话规则"), Scene("当前场景"), Skill("角色技能选段"), Tone("角色语气"),
    Growth("成长风格"), Example("风格示例"), Expression("表达资料"), Memory("已确认记忆"), History("历史摘录"),
    StudyTask("学习任务"), CurrentInput("当前输入"), Photos("图片说明"), Candidate("候选模式"),
    EarlierSummary("较早会话摘录"), TraceState("本机会话状态"),
    UserRole("本机角色正文"),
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
        val filtered = redactPromptPreview(actual)
        sections += PromptInspectionSection(kind, name, actual.length, filtered)
    }

    fun privateContent(kind: PromptSectionKind, actual: String, name: String = kind.label) {
        content.append(actual)
        sections += PromptInspectionSection(kind, name, actual.length, preview = null)
    }

}
