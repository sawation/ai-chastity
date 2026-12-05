package com.roulete.chastity

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

private const val FormatName = "project-beta-expression-library"
private const val BackupVersion = 1
internal const val ExpressionBackupByteLimit = 4 * 1024 * 1024
private const val BackupRecordLimit = 2000

internal data class ExpressionBackup(
    val records: List<ExpressionFeedbackEntity>,
    val labels: List<ExpressionLabelEntity>,
) {
    fun encode(): ByteArray {
        check(records.size <= BackupRecordLimit) { "评价超过单次导出的条数上限。" }
        val payload = JSONObject()
            .put("format", FormatName)
            .put("version", BackupVersion)
            .put("labels", JSONArray().apply {
                labels.forEach { put(JSONObject().put("tone", it.tone).put("label", it.label)) }
            })
            .put("feedback", JSONArray().apply { records.forEach { put(it.toBackupRecord()) } })
            .toString()
            .toByteArray(Charsets.UTF_8)
        check(payload.size <= ExpressionBackupByteLimit) { "导出超过 4 MiB 上限。" }
        return payload
    }

    companion object {
        fun decode(source: InputStream): ExpressionBackup {
            val payload = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = source.read(buffer)
                if (count == -1) break
                check(payload.size() + count <= ExpressionBackupByteLimit) { "导入超过 4 MiB 上限。" }
                payload.write(buffer, 0, count)
            }
            val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(payload.toByteArray())).toString()
            check('\u0000' !in text) { "备份含有无效字符。" }
            val parser = org.json.JSONTokener(text)
            val root = parser.nextValue() as? JSONObject ?: error("备份格式无效。")
            check(parser.nextClean() == '\u0000') { "备份包含额外内容。" }
            check(root.string("format") == FormatName && root.integer("version") == BackupVersion.toLong()) {
                "备份格式或版本无效。"
            }
            val tags = root.getJSONArray("labels").objects(ExpressionCustomLabelLimit * ExpressionTone.entries.size) {
                val label = ExpressionLabelEntity(string("tone"), string("label"))
                check(ExpressionTone.entries.any { it.name == label.tone } && isCustomExpressionLabel(label.label)) {
                    "备份中的标签无效。"
                }
                label
            }
            check(tags.distinct().size == tags.size && ExpressionTone.entries.all {
                tags.forTone(it).size <= ExpressionCustomLabelLimit
            }) { "标签重复或超出上限。" }
            val records = root.getJSONArray("feedback").objects(BackupRecordLimit) { toFeedbackRecord() }
            check(records.map { it.messageId }.distinct().size == records.size) { "备份中的消息标识重复。" }
            return ExpressionBackup(records, tags)
        }
    }
}

private fun ExpressionFeedbackEntity.toBackupRecord(): JSONObject = JSONObject()
    .put("messageId", messageId)
    .put("personaId", personaId)
    .put("userMessage", userMessage)
    .put("originalReply", originalReply)
    .put("recentContext", JSONArray(recentContext))
    .put("provider", provider ?: JSONObject.NULL)
    .put("model", model ?: JSONObject.NULL)
    .put("rating", rating ?: JSONObject.NULL)
    .put("vote", vote ?: JSONObject.NULL)
    .put("positiveTags", JSONArray(positiveTags))
    .put("negativeTags", JSONArray(negativeTags))
    .put("note", note)
    .put("fragments", JSONArray(fragments))
    .put("rewrite", rewrite)
    .put("createdAt", createdAt)
    .put("updatedAt", updatedAt)
    .put("enabled", enabled)
    .put("useCount", useCount)
    .put("weight", weight)

private fun JSONObject.toFeedbackRecord(): ExpressionFeedbackEntity {
    val context = getJSONArray("recentContext")
    check(context.length() in setOf(0, 2) && (0 until context.length()).all { i ->
        (context.get(i) as? String)?.length?.let { it <= ExpressionExcerptLimit } == true
    }) { "前文摘录无效。" }
    val record = ExpressionFeedbackEntity(
        messageId = string("messageId"),
        personaId = string("personaId"),
        userMessage = string("userMessage"),
        originalReply = string("originalReply"),
        recentContext = context.toString(),
        provider = nullableString("provider"),
        model = nullableString("model"),
        rating = if (get("rating") == JSONObject.NULL) null else integer("rating").also { check(it in 1..5) }.toInt(),
        vote = nullableString("vote"),
        positiveTags = tags("positiveTags").toString(),
        negativeTags = tags("negativeTags").toString(),
        note = string("note"),
        fragments = JSONArray().apply {
            getJSONArray("fragments").objects(ExpressionFragmentLimit) {
                JSONObject()
                    .put("start", integer("start").also { check(it in 0..Int.MAX_VALUE) })
                    .put("end", integer("end").also { check(it in 0..Int.MAX_VALUE) })
                    .put("tone", string("tone"))
            }.forEach { put(it) }
        }.toString(),
        rewrite = string("rewrite"),
        createdAt = integer("createdAt"),
        updatedAt = integer("updatedAt"),
        enabled = get("enabled") as? Boolean ?: error("样本状态无效。"),
        useCount = integer("useCount").also { check(it in 0..Int.MAX_VALUE) }.toInt(),
        weight = (get("weight") as? Number)?.toDouble() ?: error("样本权重无效。"),
    )
    check(record.messageId.isNotBlank() && record.messageId.length <= 256 &&
        record.personaId.isNotBlank() && record.personaId.length <= 128 &&
        record.userMessage.isNotBlank() && record.originalReply.isNotBlank()) { "评价来源无效。" }
    check(record.createdAt >= 0 && record.updatedAt in record.createdAt..253402300799999 &&
        record.weight in 0.0..ExpressionMaxWeight) { "评价时间或权重无效。" }
    val feedback = record.feedback().validatedFor(record.originalReply)
    check(feedback.hasFeedback() && ExpressionTone.entries.all { tone ->
        feedback.tags(tone).all { it in tone.builtInTags() || isCustomExpressionLabel(it) }
    }) { "评价内容或标签无效。" }
    return record
}

private fun JSONObject.tags(key: String): JSONArray = getJSONArray(key).also { tags ->
    check(tags.length() <= 48 && (0 until tags.length()).all { tags.get(it) is String }) { "评价标签无效。" }
}

private fun JSONObject.string(key: String): String = get(key) as? String ?: error("备份字段类型无效。")
private fun JSONObject.nullableString(key: String): String? = if (get(key) == JSONObject.NULL) null else string(key)
private fun JSONObject.integer(key: String): Long = when (val value = get(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> error("备份字段不是整数。")
}

private fun <T> JSONArray.objects(limit: Int, read: JSONObject.() -> T): List<T> {
    check(length() <= limit) { "备份条数超出上限。" }
    return List(length()) { index -> getJSONObject(index).read() }
}
