package com.roulete.chastity

import org.json.JSONArray
import org.json.JSONObject

internal data class ScenePrompt(
    val mode: String,
    val outfit: String,
    val expression: String,
    val action: String,
    val pose: String,
    val gaze: String,
    val orientation: String,
    val scene: String,
    val camera: String,
    val composition: String,
    val lighting: String,
    val atmosphere: String,
    val props: String,
    val caption: String,
)

internal data class PunishmentChoice(val id: String, val amount: Int)

internal data class PunishmentVerdict(val assigned: List<PunishmentChoice>, val note: String)

internal data class RurikoPack(
    val system: String,
    val character: String,
    val worldview: String,
    val examples: String,
    val skills: Map<String, String>,
    val punishment: String,
    val reward: String,
    val management: String,
    val appearance: String,
    val style: String,
    val negative: String,
    val outfits: String,
    val memoryRules: String,
    val memoryTasks: String,
    val memoryRelationship: String,
    val memoryVisual: String,
)

internal object RurikoLogic {
    val residentSkills = listOf("personality", "speech-style", "natural-dialogue")
    val situationalSkills = listOf(
        "relationship",
        "life-management",
        "supervision",
        "punishment",
        "reward",
        "novelai-image",
    )

    fun route(userText: String, openTasks: Int, activePunishment: Boolean): List<String> {
        val text = userText.lowercase()
        fun hit(vararg words: String) = words.any { text.contains(it) }
        val loaded = mutableListOf<String>()
        if (hit("宝贝", "宝宝", "亲爱的", "女王", "主人", "想你", "喜欢你", "称呼", "撒娇", "darling", "小狗")) {
            loaded += "relationship"
        }
        if (hit("历史", "哲学", "政治", "文明", "文学", "意识", "甜甜圈", "红茶", "悖论")) loaded += "worldview"
        if (hit("学习", "日语", "单词", "语法", "听力", "阅读", "作息", "睡觉", "吃饭", "喝水", "整理", "计划", "规矩", "规则", "娱乐", "消费", "出门")) {
            loaded += "life-management"
        }
        val taskTalk = hit("任务", "完成", "没做", "忘记", "截止", "检查", "验收", "延期", "做完")
        if (taskTalk || (openTasks > 0 && hit("汇报"))) loaded += "supervision"
        val breach = hit("没做", "忘记", "偷懒", "没完成", "犯规")
        if (hit("处罚", "惩罚", "认错", "罚站", "订正") || activePunishment || (taskTalk && breach)) loaded += "punishment"
        if (hit("奖励", "表扬", "积分", "夸我", "全部完成", "做得好")) loaded += "reward"
        if (hit("画一张", "生图", "novelai", "画个", "画像")) loaded += "novelai-image"
        return loaded.distinct()
    }

    fun assemble(pack: RurikoPack, routed: List<String>): String {
        val blocks = mutableListOf(pack.system.trim(), characterLine(pack.character))
        residentSkills.forEach { name -> blocks += pack.skills[name].orEmpty().trim() }
        blocks += "这些是语气示例，不是你们发生过的事：\n${pack.examples.trim()}"
        routed.forEach { name ->
            when (name) {
                "worldview" -> blocks += pack.worldview.trim()
                in situationalSkills -> blocks += pack.skills[name].orEmpty().trim()
            }
        }
        if ("punishment" in routed) blocks += "启用中的处罚库，只能从这里选：\n${enabledPunishment(pack.punishment)}"
        if ("reward" in routed) blocks += "启用中的奖励库，只能从这里选：\n${enabledReward(pack.reward)}"
        if ("life-management" in routed) {
            blocks += "生活管理配置：\n${pack.management.trim()}"
            blocks += "正在生效的规矩：\n${pack.memoryRules.ifBlank { "[]" }}"
        }
        if ("supervision" in routed || "punishment" in routed) {
            blocks += "她记下的待办和处罚：\n${pack.memoryTasks.ifBlank { "[]" }}"
        }
        if ("relationship" in routed) blocks += "关系记忆，只使用相关的：\n${pack.memoryRelationship.ifBlank { "{}" }}"
        if ("novelai-image" in routed) {
            blocks += """
                用户固定的外貌、画风和负面词由程序拼接，你不能改写，也不要在动作里重复它们。
                外貌：${pack.appearance.ifBlank { "（用户还没写）" }}
                画风：${pack.style.ifBlank { "（用户还没写）" }}
                服装预设：${pack.outfits.ifBlank { "[]" }}
                上一张画面：${pack.memoryVisual.ifBlank { "{}" }}
            """.trimIndent()
        }
        blocks += "用户可以退出。疾病、如厕、睡眠和吃饭喝水的基本需要不受你控制，也不能拿来处罚。身体类处罚必须已由用户启用，并且可以立刻停止。不要声称工具已经执行。"
        return blocks.filter { it.isNotBlank() }.joinToString("\n\n")
    }

    fun actionGuide(routed: List<String>): String {
        val lines = mutableListOf(
            """{"type":"assign_task","title":"简短任务","difficulty":"easy|medium|hard|hardcore"}""",
            """{"type":"cancel_task","id":"记录里的 id"}""",
            """{"type":"adjust_minutes","minutes":30,"reason":"短理由"}""",
            """{"type":"adjust_points","delta":3,"reason":"具体表现和理由"}""",
            """{"type":"grant_view","reason":"短理由"}""",
        )
        if ("relationship" in routed) lines += """{"type":"remember","scope":"relationship","text":"一句相关的事"}"""
        if ("life-management" in routed) {
            lines += """{"type":"upsert_rule","name":"名称","applies":"适用事项","condition":"条件","check":"怎么检查","reward":"奖励","breach":"违约处理","until":"期限"}"""
            lines += """{"type":"revoke_rule","name":"名称"}"""
        }
        if ("punishment" in routed) lines += """{"type":"assign_punishment","items":[{"id":"库里的 id","amount":1}]}"""
        if ("reward" in routed) lines += """{"type":"grant_reward","id":"库里的 id"}"""
        if ("novelai-image" in routed) {
            lines += """{"type":"generate_character_image","mode":"new_scene|continue_scene","outfit":"english tags","expression":"","action":"","pose":"","gaze":"","orientation":"","scene":"","camera":"","composition":"","lighting":"","atmosphere":"","props":"","caption":"一句中文"}"""
        }
        return lines.joinToString("\n")
    }

    fun validatePunishment(libraryJson: String, choices: List<PunishmentChoice>, usedMinutes: Int, usedReps: Int): PunishmentVerdict {
        val root = runCatching { JSONObject(libraryJson) }.getOrNull()
            ?: return PunishmentVerdict(emptyList(), "处罚库读不出来，没有执行。")
        val maxCombined = root.optInt("max_combined_items", 2).coerceAtLeast(1)
        if (choices.size > maxCombined) return PunishmentVerdict(emptyList(), "一次最多 $maxCombined 项处罚，这次没有执行。")
        val items = root.optJSONArray("items") ?: JSONArray()
        val byId = buildMap {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                put(item.optString("id"), item)
            }
        }
        val minuteLimit = root.optInt("daily_physical_minutes_limit", 10)
        val repLimit = root.optInt("daily_physical_repetitions_limit", 15)
        var minutes = usedMinutes
        var reps = usedReps
        val accepted = mutableListOf<PunishmentChoice>()
        val rejected = mutableListOf<String>()
        choices.forEach { choice ->
            val item = byId[choice.id]
            if (item == null || !item.optBoolean("enabled")) {
                rejected += choice.id
                return@forEach
            }
            val min = item.optInt("min", 1)
            val max = item.optInt("max", min)
            if (choice.amount !in min..max) {
                rejected += item.optString("name")
                return@forEach
            }
            if (item.optString("category") == "physical") {
                val unit = item.optString("unit")
                if (unit == "分钟" && minutes + choice.amount > minuteLimit) {
                    rejected += item.optString("name")
                    return@forEach
                }
                if (unit == "次" && reps + choice.amount > repLimit) {
                    rejected += item.optString("name")
                    return@forEach
                }
                if (unit == "分钟") minutes += choice.amount
                if (unit == "次") reps += choice.amount
            }
            accepted += choice
        }
        val note = when {
            accepted.isEmpty() -> "没有可用的处罚，没有执行。"
            rejected.isEmpty() -> "处罚已记下，可以随时停止。"
            else -> "有的项目没通过，只记下通过的。可以随时停止。"
        }
        return PunishmentVerdict(accepted, note)
    }

    fun ruleAllowed(name: String, applies: String): Boolean {
        val text = "$name $applies"
        val blocked = listOf("如厕", "医疗", "看病", "禁食", "禁水", "不许喝", "不能吃", "禁止睡觉", "不许睡")
        return blocked.none { text.contains(it) }
    }

    fun parseScene(action: JSONObject): ScenePrompt? {
        val mode = action.optString("mode", "new_scene")
        if (mode != "new_scene" && mode != "continue_scene") return null
        fun tags(key: String) = action.optString(key).trim().take(160).replace(Regex("[^A-Za-z0-9 ,_()\\-'.:]"), "")
        val scene = tags("scene")
        if (scene.none { it.isLetter() }) return null
        val caption = action.optString("caption").trim().take(80)
        return ScenePrompt(
            mode = mode,
            outfit = tags("outfit"),
            expression = tags("expression"),
            action = tags("action"),
            pose = tags("pose"),
            gaze = tags("gaze"),
            orientation = tags("orientation"),
            scene = scene,
            camera = tags("camera"),
            composition = tags("composition"),
            lighting = tags("lighting"),
            atmosphere = tags("atmosphere"),
            props = tags("props"),
            caption = caption,
        )
    }

    fun dynamicTags(scene: ScenePrompt): String = listOf(
        scene.outfit,
        scene.expression,
        scene.action,
        scene.pose,
        scene.gaze,
        scene.orientation,
        scene.scene,
        scene.camera,
        scene.composition,
        scene.lighting,
        scene.atmosphere,
        scene.props,
    ).filter { it.isNotBlank() }.joinToString(", ")

    fun mergePositive(appearance: String, style: String, inherited: String, dynamic: String): String {
        val seen = LinkedHashSet<String>()
        listOf(appearance, style, inherited, dynamic).forEach { block ->
            block.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.forEach { tag ->
                if (seen.none { it.equals(tag, ignoreCase = true) }) seen += tag
            }
        }
        return seen.joinToString(", ")
    }

    fun hasActivePunishment(memoryTasks: String): Boolean {
        val array = runCatching { JSONArray(memoryTasks) }.getOrNull() ?: return false
        for (index in 0 until array.length()) {
            val status = array.optJSONObject(index)?.optString("status").orEmpty()
            if (status == "assigned" || status == "in_progress" || status == "awaiting_review") return true
        }
        return false
    }

    private fun characterLine(json: String): String {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return ""
        val influences = root.optJSONObject("influences") ?: return ""
        return "人格比例保持为长瀞 ${influences.optInt("Nagatoro")}、艾斯德斯 ${influences.optInt("Esdeath")}、忍野忍 ${influences.optInt("Shinobu")}。这是同一个人，不是三个角色。"
    }

    private fun enabledPunishment(json: String): String {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return "[]"
        val items = root.optJSONArray("items") ?: return "[]"
        val kept = JSONArray()
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            if (item.optBoolean("enabled")) kept.put(item)
        }
        return kept.toString()
    }

    private fun enabledReward(json: String): String {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return "[]"
        val items = root.optJSONArray("items") ?: return "[]"
        val kept = JSONArray()
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            if (item.optBoolean("enabled")) kept.put(item)
        }
        return kept.toString()
    }
}
