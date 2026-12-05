package com.roulete.chastity

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RurikoLogicTest {
    @Test
    fun idleChatDoesNotLoadSituationalSkills() {
        val loaded = RurikoLogic.route("今天天气不错", openTasks = 3, activePunishment = false)
        assertTrue(loaded.isEmpty())
    }

    @Test
    fun breachLoadsPunishmentAndNotImage() {
        val loaded = RurikoLogic.route("昨天的单词没做", openTasks = 1, activePunishment = false)
        assertTrue(loaded.contains("punishment"))
        assertTrue(loaded.contains("life-management"))
        assertFalse(loaded.contains("novelai-image"))
    }

    @Test
    fun pictureRequestLoadsOnlyTheImageSkillAmongTools() {
        val loaded = RurikoLogic.route("画一张窗边的样子", openTasks = 0, activePunishment = false)
        assertEquals(listOf("novelai-image"), loaded)
    }

    @Test
    fun disabledPhysicalPunishmentIsRejected() {
        val library = """
            {"max_combined_items":2,"daily_physical_minutes_limit":10,"daily_physical_repetitions_limit":15,
            "items":[{"id":"standing","name":"短时间罚站","category":"physical","enabled":false,"min":1,"max":3,"unit":"分钟"},
            {"id":"recite_rules","name":"复述规矩","category":"discipline","enabled":true,"min":1,"max":3,"unit":"条"}]}
        """.trimIndent()
        val verdict = RurikoLogic.validatePunishment(library, listOf(PunishmentChoice("standing", 2)), 0, 0)
        assertTrue(verdict.assigned.isEmpty())
    }

    @Test
    fun tooManyItemsAndDailyCapAreRejected() {
        val library = """
            {"max_combined_items":2,"daily_physical_minutes_limit":10,"daily_physical_repetitions_limit":15,
            "items":[
            {"id":"walking","name":"步行","category":"physical","enabled":true,"min":5,"max":15,"unit":"分钟"},
            {"id":"a","name":"甲","category":"study","enabled":true,"min":1,"max":5,"unit":"题"},
            {"id":"b","name":"乙","category":"study","enabled":true,"min":1,"max":5,"unit":"题"}]}
        """.trimIndent()
        val tooMany = RurikoLogic.validatePunishment(
            library,
            listOf(PunishmentChoice("a", 1), PunishmentChoice("b", 1), PunishmentChoice("walking", 5)),
            0,
            0,
        )
        assertTrue(tooMany.assigned.isEmpty())
        val capped = RurikoLogic.validatePunishment(library, listOf(PunishmentChoice("walking", 5)), 8, 0)
        assertTrue(capped.assigned.isEmpty())
        val allowed = RurikoLogic.validatePunishment(library, listOf(PunishmentChoice("a", 2)), 8, 0)
        assertEquals(1, allowed.assigned.size)
    }

    @Test
    fun basicNeedsCannotBecomeRules() {
        assertFalse(RurikoLogic.ruleAllowed("不许喝水", "全天"))
        assertTrue(RurikoLogic.ruleAllowed("日语单词", "每天二十个"))
    }

    @Test
    fun sceneKeepsEnglishTagsAndDropsFixedAppearanceEdits() {
        val parsed = RurikoLogic.parseScene(
            JSONObject()
                .put("mode", "new_scene")
                .put("scene", "cafe window")
                .put("outfit", "校服<script>")
                .put("caption", "窗边坐着。"),
        )
        assertEquals("cafe window", parsed?.scene)
        assertFalse(parsed?.outfit.orEmpty().contains("<"))
        assertNull(RurikoLogic.parseScene(JSONObject().put("mode", "new_scene").put("scene", "只有中文")))
        val merged = RurikoLogic.mergePositive("black hair, blue eyes", "anime", "", "blue eyes, cafe")
        assertEquals("black hair, blue eyes, anime, cafe", merged)
    }

    @Test
    fun assembleOmitsUnloadedSkills() {
        val pack = RurikoPack(
            system = "你是琉璃子。长瀞早濑53%、艾斯德斯33%、忍野忍14%。",
            character = """{"influences":{"Nagatoro":53,"Esdeath":33,"Shinobu":14}}""",
            worldview = "世界观不该出现",
            examples = "[]",
            skills = mapOf(
                "personality" to "人格常驻",
                "speech-style" to "语言常驻",
                "natural-dialogue" to "对话常驻",
                "punishment" to "处罚技能不该出现",
                "novelai-image" to "生图技能不该出现",
            ),
            punishment = """{"items":[]}""",
            reward = """{"items":[]}""",
            management = "{}",
            appearance = "black hair",
            style = "anime",
            negative = "",
            outfits = "[]",
            memoryRules = "[]",
            memoryTasks = "[]",
            memoryRelationship = "{}",
            memoryVisual = "{}",
        )
        val text = RurikoLogic.assemble(pack, emptyList())
        assertTrue(text.contains("53"))
        assertTrue(text.contains("人格常驻"))
        assertFalse(text.contains("处罚技能不该出现"))
        assertFalse(text.contains("生图技能不该出现"))
        assertFalse(text.contains("世界观不该出现"))
    }
}
