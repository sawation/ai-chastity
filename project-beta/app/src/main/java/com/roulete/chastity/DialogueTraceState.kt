package com.roulete.chastity

/** A per-request observation. Only the turns already selected for the wire are eligible. */
internal enum class DialogueTraceState(val reason: String, val guidance: String) {
    FollowUp("当前消息是续问，且请求已纳入上轮对话", "根据已经提供的上一轮内容接住指代。"),
    SameTopic("当前与上一轮用户消息共享多个连续字词片段", "沿着用户当前提到的共同细节回应。"),
    ChangedScene("最近两条用户消息匹配到不同的会话场景", "优先当前话题，按需要再引用前文。");

    val prompt get() = "\n本机会话观察（仅供组织文字）：$guidance"

    companion object {
        fun derive(input: String, sent: List<DialogueV2Turn>): DialogueTraceState? {
            val previous = sent.lastOrNull() ?: return null
            if (input.isBlank()) return null
            val scene = DialoguePolicy.choose(input)
            return when {
                scene == DialogueScene.Continue -> FollowUp
                labRelevance(input.take(500), previous.user.take(500)) >= 2 -> SameTopic
                scene != DialoguePolicy.choose(previous.user) -> ChangedScene
                else -> null
            }
        }
    }
}
