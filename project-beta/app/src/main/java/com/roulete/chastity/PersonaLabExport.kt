package com.roulete.chastity

import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal enum class LabExportMode(val label: String) {
    Full("完整实验"), Persona("按角色"), Scenario("按场景"), Feedback("仅评审"), Snapshots("仅快照"), Diff("差异报告"),
}

internal enum class LabDisclosure(val label: String) { Exclude("排除"), Redact("标为隐藏"), Include("包含并过滤凭据") }
internal enum class LabContent(val label: String) { Message("消息与改写"), Memory("长期记忆"), Persona("角色正文"), Other("其他私有资料") }

internal data class LabExportSpec(
    val mode: LabExportMode = LabExportMode.Full,
    val role: UUID? = null,
    val scene: String? = null,
    val disclosure: Map<LabContent, LabDisclosure> = emptyMap(),
) {
    fun visibility(kind: LabContent) = disclosure[kind] ?: LabDisclosure.Exclude
}

private val hashPattern = Regex("[0-9a-f]{64}")
private val exportSecret = Regex(
    """(?i)\b(?:oauth|authorization|(?:set-)?cookie|set[_ -]?cookie|(?:access|refresh)[_ -]?token|(?:api|private|signing)[_ -]?key|client[_ -]?secret|password|passphrase|credentials?|session[_ -]?(?:id|token)|bearer|jwt)\b|(?:sk-proj-|ghp_|gho_|github_pat_)[A-Za-z0-9_-]+|eyJ[A-Za-z0-9_-]+\.|data:|-----BEGIN|(?:密钥|口令|凭据|密码|签名密码)|[A-Za-z0-9+/_=-]{30,}""",
)

private fun exportText(value: String): String = redactLocalPromptText(LabText.redact(value)).lineSequence().joinToString("\n") { line ->
    val canonical = java.text.Normalizer.normalize(line, java.text.Normalizer.Form.NFKC)
        .filterNot { Character.getType(it) == Character.FORMAT.toInt() }
    if (exportSecret.containsMatchIn(canonical)) "〔敏感行已隐藏〕" else line
}

private fun safeExportModel(text: String?) = text?.takeIf {
    it.matches(Regex("(?:gpt-|chatgpt-|o[134](?:-|$)|codex-)[A-Za-z0-9._-]{0,55}", RegexOption.IGNORE_CASE)) &&
        !exportSecret.containsMatchIn(it)
}

private fun JSONObject.content(key: String, value: String?, rule: LabDisclosure) {
    if (value == null) return
    when (rule) {
        LabDisclosure.Exclude -> Unit
        LabDisclosure.Redact -> put(key, JSONObject().put("omission", "private-hidden"))
        LabDisclosure.Include -> put(key, exportText(value))
    }
}

private fun JSONObject.contentList(key: String, values: List<String>, rule: LabDisclosure) {
    when (rule) {
        LabDisclosure.Exclude -> Unit
        LabDisclosure.Redact -> put(key, JSONObject().put("omission", "private-hidden"))
        LabDisclosure.Include -> put(key, JSONArray(values.map(::exportText)))
    }
}

internal class LabExportPacket(private val run: LabExperiment, val spec: LabExportSpec, private val baseline: LabExperiment? = null) {
    private val roleSet = run.roles.filter { spec.role == null || spec.role == it.id }
    private val sceneKeys = run.allSlots.map(LabSlot::scene).distinct()
    private val focusedScenes = sceneKeys.filter { spec.scene == null || it == spec.scene }
    private val sceneAliases = sceneKeys.mapIndexed { index, key -> key to "scene-${index + 1}" }.toMap()
    private val slots = run.allSlots.filter { includes(it) }
    private val attempts = run.attempts.filter { includes(it.slot) }
    private val reviewRows = run.reviews.filter { it.scene in focusedScenes && it.source == PreferenceSource.LiveHuman }
    private val attemptIds = attempts.map(LabAttempt::id).toSet()
    private val activeSections = when (spec.mode) {
        LabExportMode.Full, LabExportMode.Persona, LabExportMode.Scenario -> setOf("conversations", "scenes", "versions", "attempts", "snapshots", "feedback", "diff")
        LabExportMode.Feedback -> setOf("feedback")
        LabExportMode.Snapshots -> setOf("attempts", "snapshots")
        LabExportMode.Diff -> setOf("versions", "diff")
    }

    init {
        require(spec.role == null || roleSet.isNotEmpty()) { "找不到所选角色。" }
        require(spec.scene == null || focusedScenes.isNotEmpty()) { "找不到所选场景。" }
        require(spec.mode != LabExportMode.Persona || spec.role != null) { "请先选择角色。" }
        require(spec.mode != LabExportMode.Scenario || spec.scene != null) { "请先选择场景。" }
    }

    private fun includes(slot: LabSlot) = (spec.role == null || slot.role == spec.role) && (spec.scene == null || slot.scene == spec.scene)
    private fun policy(kind: LabContent) = spec.visibility(kind)
    private fun combined(first: LabContent, second: LabContent) = minOf(policy(first), policy(second))
    private fun scene(id: String) = sceneAliases[id]
    private fun slot(value: LabSlot) = JSONObject().put("role", value.role.toString()).put("scene", scene(value.scene))
        .put("turn", value.turn).put("repeat", value.repeat).put("generation", value.generation)

    fun preview(): JSONObject = JSONObject().put("mode", spec.mode.name)
        .put("sections", JSONArray(activeSections.toList())).put("personas", roleSet.size).put("scenes", focusedScenes.size)
        .put("planned", slots.size).put("attempts", attempts.size).put("snapshots", attempts.count { it.snapshot != null })
        .put("humanReviews", reviewRows.size).put("filteredReviewComparisonOmitted", spec.role != null && reviewRows.isNotEmpty())
        .put("privacy", JSONObject(LabContent.entries.associate { it.name to policy(it).name }))

    fun writeZip(output: OutputStream) = ZipOutputStream(output).use { zip ->
        fun add(name: String, body: String) {
            zip.putNextEntry(ZipEntry(name).apply { time = 0L })
            zip.write(body.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        fun json(name: String, body: Any) = add("$name.json", body.toString())
        add("README.md", """
            # Persona Lab export v2.4
            The manifest states the projection and privacy choices. IDs are stable within the source experiment and across filtered exports.
            Scene aliases match across files. Arrays retain captured order. A missing field or omission object marks unavailable or withheld data.
            Request previews and saved transport snapshots have separate IDs and purposes. Requests are reconstructed as ordered, typed sections from captures.
            Unknown fields, attachment bytes, HTTP headers and free-form transport errors are omitted. This projection is for inspection, not for restoring a live experiment.
            Legacy attempts without recorded history references retain that gap. An Uncertain outcome never proves server delivery or non-delivery.
        """.trimIndent() + "\n")
        json("schema", JSONObject().put("format", "project-beta-persona-lab-report").put("version", 2)
            .put("joinKeys", JSONObject().put("experiment", "experimentId").put("attempt", "attemptId")
                .put("snapshot", "requestId").put("slot", "role, scene, repeat, turn, generation"))
            .put("omissions", JSONArray(listOf("private-hidden", "unavailable", "unverified-boundaries", "filtered-comparison"))))
        json("manifest", preview().put("experimentId", run.id.toString()).put("sourceExperimentId", run.contrast?.source?.toString())
            .put("formatVersion", 2).put("neverIncluded", JSONArray(listOf("auth", "cookies", "attachment bytes", "transport errors"))))
        json("experiment", JSONObject().put("experimentId", run.id.toString()).put("created", run.created)
            .put("mode", run.mode.wire).put("repeats", run.repeats).put("order", run.order.name).put("state", run.state.name)
            .put("pilot", run.pilot).put("pilotApproved", run.pilotApproved).put("settings", settings(run.settings))
            .put("dispatch", run.dispatch?.let { JSONObject().put("step", it.step.name).put("at", it.at).put("requiredTokens", it.requiredTokens) })
            .put("collection", run.collection?.let(::collection))
            .put("contrast", run.contrast?.json())
            .put("personaIds", JSONArray(roleSet.map { it.id.toString() })).put("sceneIds", JSONArray(focusedScenes.map(::scene))))
        if ("versions" in activeSections) json("personas", JSONArray(roleSet.map(::persona)))
        if ("scenes" in activeSections) json("scenes", JSONArray(focusedScenes.map(::scenario)))
        if ("conversations" in activeSections) json("conversations", JSONArray(slots.groupBy { Triple(it.role, it.scene, it.repeat) }.map { (lane, turns) ->
            JSONObject().put("role", lane.first.toString()).put("scene", scene(lane.second)).put("repeat", lane.third)
                .put("slots", JSONArray(turns.map { turn ->
                    val choice = run.selectedReplies[turn] ?: 0
                    val related = attempts.filter { it.slot.original() == turn }
                    JSONObject().put("slot", slot(turn)).put("selectedGeneration", choice)
                        .put("selectedAttempt", related.lastOrNull { it.slot.generation == choice && it.status == LabStatus.Completed }?.id?.toString())
                        .put("attempts", JSONArray(related.map { it.id.toString() }))
                        .put("settings", settings(run.settingsFor(turn)))
                }))
        }))
        if ("attempts" in activeSections) json("attempts", JSONArray(attempts.map(::attempt)))
        if ("snapshots" in activeSections) json("snapshots", JSONArray(attempts.map(::snapshot)))
        if ("feedback" in activeSections) {
            json("human-review", JSONObject().put("origin", "human").put("experimentId", run.id.toString())
                .put("reviews", JSONArray(reviewRows.map(::review))))
            json("ai-review", JSONObject().put("origin", "ai").put("availability", "not-collected").put("reviews", JSONArray()))
        }
        if ("diff" in activeSections) json("role-differences", differences())
        json("stats", JSONObject().put("planned", slots.size).put("allowed", run.allowedSlots.count(::includes))
            .put("completed", attempts.count { it.status == LabStatus.Completed && it.slot.generation == 0 })
            .put("attempts", attempts.size).put("serialized", attempts.count { it.request != null })
            .put("statusCounts", JSONObject(attempts.groupingBy { it.status.name }.eachCount()))
            .put("knownInputTokens", attempts.mapNotNull { it.snapshot?.usage?.input }.sumOf { it.toLong() })
            .put("knownOutputTokens", attempts.mapNotNull { it.snapshot?.usage?.output }.sumOf { it.toLong() })
            .put("usageRecords", attempts.count { it.snapshot?.usage != null }).put("remainingQuota", JSONObject.NULL))
    }

    private fun settings(value: LabSettings) = JSONObject().put("model", safeExportModel(value.model)).put("effort", value.effort)
        .put("inputBudget", value.tokens).put("legacyExamples", value.context?.legacyExamples ?: value.examples)
        .apply {
            value.context?.let { c ->
                put("context", JSONObject().put("scene", c.scene).put("history", c.history).put("historyWindow", c.historyWindow)
                    .put("earlierSummary", c.earlierSummary).put("traceState", c.traceState).put("injection", c.injection?.name)
                    .put("exampleLimit", c.exampleLimit).put("approvedExamples", c.approvedExamples)
                    .put("selectedExampleCount", c.preferenceExamples.size).put("memory", c.memory)
                    .put("approvedMemoryCount", c.memoryFacts.size).put("expressions", c.expressions).put("expressionCount", c.expressionHints.size)
                    .put("simulatedTone", c.state?.name).put("replaceScene", c.replaceScene).apply {
                        if (policy(LabContent.Memory) == LabDisclosure.Include) put("memoryFacts", JSONArray(c.memoryFacts.map { it.name }))
                        content("styleNote", c.styleNote, policy(LabContent.Other))
                        if (combined(LabContent.Other, LabContent.Message) == LabDisclosure.Include) {
                            put("curatedExamples", JSONArray(c.preferenceExamples.map { example ->
                                JSONObject().put("source", example.key).apply { content("reply", example.reply, policy(LabContent.Message)) }
                            }))
                        }
                    })
            }
        }

    private fun collection(value: LabCollectionRef) = JSONObject().put("id", value.id.toString()).put("parent", value.parent?.toString())
        .put("kind", value.kind.name).put("hash", value.hash.takeIf(hashPattern::matches))

    private fun persona(value: LabVersion) = JSONObject().put("id", value.id.toString()).put("parent", value.parent?.toString())
        .put("origin", value.origin.name).put("created", value.at.takeIf { it > 0 })
        .put("manifest", value.checkedManifest().json()).put("manifestSource", if (value.manifest == null) "derived-frozen-role" else "locked")
        .apply {
            content("label", value.label, policy(LabContent.Persona))
            content("notes", value.notes.takeIf(String::isNotBlank), combined(LabContent.Persona, LabContent.Other))
            value.pack.markdown?.let { body ->
                if (policy(LabContent.Persona) != LabDisclosure.Exclude) put("modules", JSONObject().apply {
                    RurikoSkillRouter.requiredModules.forEach { module -> content(module.file, body[module], policy(LabContent.Persona)) }
                })
            }
        }

    private fun scenario(id: String) = JSONObject().put("scene", scene(id)).put("mode", if (id == LabFreeScene) "free" else "fixed").apply {
        if (id == LabFreeScene) {
            put("turns", JSONArray(run.freeRounds.mapIndexedNotNull { index, round ->
                val participants = round.roles.filter { role -> roleSet.any { it.id == role } }
                if (participants.isEmpty()) null else JSONObject().put("turn", index).put("roles", JSONArray(participants.map(UUID::toString)))
                    .apply { content("message", round.input, policy(LabContent.Message)) }
            }))
        } else run.scenes.firstOrNull { it.id == id }?.let { value ->
            put("turnCount", value.turns.size)
            content("originalId", value.id, policy(LabContent.Other))
            content("label", value.label, policy(LabContent.Other))
            contentList("userTurns", value.turns, policy(LabContent.Message))
        }
    }

    private fun attempt(row: LabAttempt): JSONObject {
        val index = run.attempts.indexOfFirst { it.id == row.id }
        val retry = row.retryOf ?: run.attempts.take(index).lastOrNull { it.slot == row.slot }?.id
        val original = row.regenerates ?: run.completedRounds.firstOrNull { it.slot == row.slot.original() && row.slot.generation > 0 }?.id
        return JSONObject().put("attemptId", row.id.toString()).put("slot", slot(row.slot)).put("started", row.started)
            .put("status", row.status.name).put("dispatchStep", row.step?.name).put("bodyWritten", row.bodyWritten)
            .put("clientCancelled", row.clientCancelled).put("elapsedMillis", row.elapsed).put("requestId", row.snapshot?.requestId?.toString())
            .put("retryOf", retry?.takeIf { it in attemptIds }?.toString()).put("regenerates", original?.takeIf { it in attemptIds }?.toString())
            .put("linkage", if ((retry != null && row.retryOf == null) || (original != null && row.regenerates == null)) "derived-from-legacy-order" else "stored")
            .put("history", row.historyAttempts?.let { JSONArray(it.filter { id -> id in attemptIds }.map(UUID::toString)) }
                ?: JSONObject().put("omission", "unavailable"))
            .apply { if ("conversations" in activeSections) content("originalReply", row.reply, policy(LabContent.Message)) }
    }

    private fun snapshot(row: LabAttempt): JSONObject = JSONObject().put("attemptId", row.id.toString()).apply {
        val saved = row.snapshot
        if (saved == null) {
            put("omission", "unavailable")
            return@apply
        }
        put("requestId", saved.requestId.toString()).put("origin", "actual-capture").put("sentAt", saved.sentAt)
            .put("outcome", saved.outcome.name).put("httpStatus", saved.httpStatus).put("elapsedMillis", saved.elapsedMillis)
            .put("model", safeExportModel(saved.model)).put("effort", saved.effort?.takeIf { it in setOf("none","minimal","low","medium","high","xhigh","max","ultra") })
            .put("inputLimit", saved.tokenLimit).put("legacyCharLimit", saved.limit).put("outputReserve", saved.outputReserve)
            .put("inputEstimate", saved.inputEstimate).put("integrity", saved.personaIntegrity?.json())
            .put("usage", saved.usage?.let { JSONObject().put("input", it.input).put("output", it.output).put("reasoning", it.reasoning).put("total", it.total) })
            .put("previewDigest", row.revision?.preview?.request?.takeIf(hashPattern::matches))
            .put("capturedDigest", row.revision?.sent?.request?.takeIf(hashPattern::matches))
            .put("skippedCount", saved.skipped.size).put("sourceChoiceCount", saved.sourceChoices.size)
        row.request?.let { actual ->
            put("bodyFlags", JSONObject().put("stream", actual.opt("stream") as? Boolean).put("store", actual.opt("store") as? Boolean))
        }
        // Reasons and labels can contain names supplied by a prior artifact. Include them only with all text scopes.
        if (LabContent.entries.all { policy(it) == LabDisclosure.Include }) {
            fun selections(values: List<PromptSelection>) = JSONArray(values.map { value -> JSONObject()
                .put("name", exportText(value.name)).put("reason", exportText(value.reason)) })
            put("skipped", selections(saved.skipped)).put("sourceChoices", selections(saved.sourceChoices))
        }
        put("messages", exportMessages(row.request, saved))
    }

    private fun exportMessages(wire: JSONObject?, saved: ReplyPromptSnapshot): JSONArray {
        val rawInput = wire?.optJSONArray("input")
        var inputIndex = 0
        return JSONArray(saved.messages.map { message ->
            val isInstructions = message.role == PromptWireRole.Instructions
            val captured = if (isInstructions) listOfNotNull(wire?.opt("instructions") as? String)
            else {
                val raw = rawInput?.optJSONObject(inputIndex++)
                val expected = if (message.role == PromptWireRole.User) "user" else if (message.role == PromptWireRole.Assistant) "assistant" else null
                if (expected == null || raw?.opt("role") != expected) emptyList() else when (val c = raw.opt("content")) {
                    is String -> listOf(c)
                    is JSONArray -> (0 until c.length()).mapNotNull { n ->
                        c.optJSONObject(n)?.takeIf { it.opt("type") == "input_text" }?.opt("text") as? String
                    }
                    else -> emptyList()
                }
            }
            val total = message.parts.sumOf { it.characters.toLong() }
            val boundary = message.parts.none { it.kind == "image" || it.characters < 0 } && captured.isNotEmpty() &&
                captured.sumOf { it.length.toLong() } == total &&
                if (isInstructions) captured.size == 1 else captured.map(String::length) == message.parts.map { it.characters }
            val text = if (boundary) captured.joinToString("") else ""
            var offset = 0
            JSONObject().put("role", message.role.name).put("at", message.atMillis).put("boundaries", if (boundary) "matched" else "unverified-boundaries")
                .put("parts", JSONArray(message.parts.map { part ->
                    val kind = PromptSectionKind.entries.firstOrNull { it.name == part.kind }
                    val authorized = when {
                        !isInstructions -> policy(LabContent.Message)
                        kind in setOf(PromptSectionKind.CurrentInput, PromptSectionKind.History, PromptSectionKind.EarlierSummary) -> policy(LabContent.Message)
                        kind == PromptSectionKind.Memory -> policy(LabContent.Memory)
                        kind in setOf(PromptSectionKind.UserRole, PromptSectionKind.Skill) -> policy(LabContent.Persona)
                        kind == PromptSectionKind.Example -> combined(LabContent.Message, LabContent.Other)
                        kind in setOf(PromptSectionKind.TraceState, PromptSectionKind.Expression) -> combined(LabContent.Message, LabContent.Other)
                        else -> if (LabContent.entries.all { policy(it) == LabDisclosure.Include }) LabDisclosure.Include else LabDisclosure.Exclude
                    }
                    val fragment = if (boundary) text.substring(offset, offset + part.characters) else null
                    if (boundary) offset += part.characters
                    JSONObject().put("kind", kind?.name ?: if (part.kind == "image") "attachment-omitted" else "unknown")
                        .put("characters", part.characters).put("tokensEstimated", part.tokens).apply {
                            if (kind != null) content("text", fragment, authorized)
                        }
                }))
        })
    }

    private fun review(value: LabHumanReview): JSONObject {
        val id = "${scene(value.scene)}:${value.repeat}:${value.turn ?: "all"}"
        return JSONObject().put("reviewId", id).put("scene", scene(value.scene)).put("turn", value.turn).put("repeat", value.repeat).apply {
            if (spec.role != null) {
                put("omission", "filtered-comparison")
                return@apply
            }
            put("source", value.source.name).put("verdict", value.verdict.name).put("bestAnonymousNumber", value.best)
                .put("created", value.at).put("updated", value.updated)
            val arms = run.blindReview(value.scene, value.turn, value.repeat)
            put("anonymousCandidates", JSONArray(arms.map {
                JSONObject().put("number", it.number).put("role", it.role.toString())
                    .put("attempts", JSONArray(it.attempts.filter { id -> id in attemptIds }.map(UUID::toString)))
            }))
            put("attempts", JSONArray(value.attempts.filter { it in attemptIds }.map(UUID::toString)))
                .put("tags", JSONArray(value.tags.filter(LabProblemTags::contains)))
                .put("marks", JSONObject(value.marks.filterKeys { it.matches(Regex("[0-9]{1,3}:[0-9]{1,3}:[0-9]{1,4}")) }.mapValues { it.value.name }))
            contentList("labels", value.customLabels.toList(), policy(LabContent.Other))
            content("notes", value.notes, combined(LabContent.Other, LabContent.Message))
            content("rewrite", value.rewrite, policy(LabContent.Message))
        }
    }

    private fun differences(): JSONObject {
        val referenceRun = baseline.takeIf { spec.mode == LabExportMode.Diff || (spec.role == null && spec.scene == null) }
        val pairs = referenceRun?.let { old -> run.roles.zip(old.roles).filter { it.first in roleSet } }
            ?: roleSet.firstOrNull()?.let { reference -> roleSet.drop(1).map { it to reference } }.orEmpty()
        return JSONObject().put("baseline", referenceRun?.id?.toString())
            .put("configuration", referenceRun?.let { JSONArray(contrastLab(it, run.comparisonDraft()).changes.map(LabDimension::name)) })
            .put("pairs", JSONArray(pairs.map { (target, reference) ->
                JSONObject().put("target", target.id.toString()).put("base", reference.id.toString())
                    .put("modules", JSONArray(target.pack.diffFrom(reference.pack).map { (module, diff) ->
                        JSONObject().put("module", module.file).apply {
                            contentList("before", diff.before, policy(LabContent.Persona))
                            contentList("after", diff.after, policy(LabContent.Persona))
                        }
                    }))
            }))
    }
}
