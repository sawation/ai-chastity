package com.roulete.chastity

import java.text.Normalizer
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val PromptSnapshotLimit = 12
internal const val PromptSnapshotMaxBytes = 32 * 1024
internal const val PromptSnapshotRetentionMillis = 7L * 24 * 60 * 60 * 1000

internal enum class PromptWireRole { Instructions, System, Developer, User, Assistant }
internal enum class PromptWireOutcome { Completed, HttpFailure, Unfinished, Cancelled, Pending }
internal data class PromptWirePart(
    val kind: String, val name: String, val characters: Int, val tokens: Int, val preview: String?,
    val localText: String? = null,
)
internal data class PromptWireMessage(val role: PromptWireRole, val parts: List<PromptWirePart>, val atMillis: Long? = null)
internal data class PromptImageSize(val width: Int, val height: Int)
internal data class PromptUsage(val input: Int?, val output: Int?, val total: Int?, val reasoning: Int? = null)
internal data class ReplyPromptKey(val conversationId: String, val messageId: String, val version: Int)
internal data class ReplyPromptSnapshot(
    val requestId: UUID,
    val sentAt: Long,
    val elapsedMillis: Long,
    val model: String?,
    val effort: String?,
    val pack: String?,
    val limit: Int?,
    val httpStatus: Int?,
    val outcome: PromptWireOutcome,
    val usage: PromptUsage?,
    val messages: List<PromptWireMessage>,
    val skipped: List<PromptSelection>,
    val tokenLimit: Int? = null,
    val outputReserve: Int? = null,
    val inputEstimate: Int? = null,
    val personaIntegrity: PersonaManifest? = null,
    val sourceChoices: List<PromptSelection> = emptyList(),
) {
    fun retainedAt(now: Long): Boolean = sentAt in (now - PromptSnapshotRetentionMillis)..now
}

internal class PromptMemory {
    private val rows = LinkedHashMap<ReplyPromptKey, ReplyPromptSnapshot>()

    fun put(key: ReplyPromptKey, snapshot: ReplyPromptSnapshot) {
        rows[key] = snapshot
        while (rows.size > PromptSnapshotLimit) rows.remove(rows.keys.first())
    }

    fun get(key: ReplyPromptKey, now: Long = System.currentTimeMillis()): ReplyPromptSnapshot? =
        rows[key]?.takeIf { it.retainedAt(now) }

    fun clear() = rows.clear()
}

/** Given only the final request body and local section boundaries. It cannot access the HTTP connection or headers. */
internal class PromptRequestCapture(
    private val clock: () -> Long = System::currentTimeMillis,
    private val ticker: () -> Long = System::nanoTime,
    private val beforeRequest: ((ReplyPromptSnapshot) -> Unit)? = null,
    private val afterRequest: ((ReplyPromptSnapshot) -> Unit)? = null,
    private val capturePrivateText: Boolean = false,
    private val beforeProjection: ((ByteArray) -> Unit)? = null,
    private val onBodyWritten: (() -> Unit)? = null,
    private val onStreamCompleted: ((String, ReplyPromptSnapshot) -> Unit)? = null,
) {
    private var prepared: ReplyPromptSnapshot? = null
    private var committed: ReplyPromptSnapshot? = null
    private var journalEntry: ReplyPromptSnapshot? = null
    var storageFailed: Boolean = false
        private set
    private var startedNanos: Long = 0
    private var status: Int? = null
    private var usage: PromptUsage? = null
    var snapshot: ReplyPromptSnapshot? = null
        private set

    fun prepare(bytes: ByteArray, diagnostics: DialoguePromptDiagnostics, imageSizes: List<PromptImageSize>, historyTimes: List<Long?> = emptyList()) {
        committed = null
        journalEntry = null
        storageFailed = false
        status = null
        usage = null
        snapshot = null
        prepared = runCatching {
            beforeProjection?.invoke(bytes)
            val final = JSONObject(bytes.toString(Charsets.UTF_8))
            val sections = diagnostics.inspectedSections
            val privateKinds = setOf(PromptSectionKind.CurrentInput, PromptSectionKind.History)
            val (userSections, instructions) = sections.partition { it.kind in privateKinds }
            val order = buildList {
                (final.opt("instructions") as? String)?.let {
                    add(PromptWireMessage(PromptWireRole.Instructions, wireParts(it, instructions, capturePrivateText)))
                }
                val input = final.getJSONArray("input")
                var imageIndex = 0
                for (index in 0 until minOf(input.length(), 121)) {
                    val message = input.getJSONObject(index)
                    val role = when (message.optString("role")) {
                        "system" -> PromptWireRole.System
                        "developer" -> PromptWireRole.Developer
                        "user" -> PromptWireRole.User
                        "assistant" -> PromptWireRole.Assistant
                        else -> continue
                    }
                    val content = when (val value = message.opt("content")) {
                        is JSONArray -> value
                        is String -> JSONArray().put(SiwcResponses.text(value))
                        else -> JSONArray()
                    }
                    val parts = buildList {
                        for (position in 0 until minOf(content.length(), 12)) {
                            val part = content.optJSONObject(position) ?: continue
                            when (part.optString("type")) {
                                "input_text" -> (part.opt("text") as? String)?.let {
                                    val historical = index < input.length() - 1 && role in setOf(PromptWireRole.User, PromptWireRole.Assistant)
                                    val kind = when {
                                        historical -> PromptSectionKind.History
                                        role == PromptWireRole.User && diagnostics.hasEarlierSummary && position == 0 -> PromptSectionKind.EarlierSummary
                                        role == PromptWireRole.User && diagnostics.inputTokenBudget != null -> PromptSectionKind.CurrentInput
                                        else -> null
                                    }
                                    if (kind != null) {
                                        add(PromptWirePart(kind.name, kind.label, it.length, estimateDialogueTokens(it), null,
                                            it.takeIf { capturePrivateText }?.let(::redactLocalPromptText)))
                                    } else addAll(wireParts(it, userSections.takeIf { role == PromptWireRole.User }.orEmpty(), capturePrivateText))
                                }
                                "input_image" -> {
                                    val bounds = imageSizes.getOrNull(imageIndex++)
                                    val format = if (part.optString("image_url").startsWith("data:image/jpeg;")) "JPEG 图片" else "图片"
                                    val name = if (bounds == null) format else "$format ${bounds.width}×${bounds.height}"
                                    add(PromptWirePart("image", name, 0, 0, null))
                                }
                            }
                        }
                    }
                    add(PromptWireMessage(role, parts, historyTimes.getOrNull(index / 2).takeIf { index < input.length() - 1 }))
                }
            }
            val skipped = diagnostics.skippedSections.take(24).map {
                PromptSelection(safeLabel(it.name), safeLabel(it.reason))
            }
            ReplyPromptSnapshot(
                UUID.randomUUID(), 0, 0,
                safeIdentifier(final.opt("model") as? String),
                (final.optJSONObject("reasoning")?.opt("effort") as? String)?.takeIf { it in allowedEfforts },
                diagnostics.personaVersion?.takeIf(::isKnownRurikoPack), diagnostics.characterLimit.takeIf { diagnostics.inputTokenBudget == null },
                null, PromptWireOutcome.Unfinished, null, order, skipped, diagnostics.inputTokenBudget,
                diagnostics.outputTokenReserve, diagnostics.estimatedInputTokens,
                diagnostics.personaManifest?.let { verifyPersonaInstructions(final.getString("instructions"), diagnostics) },
                diagnostics.sourceChoices.take(32).map { PromptSelection(safeLabel(it.name), safeLabel(it.reason)) },
            )
        }.getOrNull()
    }

    fun beforeTransport() {
        if (beforeRequest == null) return
        val row = prepared?.copy(sentAt = clock(), outcome = PromptWireOutcome.Pending) ?: throw PromptJournalException()
        try {
            beforeRequest.invoke(row)
            journalEntry = row
            startedNanos = ticker()
        } catch (_: Exception) {
            throw PromptJournalException()
        }
    }

    // Called after closing the body stream. Failed sign-in or failed body writes produce no snapshot.
    fun bodyWritten() {
        val projected = prepared ?: return
        committed = projected.copy(sentAt = journalEntry?.sentAt ?: clock())
        prepared = null
        if (journalEntry == null) startedNanos = ticker()
        onBodyWritten?.invoke()
    }

    fun httpStatus(value: Int) { if (value in 100..599) status = value }
    fun completedUsage(value: PromptUsage?) { usage = value }

    fun streamCompleted(reply: String, value: PromptUsage?) {
        usage = value
        val final = projectOutcome(PromptWireOutcome.Completed)
        if (final?.httpStatus?.let { it in 200..299 } == true && committed != null) onStreamCompleted?.invoke(reply, final)
    }

    private fun projectOutcome(outcome: PromptWireOutcome): ReplyPromptSnapshot? = (committed ?: journalEntry)?.copy(
            elapsedMillis = ((ticker() - startedNanos) / 1_000_000).coerceAtLeast(0),
            httpStatus = status,
            outcome = if (status?.let { it !in 200..299 } == true) PromptWireOutcome.HttpFailure else outcome,
            usage = usage,
        )

    fun finish(outcome: PromptWireOutcome) {
        val completed = projectOutcome(outcome)
        snapshot = completed
        if (journalEntry != null && completed != null) {
            storageFailed = runCatching { afterRequest?.invoke(completed) }.isFailure
        }
        journalEntry = null
        committed = null
        prepared = null
    }
}

private val allowedEfforts = setOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")
private val modelId = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")
private val modelFamilies = Regex("^(?:gpt-|o[134](?:-|$)|chatgpt-|codex-|synthetic-model$)", RegexOption.IGNORE_CASE)
private fun safeIdentifier(value: String?): String? =
    value?.takeIf { modelId.matches(it) && modelFamilies.containsMatchIn(it) && !promptSecret.containsMatchIn(it) }

private val promptSecret = Regex(
    """(?i)bearer\s|authorization|cookie|api[_ -]?key|token|password|client[_ -]?secret|(?:sk|sess|ghp|gho|github_pat)[-_][A-Za-z0-9_-]+|eyJ[A-Za-z0-9_-]+\.|data:|密钥|密码|口令|凭证|隐私|私密|访问权|设备|限制人身|处罚|钥匙|[A-Za-z0-9_+/=-]{22,}""",
)

private fun safeLabel(value: String): String =
    if (value.length > 100 || promptSecret.containsMatchIn(Normalizer.normalize(value, Normalizer.Form.NFKC))) "已隐藏" else value

private val restrictedPrivateLine = Regex(
    """(?i)\b(?:ssh-|private[_ -]?key|secret|passphrase|otp|pin|session[_ -]?id|set-cookie|auth|credential)\b|-----|(?:@[^\s]+\.)|(?:https?://)|(?:\+?\d[\d(). -]{6,}\d)|(?:[A-Za-z0-9+/_=-]\s*){24,}""",
)

internal fun redactLocalPromptText(text: String): String = text.splitToSequence('\n').joinToString("\n") { line ->
    val normalized = Normalizer.normalize(line, Normalizer.Form.NFKC).filterNot { Character.getType(it) == Character.FORMAT.toInt() }
    if (promptSecret.containsMatchIn(normalized) || restrictedPrivateLine.containsMatchIn(normalized) ||
        normalized.any { it.isISOControl() && it != '\t' && it != '\r' }) "〔敏感行已隐藏〕" else line
}

private fun wireParts(actual: String, sections: List<PromptInspectionSection>, capturePrivateText: Boolean): List<PromptWirePart> {
    if (actual.length != sections.sumOf { it.characters }) {
        return listOf(PromptWirePart("text", "正文已隐藏", actual.length, estimateDialogueTokens(actual), null))
    }
    var offset = 0
    return sections.map { section ->
        val fragment = actual.substring(offset, offset + section.characters)
        offset += section.characters
        val sensitive = section.kind.name in localTextKinds
        val preview = if (section.preview == null || sensitive) null else redactPromptPreview(fragment)
            .takeIf { it == section.preview }
        PromptWirePart(section.kind.name, safeLabel(section.name), fragment.length, estimateDialogueTokens(fragment), preview,
            fragment.takeIf { sensitive && capturePrivateText }?.let(::redactLocalPromptText))
    }
}

internal fun JSONObject.promptUsage(): PromptUsage? {
    fun count(field: String): Int? = opt(field).let { value ->
        (value as? Number)?.toDouble()?.takeIf { it >= 0 && it <= Int.MAX_VALUE && it % 1 == 0.0 }?.toInt()
    }
    val reasoning = optJSONObject("output_tokens_details")?.opt("reasoning_tokens") as? Number
    val value = PromptUsage(count("input_tokens"), count("output_tokens"), count("total_tokens"),
        reasoning?.toDouble()?.takeIf { it >= 0 && it <= Int.MAX_VALUE && it % 1 == 0.0 }?.toInt())
    return value.takeIf { it.input != null || it.output != null || it.total != null || it.reasoning != null }
}

internal fun redactPromptPreview(text: String): String = text.trimStart('\n').lineSequence().joinToString("\n") { line ->
    if (promptSecret.containsMatchIn(Normalizer.normalize(line, Normalizer.Form.NFKC))) "〔敏感行已隐藏〕" else line
}

internal fun ReplyPromptSnapshot.encodePromptSnapshot(): JSONObject = JSONObject()
    .put("request", requestId.toString())
    .put("sent", sentAt)
    .put("elapsed", elapsedMillis)
    .put("model", model)
    .put("effort", effort)
    .put("pack", pack)
    .put("legacyCharacterLimit", limit?.takeIf { tokenLimit == null })
    .put("tokenLimit", tokenLimit)
    .put("outputReserve", outputReserve)
    .put("inputEstimate", inputEstimate)
    .put("personaIntegrity", personaIntegrity?.json())
    .apply { if (sourceChoices.isNotEmpty()) put("sourceChoices", JSONArray(sourceChoices.map { JSONObject().put("name", it.name).put("reason", it.reason) })) }
    .put("status", httpStatus)
    .put("result", outcome.name)
    .put("usage", usage?.let {
        JSONObject().put("input_tokens", it.input).put("output_tokens", it.output).put("total_tokens", it.total)
            .put("output_tokens_details", it.reasoning?.let { reason -> JSONObject().put("reasoning_tokens", reason) })
    })
    .put("messages", JSONArray(messages.map { message ->
        JSONObject().put("role", message.role.name).put("chatAt", message.atMillis).put("parts", JSONArray(message.parts.map { part ->
            JSONObject().put("kind", part.kind).put("name", part.name).put("characters", part.characters)
                .put("tokens", part.tokens).put("preview", part.preview)
        }))
    }))
    .put("skipped", JSONArray(skipped.map { JSONObject().put("name", it.name).put("reason", it.reason) }))

internal fun JSONObject.decodePromptSnapshot(): ReplyPromptSnapshot = ReplyPromptSnapshot(
    UUID.fromString(getString("request")), getLong("sent"), getLong("elapsed"),
    safeIdentifier(opt("model") as? String), (opt("effort") as? String)?.takeIf { it in allowedEfforts },
    (opt("pack") as? String)?.takeIf(::isKnownRurikoPack),
    ((opt("legacyCharacterLimit") ?: opt("limit")) as? Number)?.toInt()?.takeIf { !has("tokenLimit") }, (opt("status") as? Number)?.toInt(),
    PromptWireOutcome.valueOf(getString("result")), optJSONObject("usage")?.promptUsage(),
    getJSONArray("messages").objects(122).map { message ->
        PromptWireMessage(PromptWireRole.valueOf(message.getString("role")), message.getJSONArray("parts").objects(40).map { part ->
            PromptWirePart(
                part.getString("kind"), safeLabel(part.getString("name")), part.getInt("characters"), part.getInt("tokens"),
                (part.opt("preview") as? String)?.let(::redactPromptPreview),
            )
        }, (message.opt("chatAt") as? Number)?.toLong())
    },
    getJSONArray("skipped").objects(24).map { PromptSelection(safeLabel(it.getString("name")), safeLabel(it.getString("reason"))) },
    (opt("tokenLimit") as? Number)?.toInt(),
    (opt("outputReserve") as? Number)?.toInt(),
    (opt("inputEstimate") as? Number)?.toInt(),
    optJSONObject("personaIntegrity")?.let(PersonaManifest::from),
    optJSONArray("sourceChoices")?.objects(32)?.map { PromptSelection(safeLabel(it.getString("name")), safeLabel(it.getString("reason"))) }.orEmpty(),
)

internal fun ReplyPromptSnapshot.encodeLocalText(): JSONArray = JSONArray(messages.map { message ->
    JSONArray(message.parts.map { it.localText ?: JSONObject.NULL })
})

internal fun ReplyPromptSnapshot.withLocalText(text: JSONArray): ReplyPromptSnapshot {
    require(text.length() == messages.size)
    return copy(messages = messages.mapIndexed { index, message ->
        val row = text.getJSONArray(index)
        require(row.length() == message.parts.size)
        message.copy(parts = message.parts.mapIndexed { partIndex, part ->
            val value = (row.opt(partIndex) as? String)?.let(::redactLocalPromptText)
            part.copy(localText = value.takeIf { part.kind in localTextKinds })
        })
    })
}

internal enum class PromptLocalField(val label: String, val kinds: Set<String>) {
    Current("当前消息", setOf("CurrentInput")),
    History("历史与摘录", setOf("History", "EarlierSummary")),
    References("记忆与任务", setOf("Memory", "StudyTask")),
    Role("本机角色正文", setOf("UserRole")),
}

private val localTextKinds = PromptLocalField.entries.flatMap { it.kinds }.toSet()

private fun JSONArray.objects(limit: Int): List<JSONObject> =
    (0 until minOf(length(), limit)).map { getJSONObject(it) }

internal fun List<DialogueV2Turn>.retainPromptSnapshots(now: Long = System.currentTimeMillis()): List<DialogueV2Turn> {
    val newest = flatMap { it.promptSnapshots.values }.filter { it.retainedAt(now) }
        .sortedByDescending { it.sentAt }.take(PromptSnapshotLimit)
    var remaining = PromptSnapshotMaxBytes
    val retained = buildSet {
        for (record in newest) {
            val bytes = record.encodePromptSnapshot().toString().toByteArray(Charsets.UTF_8).size
            if (bytes <= remaining) {
                add(record.requestId)
                remaining -= bytes
            }
        }
    }
    return map { turn -> turn.copy(promptSnapshots = turn.promptSnapshots.filterValues { it.requestId in retained }) }
}

/** Exports the captured projection. User/history text and unknown content remain missing. */
internal fun ReplyPromptSnapshot.reviewedDocument(type: ReviewedDocumentType): ReviewedDocument {
    val clean = copy(
        model = safeIdentifier(model),
        pack = pack?.takeIf(::isKnownRurikoPack),
        effort = effort?.takeIf { it in allowedEfforts },
        messages = messages.map { message ->
            message.copy(parts = message.parts.map { part ->
                val kind = PromptSectionKind.entries.firstOrNull { it.name == part.kind }
                val showText = message.role == PromptWireRole.Instructions && kind != null && part.kind !in localTextKinds
                val recognized = kind != null || part.kind == "image"
                part.copy(
                    kind = if (recognized) part.kind else "text",
                    name = if (recognized) safeLabel(part.name) else "未识别区块",
                    preview = part.preview?.takeIf { showText }?.let(::redactPromptPreview),
                    localText = null,
                )
            })
        },
        skipped = skipped.map { PromptSelection(safeLabel(it.name), safeLabel(it.reason)) },
    )
    val body = when (type) {
        ReviewedDocumentType.Json -> clean.encodePromptSnapshot()
            .put("format", "siwc-redacted-capture-v1")
            .put("textCoverage", "缺少 preview 表示该段没有捕获可导出的正文。")
            .toString(2)
        ReviewedDocumentType.Text -> clean.reviewedText()
    }
    return ReviewedDocument(type, "siwc-${requestId}.${type.extension}", body)
}

internal fun ReplyPromptSnapshot.inspectorDocument(
    type: ReviewedDocumentType,
    revealLocal: Boolean,
    fields: Set<PromptLocalField> = PromptLocalField.entries.toSet(),
): ReviewedDocument {
    val safe = reviewedDocument(type)
    if (!revealLocal) return safe
    val visible = fields.flatMap { it.kinds }.toSet()
    val captured = copy(messages = messages.map { message ->
        message.copy(parts = message.parts.map { part ->
            if (part.kind !in localTextKinds) part else part.copy(
                preview = null, localText = part.localText.takeIf { part.kind in visible },
            )
        })
    })
    val body = when (type) {
        ReviewedDocumentType.Json -> JSONObject(safe.text).put("localOnlyText", captured.encodeLocalText()).toString(2)
        ReviewedDocumentType.Text -> captured.reviewedText(allowLocalText = true)
    }
    return safe.copy(text = body)
}

private fun ReplyPromptSnapshot.reviewedText(allowLocalText: Boolean = false): String = buildString {
    appendLine("ChatGPT SIWC · 脱敏请求快照")
    appendLine("请求 ${requestId}")
    appendLine("发送时间 ${java.time.Instant.ofEpochMilli(sentAt)} · ${elapsedMillis} 毫秒 · ${outcome.name}")
    appendLine("HTTP ${httpStatus ?: "未提供"} · 模型 ${model ?: "未捕获"} · 角色版本 ${pack ?: "未捕获"} · 推理级别 ${effort ?: "未捕获"}")
    appendLine("预算 ${tokenLimit?.let { "$it 输入 tokens" } ?: limit?.let { "$it 字符（旧版）" } ?: "未知"} · 逐段估算 ${messages.sumOf { it.parts.sumOf(PromptWirePart::tokens) }} tokens")
    personaIntegrity?.let { proof ->
        appendLine("已序列化的七模块校验通过 · ${proof.content}")
        RurikoSkillRouter.requiredModules.forEach { module ->
            proof.modules[module.file]?.let { appendLine("${module.file} · $it") }
        }
    }
    sourceChoices.forEach { appendLine("${it.name} · ${it.reason}") }
    if (inputEstimate != null) appendLine("组装估算 $inputEstimate tokens（含消息包装余量）")
    if (outputReserve != null) appendLine("本机输出预留 $outputReserve tokens · 服务上下文上限未验证，无服务端预留保证")
    appendLine("实际 tokens · 输入 ${usage?.input ?: "未提供"} · 输出 ${usage?.output ?: "未提供"} · 推理 ${usage?.reasoning ?: "未提供"} · 合计 ${usage?.total ?: "未提供"}")
    messages.forEachIndexed { index, message ->
        appendLine()
        appendLine("${index + 1} · ${message.role.name.lowercase()}${message.atMillis?.let { " · ${java.time.Instant.ofEpochMilli(it)}" }.orEmpty()}")
        message.parts.forEach { part ->
            appendLine("${part.name} · ${part.characters} 字符 · 约 ${part.tokens} tokens")
            appendLine(part.localText?.takeIf { allowLocalText } ?: part.preview ?:
                if (part.kind == "image") "仅捕获图片类型和尺寸" else "正文未采集或已隐藏")
        }
    }
    if (skipped.isNotEmpty()) {
        appendLine()
        appendLine("取舍记录")
        skipped.forEach { appendLine("${it.name} · ${it.reason}") }
    }
}

internal fun ReviewedDocument.search(query: String): List<String> =
    text.lineSequence().filter { it.contains(query.trim(), ignoreCase = true) }.toList()
