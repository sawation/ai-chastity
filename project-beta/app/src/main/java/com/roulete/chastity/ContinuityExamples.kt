package com.roulete.chastity

internal data class ContinuityExample(
    val topic: String,
    val keywords: List<String>,
    val beats: List<Pair<String, String>>,
)

internal object ContinuityExamples {
    const val Asset = "ruriko-chat/v1/continuity-examples.tsv"

    fun load(read: (String) -> String): List<ContinuityExample> {
        val text = read(Asset)
        require(text.length <= 32000)
        return text.lineSequence().filter(String::isNotBlank).map { raw ->
            val fields = raw.split('|')
            require(fields.size in 8..18 && fields.size % 2 == 0)
            val beats = fields.drop(2).chunked(2).map { it[0] to it[1] }
            require(beats.all { (user, reply) ->
                user.length <= 120 && reply.length <= 120 &&
                    DialogueContextBuilder.safeForContext(DialogueV2Turn(user, reply))
            })
            ContinuityExample(fields[0], fields[1].split(','), beats)
        }.toList().also { examples ->
            require(examples.size in 30..80 && examples.distinctBy { it.topic }.size == examples.size)
        }
    }

    fun match(input: String, examples: List<ContinuityExample>): ContinuityExample? =
        examples.map { item -> item to item.keywords.filter { it.length > 1 && input.contains(it) }.sumOf { it.length } }
            .maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first
}
