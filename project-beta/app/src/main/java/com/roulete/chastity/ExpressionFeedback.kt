package com.roulete.chastity

internal const val ExpressionTextLimit = 4000
internal const val ExpressionExcerptLimit = 600
internal const val ExpressionFragmentLimit = 12
internal const val ExpressionLabelLimit = 24

internal enum class ExpressionTone(val label: String) {
    Positive("正面"),
    Negative("负面"),
}

internal data class ExpressionFragment(val start: Int, val end: Int, val tone: ExpressionTone)

internal data class ExpressionFeedback(
    val rating: Int? = null,
    val vote: ExpressionTone? = null,
    val positiveTags: Set<String> = emptySet(),
    val negativeTags: Set<String> = emptySet(),
    val note: String = "",
    val rewrite: String = "",
    val fragments: List<ExpressionFragment> = emptyList(),
    val includePreviousTurn: Boolean = false,
) {
    fun hasFeedback(): Boolean =
        rating != null || vote != null || positiveTags.isNotEmpty() || negativeTags.isNotEmpty() ||
            note.isNotBlank() || rewrite.isNotBlank() || fragments.isNotEmpty()

    fun withFragment(fragment: ExpressionFragment, reply: String): ExpressionFeedback {
        check(fragments.size < ExpressionFragmentLimit) { "一条回复最多可评价 $ExpressionFragmentLimit 个片段。" }
        check(fragment.isValidFor(reply)) { "请选择一段回复文字。" }
        check(fragments.none { it.start < fragment.end && fragment.start < it.end }) {
            "选区与已有片段重叠，请先移除已有片段。"
        }
        return copy(fragments = (fragments + fragment).sortedBy { it.start })
    }

    fun validatedFor(reply: String): ExpressionFeedback {
        check(rating == null || rating in 1..5) { "评分应为 1 到 5 星。" }
        check(listOf(positiveTags, negativeTags).all { tags -> tags.size <= 48 && tags.all(::isExpressionLabel) }) {
            "评价标签的长度或数量超出限制。"
        }
        check(note.length <= ExpressionTextLimit && rewrite.length <= ExpressionTextLimit) {
            "评价和改写各最多 $ExpressionTextLimit 字符。"
        }
        val checked = fragments.fold(copy(fragments = emptyList())) { feedback, fragment ->
            feedback.withFragment(fragment, reply)
        }
        return checked.copy(note = note.trim(), rewrite = rewrite.trim())
    }

    fun samples(reply: String): ExpressionSamples {
        val feedback = validatedFor(reply)
        val positiveFragments = feedback.fragments.filter { it.tone == ExpressionTone.Positive }
        val negativeFragments = feedback.fragments.filter { it.tone == ExpressionTone.Negative }
        val explicitApproval = rating in 4..5 || vote == ExpressionTone.Positive
        val positive = explicitApproval || positiveTags.isNotEmpty() || positiveFragments.isNotEmpty()
        val negative = rating in 1..2 || vote == ExpressionTone.Negative ||
            negativeTags.isNotEmpty() || negativeFragments.isNotEmpty()
        val isCorrected = feedback.rewrite.isNotBlank() && feedback.rewrite != reply
        val selectedPositive = positiveFragments.map { reply.substring(it.start, it.end) }
        val selectedOriginalReply = selectedPositive.joinToString("").trim() == reply.trim()
        return ExpressionSamples(
            positive = when {
                selectedOriginalReply && (negative || isCorrected) -> emptyList()
                selectedPositive.isNotEmpty() -> selectedPositive
                explicitApproval && !negative && !isCorrected -> listOf(reply)
                else -> emptyList()
            },
            negative = when {
                negativeFragments.isNotEmpty() -> negativeFragments.map { reply.substring(it.start, it.end) }
                negative && !positive -> listOf(reply)
                else -> emptyList()
            },
            correction = if (isCorrected) ExpressionCorrection(reply, feedback.rewrite) else null,
        )
    }
}

internal data class ExpressionCorrection(val original: String, val rewrite: String)

internal data class ExpressionSamples(
    val positive: List<String>,
    val negative: List<String>,
    val correction: ExpressionCorrection?,
)

private fun ExpressionFragment.isValidFor(reply: String): Boolean {
    if (start < 0 || end > reply.length || start >= end || end - start > ExpressionExcerptLimit) return false
    if (reply.getOrNull(start)?.isLowSurrogate() == true || reply.getOrNull(end)?.isLowSurrogate() == true) return false
    return reply.substring(start, end).isNotBlank()
}

internal val PositiveExpressionTags = listOf(
    "自然口语", "符合人设", "幽默有趣", "接梗能力强", "情绪真实", "回复长度合适",
    "有个人观点", "对话衔接自然", "关心恰到好处", "调侃自然", "认真且有深度", "表达具有个人特色",
)

internal val NegativeExpressionTags = listOf(
    "人机味重", "GPT 助手腔", "过度分析", "过度解释", "强行总结", "强行说教", "回复过长", "回复过短",
    "刻意撒娇", "过度讨好", "缺乏主见", "人设崩坏", "不会接梗", "强行反问", "表达重复", "情绪不连贯",
    "不合时宜地进行学习监督", "过度揣测用户心理", "不必要的免责声明", "像在扮演角色，而不像角色本人说话",
)

internal fun isExpressionLabel(label: String): Boolean =
    label.isNotBlank() && label == label.trim() && label.length <= ExpressionLabelLimit &&
        label.none(Char::isISOControl)

internal fun ExpressionTone.builtInTags(): List<String> = when (this) {
    ExpressionTone.Positive -> PositiveExpressionTags
    ExpressionTone.Negative -> NegativeExpressionTags
}

internal fun ExpressionFeedback.tags(tone: ExpressionTone): Set<String> = when (tone) {
    ExpressionTone.Positive -> positiveTags
    ExpressionTone.Negative -> negativeTags
}
