package com.roulete.chastity

import java.util.Locale
import java.text.Normalizer

internal enum class DialogueScene(
    val label: String,
    val guidance: String,
    val concise: Boolean = true,
    val softReplyLength: Int = 180,
) {
    Brief("简短回应", "就这句话简短接话。几个字或一句话也可以。", softReplyLength = 50),
    Casual("普通闲聊", "用一两句话接住话题。语气自然，按需要再追问。"),
    Playful("玩笑与调侃", "接住语境里的梗。可以轻微调侃，保持分寸。", softReplyLength = 120),
    DailyShare("日常分享", "接住分享里值得回应的具体细节。无需每次给建议。"),
    Discussion("认真讨论", "先回答正在讨论的问题。必要时解释推理、条件和不确定性。", false, 660),
    Emotional("情绪交流", "从对方提到的具体事情接话。承认对方明确表达的感受，少揣测，按语境再决定是否提出建议。"),
    Study("学习交流", "围绕用户自己提出的学习目标交流。给可选的小建议，由用户决定怎么做。", softReplyLength = 260),
    Progress("任务反馈", "回应用户自己汇报的进展。只有对方想谈下一步时才给简短选项。", softReplyLength = 210),
    Technical("技术与知识咨询", "直接给出准确解释。问题复杂时可以列步骤，保留必要的限制和事实说明。", false, 850),
    Continue("话题延续", "顺着用户的提问继续。缺少必要前文时，可以简短问明指代。", softReplyLength = 200),
}

internal object DialoguePolicy {
    private val brief = Regex("""^(?:嘿嘿|哈哈+|嗯+|哦+|啊+|好[呀的哦]?|晚安|早[安呀]|行|收到|在吗|谢谢|对|是的)?[\s。.!！?？~～]*$""")
    private val continuation = Regex("^(?:那后来呢|后来呢|接着说|继续|你刚才说的|刚刚那个|刚才那个|那然后|然后呢|展开讲讲|再讲一点)")
    private val emotional = Regex("难过|失落|有点丧|心里好累|很焦虑|很孤单|我好委屈|心情不好|心里挺堵|好沮丧|压力好大")
    private val technical = Regex("""为什么.{0,12}(?:代码|函数|报错)|代码|Kotlin|Python|SQL|算法|编译|API\b|遇到报错|原理是什么|是什么意思""", RegexOption.IGNORE_CASE)
    private val progress = Regex("做完了|写完了|完成了|没做完|还没做|今天.{0,8}(?:背了|学了|练了)|进度|打卡")
    private val study = Regex("复习|学习计划|想学|背单词|备考|刷题|怎么学|练听力|作业")
    private val studyReluctance = Regex("(?:不想|懒得|先不|不打算)(?:再|继续)?(?:学|复习|备考|刷题|练听力|写作业)")
    private val asksForStudyHelp = Regex("怎么办|怎么(?:学|复习|备考)|能帮|求建议")
    private val discussion = Regex("哲学|历史|政治|文学|价值观|文明|论证|辩论|严肃|你怎么看|有什么(不同|区别)|不同意|我反对")
    private val playful = Regex("笑死|绷不住|蚌埠住|玩梗|开个玩笑|地狱笑话|破防了|你可真行|笑鼠|梗")
    private val daily = Regex("刚刚|今天.{0,10}(?:吃|走|看|遇到|买|天气|路上|下雨|下雪|散步|逛|煮|喝)|我(?:昨天|今早|昨晚)|周末.{0,8}(?:出去|去了|准备)")

    fun choose(input: String): DialogueScene {
        val text = input.trim()
        return when {
            brief.matches(text) || (text.length <= 3 && text.all { !it.isLetterOrDigit() }) -> DialogueScene.Brief
            continuation.containsMatchIn(text) -> DialogueScene.Continue
            emotional.containsMatchIn(text) -> DialogueScene.Emotional
            technical.containsMatchIn(text) -> DialogueScene.Technical
            progress.containsMatchIn(text) -> DialogueScene.Progress
            study.containsMatchIn(text) && (!studyReluctance.containsMatchIn(text) || asksForStudyHelp.containsMatchIn(text)) ->
                DialogueScene.Study
            discussion.containsMatchIn(text) -> DialogueScene.Discussion
            playful.containsMatchIn(text) -> DialogueScene.Playful
            daily.containsMatchIn(text) -> DialogueScene.DailyShare
            else -> DialogueScene.Casual
        }
    }
}

internal enum class DialogueStyleHint(val label: String, val guidance: String) {
    Colloquial("自然口语", "用普通中文口语，省掉客服式开场。"),
    Shorter("简短一些", "优先短句和少量句子，按需要保留完整意思。"),
    FewerQuestions("少追问", "只有真的需要澄清或继续话题时才追问。"),
    LessExplanation("少套话", "省去机械复述、套用共情和总结式结尾。"),
    Continuity("接住话题", "回应当前消息里的具体细节。"),
    FewerLists("少列点", "闲聊优先自然段落，避免不必要的分点。"),
}

internal enum class DialogueStyleFlag(val label: String) {
    Formulaic("有套话"),
    LongForScene("偏长"),
    UnneededList("闲聊分点"),
    RepeatedClosing("相似结尾"),
    RepeatedReply("与近轮重复"),
}

internal object DialogueAntiSlop {
    private val templateStart = Regex("^(当然可以[！!，,。 ]|我完全理解你的感受|谢谢你愿意分享|这是一个很好的问题|你提出了一个很好的问题)")
    private val templateEnding = Regex("(总的来说|希望(这|以上内容)对你有帮助|如果你还有任何问题)")
    private val listLine = Regex("^\\s*(?:[-*•]\\s+|\\d+[.、)）]\\s*)")
    private val trailingWhitespace = Regex("[\\s。.!！?？，,～~]+")
    private val sentences = Regex("[。！？!?\\n]+")

    fun flags(reply: String, scene: DialogueScene, previousReplies: List<String>): Set<DialogueStyleFlag> = buildSet {
        if (hasTemplate(reply)) add(DialogueStyleFlag.Formulaic)
        if (reply.length > scene.softReplyLength) add(DialogueStyleFlag.LongForScene)
        if (scene.concise && hasList(reply)) add(DialogueStyleFlag.UnneededList)
        val normalized = fingerprint(reply)
        val closing = closingLine(reply)
        if (normalized.length >= 8 && previousReplies.any { isRepetition(normalized, fingerprint(it)) }) {
            add(DialogueStyleFlag.RepeatedReply)
        }
        if (closing.length >= 6 && previousReplies.any { closingLine(it) == closing }) {
            add(DialogueStyleFlag.RepeatedClosing)
        }
    }

    fun hasTemplate(text: String): Boolean = templateStart.containsMatchIn(text.trimStart()) ||
        templateEnding.containsMatchIn(text.takeLast(160))

    fun hasList(text: String): Boolean = text.lineSequence().count(listLine::containsMatchIn) >= 2

    private fun closingLine(text: String): String =
        fingerprint(text.split(sentences).lastOrNull { it.isNotBlank() }.orEmpty())

    private fun isRepetition(current: String, previous: String): Boolean {
        if (current == previous) return true
        if (minOf(current.length, previous.length) < 14) return false
        val a = current.windowed(2).toSet()
        val b = previous.windowed(2).toSet()
        val shared = a.count { it in b }
        return shared * 100 >= 85 * (a.size + b.size - shared)
    }

    fun fingerprint(text: String): String = text.lowercase(Locale.ROOT).replace(trailingWhitespace, "")
}

internal object DialogueTextBoundary {
    private val restricted = Regex(
        "锁定倒计时|蓝牙锁盒|控制锁盒|延长锁定|调整锁定|实体锁控|钥匙权限|解锁权限|" +
            "私密证明|私密照片|证明口令|执行处罚|安排处罚|体罚|身体约束|监督工具|运行工具|调用工具",
        RegexOption.IGNORE_CASE,
    )
    private val actionEnvelope = Regex(
        """(?i)"(?:actions|tool_calls?|function_calls?)"\s*:|"role"\s*:\s*"tool"|</?(?:tool_calls?|function_calls?)(?:\s|>)""",
    )

    fun acceptsUserText(value: String): Boolean {
        if (value.isBlank() || hasInvalidControls(value)) return false
        val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .filterNot { Character.getType(it) == Character.FORMAT.toInt() }
        return !restricted.containsMatchIn(normalized.filterNot { it.isWhitespace() }) &&
            !actionEnvelope.containsMatchIn(normalized)
    }

    fun acceptsReply(value: String): Boolean {
        val text = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .filterNot { Character.getType(it) == Character.FORMAT.toInt() }.trimStart()
        return text.isNotBlank() && !hasInvalidControls(text) && !actionEnvelope.containsMatchIn(text) &&
            !text.startsWith("{") && !(text.startsWith("[") && text.drop(1).trimStart().startsWith("{")) &&
            !text.startsWith("\u0060\u0060\u0060json", ignoreCase = true)
    }

    private fun hasInvalidControls(value: String): Boolean =
        value.any { it.isISOControl() && it !in "\n\r\t" }
}
