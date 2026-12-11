package com.roulete.chastity

import java.util.UUID
import org.json.JSONObject

internal enum class LabDispatchStep(val message: String) {
    AwaitingConfirmation("等待你在底部确认一轮。本轮尚未发送。"),
    ConfirmationCancelled("已取消确认。本轮未发送。"),
    ClientCancelled("已在确认写出请求前取消。本机没有写出记录。"),
    Preparing("已确认，正在检查授权和准备本轮。"),
    Connecting("已保存请求体，正在连接。尚未确认请求体已写出。"),
    AwaitingSse("客户端已写出请求体，正在等待完整 SSE 回复。"),
    WrongProvider("当前不是 ChatGPT SIWC。请先在设置选择该接入。本次未发送。"),
    SignInRequired("请登录原实验使用的 ChatGPT 账户。本次未发送。"),
    SubscriptionConsent("请在设置确认使用 ChatGPT 订阅额度。本次未发送。"),
    AuthorizationUnavailable("登录凭证或订阅许可未能就绪。请检查原账户。本次未发送。"),
    ModelUnavailable("锁定的模型或推理选项尚未在当前账户确认。请刷新本页模型菜单。本次未发送。"),
    ForegroundRequired("应用不在可发送的前台状态。返回后请重新确认。本次未发送。"),
    AccountChanged("账户已改变。请回到原实验账户。本次未发送。"),
    Busy("另一轮仍在处理。本次未新增请求。"),
    QueueChanged("队列或轮次已变化。请刷新后重新确认。本次未发送。"),
    StorageFailure("无法保存本轮记录。请检查存储并刷新进度。"),
    PromptRejected("计划的正文或输入未能通过组装和安全校验。本次未发送。"),
    BudgetTooSmall("输入预算装不下完整核心，请用更大的预算新建计划。本次未发送。"),
    Incomplete("未获得完整 SSE 回复，无法确认本轮是否已由服务端处理。"),
    ProviderIncomplete("服务明确返回未完成。本轮没有可用回复，已保留实际用量。"),
    ProviderError("服务返回错误，已暂停。请查看本轮 HTTP 状态。"),
    OutputRejected("收到的内容未通过本机输出校验，已暂停。"),
    Completed("已收齐并保存本轮回复。"),
}

internal class LabDispatchRejected(val step: LabDispatchStep) : IllegalStateException(step.message)

internal data class LabDispatch(val step: LabDispatchStep, val at: Long = System.currentTimeMillis(), val confirmation: UUID? = null,
    val requiredTokens: Int? = null, val detail: String? = null) {
    fun json() = JSONObject().put("step", step.name).put("at", at).put("confirmation", confirmation?.toString()).put("requiredTokens", requiredTokens).put("detail", detail)
    companion object {
        fun from(row: JSONObject) = LabDispatch(LabDispatchStep.valueOf(row.getString("step")), row.getLong("at"),
            (row.opt("confirmation") as? String)?.let(UUID::fromString), (row.opt("requiredTokens") as? Number)?.toInt(), row.opt("detail") as? String)
    }
}

internal class LabBudgetExceeded(val requiredTokens: Int, val limit: Int) : IllegalArgumentException(
    "完整核心与当前输入至少需要约 $requiredTokens tokens；本次上限为 $limit。",
)

internal fun modelWindowDescription(model: String): String = when (model) {
    "gpt-6.2-sol" -> "公开模型规格：窗口 1,050,000，最大输入 922,000；本账户 SIWC 实际窗口未确认。"
    else -> "模型上下文窗口：未确认。"
}

internal data class LabSendTicket(val id: UUID, val runId: UUID, val slot: LabSlot, val retry: Boolean, val preview: LabPreviewRevision? = null)

internal fun labDispatchGate(
    foreground: Boolean, provider: String, linked: Boolean, sameAccount: Boolean,
    confirmed: Boolean, modelAllowed: Boolean, busy: Boolean,
): LabDispatchStep? = when {
    !foreground -> LabDispatchStep.ForegroundRequired
    provider != "chatgpt" -> LabDispatchStep.WrongProvider
    !linked -> LabDispatchStep.SignInRequired
    !sameAccount -> LabDispatchStep.AccountChanged
    !confirmed -> LabDispatchStep.SubscriptionConsent
    !modelAllowed -> LabDispatchStep.ModelUnavailable
    busy -> LabDispatchStep.Busy
    else -> null
}
