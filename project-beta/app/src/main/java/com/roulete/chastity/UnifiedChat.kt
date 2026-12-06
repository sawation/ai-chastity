package com.roulete.chastity

import kotlinx.coroutines.CancellationException

internal enum class UnifiedConversationMode { Ordinary, Temporary, Archive }

internal data class UnifiedChatReply(
    val userText: String,
    val text: String,
    val at: Long,
    val diagnostics: DialoguePromptDiagnostics,
)

internal sealed interface UnifiedChatResult {
    data class Sent(val reply: UnifiedChatReply) : UnifiedChatResult
    data class Rejected(val message: String) : UnifiedChatResult
}

internal fun visibleUnifiedChatLines(
    mode: UnifiedConversationMode,
    currentPage: List<ChatLine>,
    openedRoom: ConversationSnapshot?,
    openedArchive: ConversationSnapshot?,
): List<ChatLine> = when (mode) {
    UnifiedConversationMode.Ordinary -> (openedRoom?.chatLines().orEmpty() + currentPage)
        .distinctBy(ChatLine::id).takeLast(ChatHistoryWindow)
    UnifiedConversationMode.Temporary -> currentPage
    UnifiedConversationMode.Archive -> openedArchive?.chatLines(selectedVersionsOnly = true).orEmpty()
}

private fun ConversationSnapshot.chatLines(selectedVersionsOnly: Boolean = false): List<ChatLine> =
    messages.filter { message ->
        message.kind != ConversationMessageKind.Feedback &&
            (!selectedVersionsOnly || message.role == ConversationRole.User || message.selected)
    }.map { message ->
        ChatLine(
            role = if (message.role == ConversationRole.User) "user" else "assistant",
            text = message.text.orEmpty(),
            at = message.atMillis ?: 0L,
            imagePath = message.attachmentRef,
            id = message.legacyRowId ?: message.id,
            expressionProvider = message.provider,
            expressionModel = message.model,
        )
    }

/** Default send path. It receives only an isolated model endpoint and local reference readers. */
internal class UnifiedChat(
    private val expressions: suspend (String) -> DialogueReference = { DialogueReference() },
) {
    suspend fun send(
        mode: UnifiedConversationMode,
        input: String,
        attachmentCount: Int,
        confirmedAttachments: Boolean,
        useExpressions: Boolean,
        memory: RoleMemorySource?,
        endpoint: DialogueTextEndpoint?,
        at: Long = System.currentTimeMillis(),
        archive: DialogueV2History? = null,
    ): UnifiedChatResult {
        val text = input.trim()
        if (endpoint == null) return UnifiedChatResult.Rejected("当前模型没有已确认的对话入口。")
        if (attachmentCount !in 0..4 || (attachmentCount > 0 && !confirmedAttachments)) {
            return UnifiedChatResult.Rejected("请先确认本次要发送的普通图片。")
        }
        if (mode == UnifiedConversationMode.Archive && attachmentCount > 0) {
            return UnifiedChatResult.Rejected("这个加密档案目前只收录文字。")
        }
        if ((mode == UnifiedConversationMode.Archive) != (archive != null)) {
            return UnifiedChatResult.Rejected("请先解锁要使用的对话档案。")
        }
        if (text.length > DialogueV2InputLimit || (text.isNotEmpty() && !DialogueTextBoundary.acceptsUserText(text)) ||
            (text.isEmpty() && attachmentCount == 0)
        ) {
            return UnifiedChatResult.Rejected("请输入普通聊天文字，最多 $DialogueV2InputLimit 字符。")
        }
        val snapshot = if (archive == null) null else {
            localOrNull { archive.load() } ?: return UnifiedChatResult.Rejected("无法读取这个档案，请重新解锁。")
        }
        val useLocalReferences = mode != UnifiedConversationMode.Temporary
        val reference = if (useLocalReferences && useExpressions && DialoguePolicy.choose(text).supportsExpressionReference) {
            localOrNull { expressions(text) }
        } else null
        val facts = if (useLocalReferences && memory != null && text.isNotBlank()) {
            localOrNull { memory.relevantFacts(RurikoMemoryRole, text) }.orEmpty()
        } else emptyList()

        val prompt = try {
            DialoguePromptBuilder.build(
                text,
                history = emptyList(),
                useRecentContext = false,
                reference = reference,
                memoryFacts = facts,
                useCuratedRuriko = true,
                attachmentCount = attachmentCount,
            )
        } catch (_: IllegalArgumentException) {
            return UnifiedChatResult.Rejected("本次文字超过对话长度限制。")
        }
        val reply = try {
            endpoint.completeText(prompt.text).trim()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return UnifiedChatResult.Rejected("本次未收到回复，可稍后重试。")
        }
        if (reply.length > DialogueV2ReplyLimit || !DialogueTextBoundary.acceptsReply(reply)) {
            return UnifiedChatResult.Rejected("模型没有返回可显示的普通文字。")
        }
        if (archive != null && snapshot != null) {
            val turns = (snapshot.turns + DialogueV2Turn(text, reply)).takeLast(DialogueV2HistoryLimit)
            if (localOrNull { archive.save(snapshot.revision, turns) } == null) {
                return UnifiedChatResult.Rejected("未能将回复保存到档案，请重新打开档案后再试。")
            }
        }
        val marker = if (text.isBlank()) "（发了 $attachmentCount 张照片）" else "（附了 $attachmentCount 张照片）"
        val displayText = if (attachmentCount == 0) text else listOf(text, marker).filter(String::isNotEmpty).joinToString("\n")
        return UnifiedChatResult.Sent(UnifiedChatReply(displayText, reply, at, prompt.diagnostics))
    }

    private suspend fun <T> localOrNull(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
