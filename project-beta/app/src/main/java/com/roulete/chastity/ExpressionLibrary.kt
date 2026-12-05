package com.roulete.chastity

import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONArray

internal const val ExpressionCustomLabelLimit = 24
internal const val ExpressionMaxWeight = 3.0

internal fun isCustomExpressionLabel(label: String): Boolean =
    isExpressionLabel(label) && label !in PositiveExpressionTags && label !in NegativeExpressionTags

internal fun List<ExpressionLabelEntity>.forTone(tone: ExpressionTone): List<String> =
    filter { it.tone == tone.name }.map { it.label }

internal fun ExpressionFeedbackEntity.turn(): ExpressionTurn =
    ExpressionTurn(messageId, userMessage, originalReply, provider, model)

internal enum class ExpressionSampleKind(val label: String) {
    Positive("正面"), Negative("负面"), Correction("改写"),
}

internal data class ExpressionLibraryRecord(
    val entity: ExpressionFeedbackEntity,
    val feedback: ExpressionFeedback = entity.feedback(),
    val samples: ExpressionSamples = feedback.samples(entity.originalReply),
) {
    fun matches(query: String, kind: ExpressionSampleKind?): Boolean {
        val hasKind = when (kind) {
            null -> true
            ExpressionSampleKind.Positive -> samples.positive.isNotEmpty()
            ExpressionSampleKind.Negative -> samples.negative.isNotEmpty()
            ExpressionSampleKind.Correction -> samples.correction != null
        }
        return hasKind && (query.isBlank() || searchableText().any { it.contains(query, ignoreCase = true) })
    }

    private fun searchableText(): List<String> =
        listOf(entity.userMessage, entity.originalReply, feedback.rewrite, feedback.note,
            entity.model.orEmpty(), entity.provider.orEmpty()) + feedback.positiveTags + feedback.negativeTags
}

internal enum class ExpressionPreferenceStatus(val label: String) {
    Pending("待确认"), Approved("已确认"), Rejected("已忽略"),
}

internal fun ExpressionPreferenceEntity.reviewedSourceIds(): Set<String> {
    val ids = JSONArray(sourceIds)
    return (0 until ids.length()).mapTo(mutableSetOf(), ids::getString)
}

internal fun ExpressionPreferenceEntity.withDialogueScene(scene: DialogueScene?, now: Long): ExpressionPreferenceEntity {
    check(status == ExpressionPreferenceStatus.Approved.name)
    require(scene == null || scene.supportsExpressionReference)
    if (dialogueScene == scene?.name) return this
    return copy(dialogueScene = scene?.name, revision = revision + 1, updatedAt = now)
}

internal data class ExpressionPreferenceSpec(
    val id: String,
    val wording: String,
    val tone: ExpressionTone,
    val tag: String,
)

internal val ExpressionPreferenceSpecs = listOf(
    ExpressionPreferenceSpec("colloquial", "闲聊时偏好自然口语。", ExpressionTone.Positive, "自然口语"),
    ExpressionPreferenceSpec("shorter", "闲聊时偏好简短的回复。", ExpressionTone.Negative, "回复过长"),
    ExpressionPreferenceSpec("fewer-questions", "根据话题需要再追问。", ExpressionTone.Negative, "强行反问"),
    ExpressionPreferenceSpec("less-explanation", "闲聊时适当减少解释。", ExpressionTone.Negative, "过度解释"),
    ExpressionPreferenceSpec("continuity", "接话时延续用户正在聊的话题。", ExpressionTone.Positive, "对话衔接自然"),
)

internal data class ExpressionPreferenceProposal(
    val spec: ExpressionPreferenceSpec,
    val sourceIds: List<String>,
    val evidenceTotal: Int,
) {
    val supportPercent: Int get() = (sourceIds.size * 100.0 / evidenceTotal).roundToInt()
}

internal fun expressionPreferenceProposals(records: List<ExpressionFeedbackEntity>): List<ExpressionPreferenceProposal> {
    val eligible = records.filter { it.enabled && it.weight > 0.0 && it.personaId == "ruriko" }
        .distinctBy { it.messageId }
        .map { it.messageId to it.feedback() }
    return ExpressionPreferenceSpecs.mapNotNull { spec ->
        val evidence = eligible.filter { (_, feedback) -> spec.tag in feedback.tags(spec.tone) }.map { it.first }
        if (evidence.size >= 3) ExpressionPreferenceProposal(spec, evidence.sorted(), eligible.size) else null
    }
}

internal data class ExpressionMatch(
    val messageId: String,
    val kind: ExpressionSampleKind,
    val text: String,
    val score: Double,
)

internal data class ExpressionDiagnostics(
    val eligibleRecords: Int,
    val matchedRecords: Int,
    val candidateCount: Int,
    val results: List<ExpressionMatch>,
) {
    val usedCharacters: Int get() = results.sumOf { it.text.length }
}

private fun ExpressionMatch.normalizedText(): String = text.trim().lowercase(Locale.ROOT)

private fun expressionTerms(text: String): Set<String> = buildSet {
    val word = StringBuilder()
    fun flushWord() {
        if (word.length >= 2) add(word.toString())
        word.clear()
    }
    var previousHan = -1
    for (codePoint in text.take(1500).lowercase(Locale.ROOT).codePoints().toArray()) {
        if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
            flushWord()
            if (previousHan != -1) add(String(intArrayOf(previousHan, codePoint), 0, 2))
            previousHan = codePoint
        } else {
            previousHan = -1
            if (Character.isLetterOrDigit(codePoint)) word.appendCodePoint(codePoint) else flushWord()
        }
    }
    flushWord()
}

internal fun retrieveExpressions(
    records: List<ExpressionLibraryRecord>,
    query: String,
    now: Long,
    limit: Int = 6,
    characterBudget: Int = 1200,
    personaId: String = "ruriko",
): ExpressionDiagnostics {
    require(limit >= 0 && characterBudget >= 0)
    val terms = expressionTerms(query)
    val eligible = records.filter { it.entity.personaId == personaId && it.entity.enabled && it.entity.weight > 0.0 }
    if (terms.isEmpty()) return ExpressionDiagnostics(eligible.size, 0, 0, emptyList())

    val candidates = buildList {
        eligible.forEach { record ->
            val entity = record.entity
            val indexed = expressionTerms(entity.userMessage) + expressionTerms(entity.recentContext) +
                expressionTerms((record.feedback.positiveTags + record.feedback.negativeTags).joinToString(" "))
            val overlap = terms.count { it in indexed }
            if (overlap == 0) return@forEach
            val ageDays = (now - entity.updatedAt).coerceAtLeast(0) / 86_400_000.0
            val score = overlap.toDouble() / terms.size * entity.weight * (1 + 0.25 / (1 + ageDays / 30))
            record.samples.positive.forEach { add(ExpressionMatch(entity.messageId, ExpressionSampleKind.Positive, it, score)) }
            record.samples.negative.forEach { add(ExpressionMatch(entity.messageId, ExpressionSampleKind.Negative, it, score)) }
            record.samples.correction?.let {
                add(ExpressionMatch(entity.messageId, ExpressionSampleKind.Correction, it.rewrite, score))
            }
        }
    }
    val negativeTexts = candidates.filter { it.kind == ExpressionSampleKind.Negative }
        .mapTo(mutableSetOf()) { it.normalizedText() }
    val rankedByKind = candidates.filterNot {
        it.kind == ExpressionSampleKind.Positive && it.normalizedText() in negativeTexts
    }.sortedWith(compareByDescending<ExpressionMatch> { it.score }.thenBy { it.messageId })
        .groupBy { it.kind }
    val queues = ExpressionSampleKind.entries.map { rankedByKind[it].orEmpty().iterator() }
    val results = buildList {
        var remaining = characterBudget
        val seenRecords = mutableSetOf<Pair<ExpressionSampleKind, String>>()
        val seenTexts = mutableSetOf<Pair<ExpressionSampleKind, String>>()
        // Alternate among the available kinds and let unused places go to the others.
        while (size < limit && remaining > 0 && queues.any { it.hasNext() }) {
            for (queue in queues) {
                if (size == limit || remaining == 0) break
                while (queue.hasNext()) {
                    val entry = queue.next()
                    val recordKey = entry.kind to entry.messageId
                    val textKey = entry.kind to entry.normalizedText()
                    if (entry.text.length <= remaining && recordKey !in seenRecords && textKey !in seenTexts) {
                        add(entry)
                        seenRecords += recordKey
                        seenTexts += textKey
                        remaining -= entry.text.length
                        break
                    }
                }
            }
        }
    }
    return ExpressionDiagnostics(eligible.size, candidates.map { it.messageId }.distinct().size, candidates.size, results)
}
