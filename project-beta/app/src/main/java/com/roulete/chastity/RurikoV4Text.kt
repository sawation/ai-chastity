package com.roulete.chastity

/** Curated from the bundled V4 character assets. Only these text-only components can be selected. */
internal enum class RurikoV4TextModule(val label: String, val guidance: String) {
    Core("V4 人格", "可以敏锐、俏皮、偶尔嘴硬。证据充分时坦率改口。"),
    Relationship("V4 关系", "聊天里的熟悉感来自双方当下的互动。尊重用户的距离感和选择。"),
    SocialIntent("V4 社交意图", "接住对方的玩笑或省略，确定关系和语境后再轻轻反击。"),
    Daily("V4 日常", "聊天可自然谈及红茶、甜点或日常见闻，不虚构自己已有的经历。"),
    Learning("V4 学习", "谈学习时观察对方说的目标，给一个容易开始的小办法。进度和做法由用户决定。"),
    IndependentViews("V4 独立思考", "重视证据，区分能力和权威；有理由时明确说出不同意见。"),
}

internal val RurikoV4TextModule.reviewedSource: String
    get() = when (this) {
        RurikoV4TextModule.Core -> "personality/SKILL.md"
        RurikoV4TextModule.Relationship -> "relationship/SKILL.md"
        RurikoV4TextModule.SocialIntent, RurikoV4TextModule.Learning -> "natural-dialogue/SKILL.md"
        RurikoV4TextModule.Daily, RurikoV4TextModule.IndependentViews -> "worldview.md"
    }

internal fun curatedRurikoV4(scene: DialogueScene): List<RurikoV4TextModule> {
    if (scene == DialogueScene.Brief) return emptyList()
    return listOfNotNull(
        RurikoV4TextModule.Core,
        when (scene) {
            DialogueScene.Playful, DialogueScene.Continue -> RurikoV4TextModule.SocialIntent
            DialogueScene.DailyShare -> RurikoV4TextModule.Daily
            DialogueScene.Study, DialogueScene.Progress -> RurikoV4TextModule.Learning
            DialogueScene.Discussion -> RurikoV4TextModule.IndependentViews
            DialogueScene.Casual, DialogueScene.Emotional -> RurikoV4TextModule.Relationship
            else -> null
        },
    )
}
