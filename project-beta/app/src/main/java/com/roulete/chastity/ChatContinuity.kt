package com.roulete.chastity

internal data class ChatContinuity(
    val enabled: Boolean = true,
    val rounds: Int = 20,
    val inputTokens: Int = 6000,
    val examples: Boolean = true,
    val condensedRole: Boolean = false,
) {
    init {
        require(rounds in 1..60)
        require(inputTokens in 2000..32000)
    }
}

internal fun validChatScope(scope: String): Boolean =
    scope.length == 64 && scope.all { it in "0123456789abcdef" }

internal fun verifiedSiwcChatScope(subject: String): String =
    dialogueFingerprint("project-beta:siwc:conversation:v1:$subject")
