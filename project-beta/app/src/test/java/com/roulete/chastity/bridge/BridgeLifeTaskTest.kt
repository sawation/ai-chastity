package com.roulete.chastity.bridge

import com.roulete.chastity.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class BridgeLifeTaskTest {
    private val device = UUID.randomUUID()
    private val list = BridgeSoftwareTaskChange(BridgeOrdinaryTaskAction.ListTasks,null,null,null)

    @Test fun actualNativeDefinitionsAndOldRowsUseOnePrivacyBoundary() {
        val daily = DAILY_AUTO_MISSIONS.map { it.toEntity().toDailyTask() }
        val household = daily.single { it.id == "daily_hygiene" }
        assertEquals(listOf(household),softwareTaskReadPreview(daily,list,device))
        assertEquals("life",household.categoryForBridge())
        assertTrue(household.isOrdinarySoftwareRewardCandidate())
        assertFalse(household.copy(title = "整理房间").isOriginalSoftwareTask())
        assertFalse(household.copy(missionSource = MissionSource.Custom).isOriginalSoftwareTask())
        assertFalse(household.copy(bridgeDetails = "说明").isOriginalSoftwareTask())
        assertEquals(household,household.classifiedForBridge("exercise"))
        val others = daily - household
        others.forEach { protected ->
            for (category in ordinaryCategories.keys) {
                assertEquals(protected,protected.classifiedForBridge(category))
                val forged = protected.copy(title="整理房间",bridgeCategory=category)
                assertFalse(forged.isOriginalSoftwareTask())
                assertFalse(forged.isOrdinarySoftwareRewardCandidate())
                val diagnostic = forged.toEntity().localTaskDiagnostic().row
                assertFalse(diagnostic.contains(forged.title))
                assertTrue(diagnostic.contains(forged.diagnosticTag()))
            }
        }
    }

    @Test fun sourceAndFieldChecksAlwaysPrecedeLabels() {
        val base = DailyTask(id="legacy",title="学习笔记",difficulty=MissionDifficulty.Easy,rewardTokens=5,
            validationStatus=MissionValidationStatus.Validated)
        for (label in ordinaryCategories.keys) {
            for (bad in listOf("锁具","身体控制","奖 惩","隐 私","lockbox","私照","钥匙","懲罰","credential","惩罚")) {
                listOf(base.copy(title="复习$bad"),base.copy(bridgeDetails=bad),base.copy(bridgeAcceptance=bad),base.copy(validationReason=bad)).forEach {
                    assertSame(it,it.classifiedForBridge(label))
                    val row = it.copy(bridgeCategory=label)
                    assertFalse(row.isOriginalSoftwareTask())
                    assertFalse(row.isOrdinarySoftwareRewardCandidate())
                    assertFalse(row.toEntity().localTaskDiagnostic().row.contains(bad))
                }
            }
        }
        assertEquals(TaskExclusion.Source,base.toEntity().copy(missionSource="unknown").localTaskDiagnostic().reason)
        assertFalse(base.copy(missionSource=MissionSource.Ai,bridgeCategory="life").isOriginalSoftwareTask())
    }

    @Test fun manualCorrectionPreservesIdentityReviewAndRewardAndAutomaticRecognizersStayDistinct() {
        val old = DailyTask(id="legacy-once",title="整理书桌",bridgeCategory="exercise",bridgeSchedule="once",
            validationStatus=MissionValidationStatus.Validated,difficulty=MissionDifficulty.Medium,
            rewardTokens=7,bridgeRevision=4,validationReason="合成审核")
        val restored = old.toEntity().toDailyTask()
        assertEquals(old,restored)
        assertEquals("exercise",restored.categoryForBridge())
        val corrected = restored.classifiedForBridge("life")
        assertEquals(old.copy(bridgeCategory="life"),corrected)
        assertEquals(old.bridgeTaskReference(device),corrected.bridgeTaskReference(device))
        assertNotEquals(softwareTaskReadStamp(listOf(old),device),softwareTaskReadStamp(listOf(corrected),device))
        assertEquals("life",corrected.classifiedForBridge(null).categoryForBridge())
        val unclear = DailyTask(title="周末计划",missionSource=MissionSource.Template)
        assertEquals(TaskExclusion.Unclassified,unclear.taskExclusion())
        assertTrue(unclear.toEntity().localTaskDiagnostic().row.contains("模板"))
        assertTrue(unclear.classifiedForBridge("life").isOriginalSoftwareTask())
        assertFalse(unclear.classifiedForBridge("life").classifiedForBridge(null).isOriginalSoftwareTask())
        assertEquals("exercise",DailyTask(title="锻炼或拉伸").categoryForBridge())
        assertEquals("study",DailyTask(title="N1 阅读").categoryForBridge())
        assertEquals("life",DailyTask(title="晚上复盘",missionSource=MissionSource.Template).categoryForBridge())
    }

    @Test fun eligibilityAndFiltersPrecedeCursorAndPageLimit() {
        val ordinary = (1..15).map { DailyTask(id="native-$it",title="洗碗",completed=it%2==0,
            missionSource=if (it%2==0) MissionSource.Template else MissionSource.Daily,
            bridgeSchedule=if (it%3==0) "once" else null) }
        val rows = ordinary + DailyTask(title="未识别") + DailyTask(title="私密",bridgeCategory="life")
        val preview = softwareTaskReadPreview(rows,list,device)
        val rest = softwareTaskReadPreview(rows,list.copy(afterTaskRef=preview.last().bridgeTaskReference(device)),device)
        assertEquals(12,preview.size)
        assertEquals(3,rest.size)
        assertEquals(ordinary.toSet(),(preview+rest).toSet())
        assertEquals(5,softwareTaskReadPreview(rows,list.copy(scheduleFilter="once"),device).size)
        assertEquals(7,softwareTaskReadPreview(rows,list.copy(completedFilter=true),device).size)
        assertEquals(2,rows.count { it.toEntity().localTaskDiagnostic().reason != null })
    }
}
