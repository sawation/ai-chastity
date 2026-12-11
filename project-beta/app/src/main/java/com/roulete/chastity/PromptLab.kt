package com.roulete.chastity

import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal val PromptLabQuestions = listOf(
    "你是谁？", "今天不想学习了。", "主人最好了。", "你是笨蛋。",
    "嘿嘿，我偏要多学习一会儿。", "考了N1，不过估计有点难过。", "我觉得你说错了。", "你输了。",
)

internal enum class PromptLabGroup(val label: String) {
    A("无人设"), B("核心"), C("核心、语言、关系和示例"), D("完整聊天模块");

    fun defaults(): PromptLabConfig {
        val core = listOf(RurikoV4TextModule.System, RurikoV4TextModule.Core)
        return when (this) {
            A -> PromptLabConfig(emptyList(), 0)
            B -> PromptLabConfig(core, 0)
            C -> PromptLabConfig(core + listOf(RurikoV4TextModule.Speech, RurikoV4TextModule.Relationship), 1)
            D -> PromptLabConfig(RurikoV4TextModule.entries.toList(), 1)
        }
    }
}

/** Only reviewed language directions can enter the temporary experiment system message. */
internal val PromptLabStyleLines = listOf(
    "尽量用贴近聊天的短句。",
    "需要解释时先说具体结论。",
    "以话题本身为起点，少用固定开场。",
    "只在有自然衔接时追问。",
    "遇到对方开玩笑时，先看看有没有可以接住的细节。",
)

internal data class PromptLabConfig(
    val modules: List<RurikoV4TextModule>,
    val exampleLimit: Int,
    val styleDraft: String = "",
) {
    fun toggle(module: RurikoV4TextModule): PromptLabConfig =
        copy(modules = if (module in modules) modules - module else modules + module)

    fun move(module: RurikoV4TextModule, offset: Int): PromptLabConfig {
        val source = modules.indexOf(module)
        val destination = source + offset
        if (source == -1 || destination !in modules.indices) return this
        return copy(modules = modules.toMutableList().apply { add(destination, removeAt(source)) })
    }
}

internal class PromptLabPlan(config: PromptLabConfig, val memoryLimit: Int) {
    val modules = config.modules.distinct().toList()
    val exampleLimit = config.exampleLimit
    val styleLines: List<String>

    init {
        require(exampleLimit in 0..2 && memoryLimit in 0..2)
        require(config.styleDraft.length <= 240)
        styleLines = config.styleDraft.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
        require(styleLines.all { it in PromptLabStyleLines }) { "临时文案只接受已审核的实验句式。" }
    }
}

internal enum class PromptLabMetric(val label: String, val minimum: Int = 1, val maximum: Int = 5) {
    Identity("人格辨识"), Colloquial("自然口语"), Play("接梗"), Continuity("关系连续性"), Initiative("主动性"),
    AssistantVoice("助手腔", 0, 2), Overcomfort("过度安慰", 0, 2), Preaching("说教", 0, 2),
}

internal enum class PromptLabOrigin { Live, Simulated }
internal data class PromptLabModel(val model: String, val effort: String, val sendAvailable: Boolean)
internal data class PromptLabSlot(val group: PromptLabGroup, val question: Int)
internal data class PromptLabLocalContext(
    val history: List<DialogueV2Turn> = emptyList(),
    val approvedFacts: List<RoleMemoryFact> = emptyList(),
)
internal data class PromptLabRecord(
    val id: UUID,
    val slot: PromptLabSlot,
    val fingerprint: String,
    val response: String,
    val origin: PromptLabOrigin,
    val usage: PromptUsage?,
    val scores: Map<PromptLabMetric, Int> = emptyMap(),
)

internal class PromptLabPreview internal constructor(
    internal val owner: UUID,
    internal val epoch: Long,
    val slot: PromptLabSlot,
    val question: String,
    val wire: String,
    val diagnostics: DialoguePromptDiagnostics,
    val localOnly: Boolean,
    internal val fingerprint: String,
    internal val prompt: DialoguePrompt,
)

internal class PromptLabConfirmation internal constructor(internal val preview: PromptLabPreview) {
    val message = "将使用当前 ChatGPT 订阅模型发送这一条合成测试，可能消耗额度。"
    val question get() = preview.question
    val group get() = preview.slot.group
}

internal sealed interface PromptLabAttempt {
    data class Completed(val record: PromptLabRecord) : PromptLabAttempt
    data object Failed : PromptLabAttempt
    data object Discarded : PromptLabAttempt
}

/** In-memory experiment state. It is independent of the chat writer, memories, payment, and tools. */
internal class PromptLabSession(
    private val model: PromptLabModel,
    private val packaged: RurikoSkillRouter,
    workingCopy: SafeRoleVersion? = null,
) {
    private val persona = if (workingCopy == null) packaged else packaged.withWorkingCopy(workingCopy)
    val roleVersion: String = persona.versionLabel
    val comparesBuiltin: Boolean = workingCopy?.pack?.let { it.lines.isNotEmpty() || it.styles.isNotEmpty() || it.markdown != null } == true

    private val owner = UUID.randomUUID()
    private var epoch = 0L
    private var pending: PromptLabConfirmation? = null
    private var running: PromptLabConfirmation? = null
    private val results = mutableMapOf<PromptLabSlot, PromptLabRecord>()

    fun preview(
        slot: PromptLabSlot,
        config: PromptLabConfig,
        memoryLimit: Int = 0,
        localContext: PromptLabLocalContext? = null,
    ): PromptLabPreview {
        val revision = synchronized(this) { epoch }
        val question = PromptLabQuestions[slot.question]
        val draft = draft(question, config, memoryLimit, localContext, persona)
        val body = SiwcResponses.dialogueBody(model.model, model.effort, draft)
        val wire = JSONObject(body.toString(Charsets.UTF_8)).apply {
            if (localContext != null) {
                getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0)
                    .put("text", "本机会话上下文已隐藏。当前题目：$question")
            }
        }.toString(2)
        return PromptLabPreview(owner, revision, slot, question, wire, draft.diagnostics, localContext != null,
            dialogueFingerprint(body), draft)
    }

    fun builtinEstimate(
        slot: PromptLabSlot,
        config: PromptLabConfig,
        memoryLimit: Int,
        localContext: PromptLabLocalContext?,
    ): Int? = if (comparesBuiltin) {
        draft(PromptLabQuestions[slot.question], config, memoryLimit, localContext, packaged).diagnostics.estimatedTokens
    } else null

    private fun draft(
        question: String,
        config: PromptLabConfig,
        memoryLimit: Int,
        localContext: PromptLabLocalContext?,
        router: RurikoSkillRouter,
    ): DialoguePrompt {
        val plan = PromptLabPlan(config, memoryLimit)
        val history = localContext?.history.orEmpty().filter(DialogueContextBuilder::safeForContext).takeLast(2)
        return DialoguePromptBuilder.experiment(question, history, localContext?.approvedFacts.orEmpty(), router, plan)
    }

    @Synchronized
    fun requestConsent(preview: PromptLabPreview): PromptLabConfirmation? {
        if (!model.sendAvailable || preview.owner != owner || preview.epoch != epoch || preview.localOnly || running != null) return null
        return PromptLabConfirmation(preview).also { pending = it }
    }

    @Synchronized
    fun cancelConsent(ticket: PromptLabConfirmation) {
        if (pending === ticket) pending = null
    }

    @Synchronized
    fun allowsWrite(ticket: PromptLabConfirmation): Boolean = running === ticket && ticket.preview.epoch == epoch

    suspend fun send(
        ticket: PromptLabConfirmation,
        endpoint: DialogueTextEndpoint,
        origin: PromptLabOrigin = PromptLabOrigin.Live,
        usage: () -> PromptUsage? = { null },
    ): PromptLabAttempt {
        synchronized(this) {
            if (pending !== ticket || running != null || ticket.preview.epoch != epoch) return PromptLabAttempt.Discarded
            pending = null
            running = ticket
        }
        return try {
            val reply = endpoint.completePrompt(ticket.preview.prompt).trim()
            synchronized(this) {
                if (!allowsWrite(ticket)) return@synchronized PromptLabAttempt.Discarded
                if (reply.length > DialogueV2ReplyLimit || !DialogueTextBoundary.acceptsReply(reply) ||
                    !DialogueTextBoundary.acceptsUserText(reply)) {
                    return@synchronized PromptLabAttempt.Failed
                }
                val slot = ticket.preview.slot
                val result = PromptLabRecord(UUID.randomUUID(), slot, ticket.preview.fingerprint, reply, origin, usage())
                results[slot] = result
                PromptLabAttempt.Completed(result)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (allowsWrite(ticket)) PromptLabAttempt.Failed else PromptLabAttempt.Discarded
        } finally {
            synchronized(this) { if (running === ticket) running = null }
        }
    }

    @Synchronized
    fun record(preview: PromptLabPreview): PromptLabRecord? = results[preview.slot]?.takeIf {
        preview.owner == owner && preview.epoch == epoch && it.fingerprint == preview.fingerprint && !preview.localOnly
    }

    @Synchronized
    fun score(record: PromptLabRecord, metric: PromptLabMetric, value: Int): PromptLabRecord? {
        val current = results[record.slot] ?: return null
        if (current.id != record.id || value !in metric.minimum..metric.maximum) return null
        return current.copy(scores = current.scores + (metric to value)).also { results[record.slot] = it }
    }

    @Synchronized
    fun clear() {
        epoch++
        pending = null
        results.clear()
    }
}
