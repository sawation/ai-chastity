package com.roulete.chastity

/** Only these independently scoped tools can be offered by the local chat menu. */
internal enum class ChatLocalTool(val label: String) {
    StudyPractice("普通学习练习"), ApprovedMemory("已审核记忆"), FocusTimer("独立专注计时"),
}

internal enum class StudyPractice(val label: String, val promptText: String) {
    OneSentence("日语造句", "用户选择了本次练习：挑一个日语词造一个短句。可以给一个例句。"),
    ShortReading("短文阅读", "用户选择了本次练习：读一小段短文，再用一句话概括要点。"),
}

internal enum class FocusChange(val label: String, val seconds: Int) {
    FiveMinutes("开始 5 分钟", 300), FifteenMinutes("开始 15 分钟", 900), Stop("结束计时", 0),
}

/** A proposal is valid only in the issuing registry instance and can be consumed once. */
internal class FocusProposal internal constructor(val change: FocusChange)

internal class ChatLocalTools(
    private val mode: UnifiedConversationMode,
    private val elapsedMillis: () -> Long,
) {
    private var deadline: Long? = null
    private var proposal: FocusProposal? = null

    fun available(memoryUnlocked: Boolean): List<ChatLocalTool> = when (mode) {
        UnifiedConversationMode.Temporary -> emptyList()
        UnifiedConversationMode.Ordinary, UnifiedConversationMode.NamedOrdinary, UnifiedConversationMode.Archive -> buildList {
            add(ChatLocalTool.StudyPractice)
            if (memoryUnlocked) add(ChatLocalTool.ApprovedMemory)
            add(ChatLocalTool.FocusTimer)
        }
    }

    fun allowedPractice(selected: StudyPractice?): StudyPractice? =
        selected.takeIf { ChatLocalTool.StudyPractice in available(memoryUnlocked = false) }

    fun approvedMemory(memory: MemoryRepository?): List<RoleMemoryFact> =
        if (memory == null || ChatLocalTool.ApprovedMemory !in available(memoryUnlocked = true)) emptyList()
        else memory.reviewedFactsFor(RurikoMemoryRole)

    fun remainingSeconds(): Long = deadline?.let { end ->
        ((end - elapsedMillis()).coerceAtLeast(0) + 999) / 1_000
    } ?: 0

    fun propose(change: FocusChange): FocusProposal? {
        if (ChatLocalTool.FocusTimer !in available(memoryUnlocked = false)) return null
        if ((remainingSeconds() > 0) != (change == FocusChange.Stop)) return null
        return FocusProposal(change).also { proposal = it }
    }

    fun cancel(request: FocusProposal) {
        if (proposal === request) proposal = null
    }

    fun confirm(request: FocusProposal): Boolean {
        if (proposal !== request) return false
        proposal = null
        if ((remainingSeconds() > 0) != (request.change == FocusChange.Stop)) return false
        if (request.change == FocusChange.Stop) deadline = null
        else deadline = elapsedMillis() + request.change.seconds * 1_000L
        return true
    }
}
