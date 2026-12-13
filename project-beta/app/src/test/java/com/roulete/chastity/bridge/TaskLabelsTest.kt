package com.roulete.chastity.bridge

import com.roulete.chastity.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TaskLabelsTest {
    @get:Rule val folder = TemporaryFolder()
    private val today = "2026-01-01"
    private val tomorrow = "2026-01-02"
    private val tasks = DAILY_AUTO_MISSIONS + listOf(
        DailyTask("v18","整理书桌",bridgeCategory="exercise",rewardTokens=5,
            difficulty=MissionDifficulty.Easy,validationStatus=MissionValidationStatus.Validated),
        DailyTask("once","日语阅读",bridgeSchedule="once",completed=true,bridgeCategory="life"),
        DailyTask("custom","未识别"),DailyTask("tpl","锻炼",missionSource=MissionSource.Template),
        DailyTask("bridge-ordinary-synthetic","教学",bridgeCategory="study"),
        DailyTask("role","复习",missionSource=MissionSource.Ai),
    )

    @Test fun legacyImportIsLocalAtomicAndPersistentWithoutChangingAccessOrReward() {
        val dir = folder.newFolder()
        val store = TaskLabelStore(dir)
        val restored = tasks.map { it.toEntity().toDailyTask() }
        val labels = store.open(restored,today)
        val device = UUID.randomUUID()
        val query = BridgeSoftwareTaskChange(BridgeOrdinaryTaskAction.ListTasks,null,null,null)
        fun stamp() = softwareTaskReadStamp(softwareTaskReadPreview(restored,query,device),device)
        val before = stamp()
        val old = restored.single { it.id == "v18" }
        assertEquals("运动",labels.label(old.copy(title="学习",bridgeCategory=null),tomorrow))
        val created = labels.name(null,"自定义组")
        val key = created.custom.single().id
        val assigned = created.assign(restored,today,key,false)
        store.save(labels,assigned)
        assertThrows(IllegalStateException::class.java) { store.save(labels,created) }
        val reopen = TaskLabelStore(dir).open(emptyList(),tomorrow)
        assertEquals(assigned,reopen)
        restored.forEach { assertEquals("自定义组",reopen.label(it,today)) }
        assertEquals("自定义组",reopen.label(restored.single { it.id=="once" },tomorrow))
        assertEquals("运动",reopen.label(old,tomorrow))
        assertFalse(restored.single { it.id == "custom" }.isOriginalSoftwareTask())
        assertFalse(restored.single { it.id == "role" }.isOriginalSoftwareTask())
        assertEquals(before,stamp())
        assertEquals(tasks,restored)
        assertFalse(dir.listFiles()!!.single().readText().contains("日语阅读"))
    }

    @Test fun dailyInstanceNeverOverridesNextDayEvenForProtectedAndRenamedRows() {
        val daily = tasks.filter { it.ordinaryTaskSchedule()=="daily" }
        val value = TaskLabels().assign(daily,today,"exercise",true).assign(daily,today,"",false)
        val inherit = value.assign(daily,today,null,false)
        val reset = AppState(tasks=tasks,lastResetDay=today).withDailyReset(false,tomorrow)
        daily.forEach { task ->
            assertEquals("未分类",value.label(task,today))
            assertEquals("运动",inherit.label(task.copy(title="改名",missionSource=MissionSource.Custom),today))
            val next = reset.tasks.single { it.id == task.id }
            assertEquals("运动",value.label(next,tomorrow))
            assertEquals(task.taskExclusion(),next.taskExclusion())
        }
        assertThrows(IllegalArgumentException::class.java) { value.assign(tasks,today,"exercise",true) }
    }

    @Test fun removalMigratesAllCyclesOnceAndTemplatesAcrossReopenWithoutChangingMissions() {
        val daily = tasks.filter { it.ordinaryTaskSchedule() == "daily" }
        val previous = "2025-12-31"
        val directory = folder.newFolder()
        val store = TaskLabelStore(directory)
        val original = store.open(tasks,today)
        val named = original.name(null,"待清理").name(null,"新分组")
        val from = named.custom.first().id
        val to = named.custom.last().id
        val before = named.assign(daily,previous,from,false).assign(tasks,today,from,false)
            .assign(daily,today,from,true).assign(listOf(daily.first()),today,"",false)
        val savedRows = tasks.map { it.toEntity() }
        store.save(original,before)
        assertFalse(before.deletionTargets(from).any { it.id == from })
        assertTrue(before.deletionTargets(from).any { it.id == to })
        store.save(before,before.delete(from,to))
        val after = TaskLabelStore(directory).open(tasks,tomorrow)
        assertFalse(after.encode().contains(from))
        assertEquals("未分类",after.label(daily.first(),today))
        assertTrue(daily.all { after.label(it,previous) == "新分组" && after.label(it,tomorrow) == "新分组" })
        assertTrue(tasks.drop(1).all { after.label(it,today) == "新分组" })
        assertEquals("新分组",after.label(tasks.single { it.id == "once" },tomorrow))
        assertEquals(savedRows,tasks.map { it.toEntity() })
        val builtin = after.delete(to,"study")
        store.save(after,builtin)
        assertTrue(daily.all { TaskLabelStore(directory).open(tasks,tomorrow).label(it,tomorrow) == "学习" })
        assertEquals("未分类",builtin.label(daily.first(),today))
    }

    @Test fun removalRejectsSelfMissingAndStaleChoiceWithoutPartialMigration() {
        val dir = folder.newFolder()
        val store = TaskLabelStore(dir)
        val original = store.open(tasks,today)
        val named = original.name(null,"来源").name(null,"候选")
        val from = named.custom.first().id
        val to = named.custom.last().id
        val before = named.assign(tasks,today,from,false)
        store.save(original,before)
        assertThrows(IllegalArgumentException::class.java) { before.delete(from,from) }
        assertThrows(IllegalArgumentException::class.java) { before.delete(from,"unknown") }
        assertThrows(IllegalArgumentException::class.java) { before.delete("unknown","") }
        val stale = before.delete(from,to)
        val concurrent = before.delete(to,"")
        TaskLabelStore(dir).save(before,concurrent)
        assertThrows(IllegalArgumentException::class.java) { concurrent.delete(from,to) }
        assertThrows(IllegalStateException::class.java) { store.save(before,stale) }
        assertEquals(concurrent,TaskLabelStore(dir).open(tasks,tomorrow))
        assertTrue(tasks.all { concurrent.label(it,today) == "来源" })
        assertEquals("",concurrent.deletionTargets(from).first().id)
        val cleared = concurrent.delete(from,"")
        store.save(concurrent,cleared)
        assertTrue(tasks.all { TaskLabelStore(dir).open(tasks,tomorrow).label(it,today) == "未分类" })
    }

    @Test fun customOrderRenameRemovalClearsBothKindsOfReferenceWithoutDeletingRows() {
        val daily = tasks.filter { it.ordinaryTaskSchedule()=="daily" }
        val created = TaskLabels().name(null,"甲").name(null,"乙")
        val id = created.custom.last().id
        val changed = created.assign(tasks,today,id,false).assign(daily,today,id,true)
            .move(1,-1).name(id,"新的类别")
        assertEquals(id,changed.custom.first().id)
        assertTrue(tasks.all { changed.label(it,today) == "新的类别" })
        val dir = folder.newFolder()
        val store = TaskLabelStore(dir)
        val original = store.open(tasks,today)
        store.save(original,changed)
        assertEquals(changed, TaskLabelStore(dir).open(tasks,tomorrow))
        store.save(changed,changed.delete(id,""))
        val removed = TaskLabelStore(dir).open(tasks,tomorrow)
        assertTrue(tasks.all { removed.label(it,today) == "未分类" })
        assertTrue(daily.all { removed.label(it,tomorrow) == "未分类" })
        assertFalse(removed.encode().contains(id))
        assertThrows(IllegalArgumentException::class.java) { removed.assign(tasks,today,id,false) }
        assertThrows(IllegalArgumentException::class.java) { removed.name(null,"学习") }
    }
}
