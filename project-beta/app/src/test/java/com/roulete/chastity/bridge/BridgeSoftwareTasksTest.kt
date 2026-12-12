package com.roulete.chastity.bridge

import com.roulete.chastity.AppState
import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.toMetaEntity
import com.roulete.chastity.withDailyReset
import java.time.Instant
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BridgeSoftwareTasksTest {
    private val now = Instant.parse("2026-01-01T15:59:00Z")
    private val device = UUID.randomUUID()
    private val initial = AppState(betaTokens = 18, lockedUntilMillis = 27L, tasks = listOf(
        DailyTask(id = "legacy-task", title = "日语阅读"),
        DailyTask(id = "excluded-task", title = "合成非普通任务"),
    ))
    private val content = BridgeSoftwareTaskContent("阅读日语课本", "复习第一课", "study", "once", null)

    private fun command(action: BridgeOrdinaryTaskAction, task: DailyTask? = null) = BridgeDraftRequest(
        BridgeSandboxDraftNamespace, UUID.randomUUID(), UUID.randomUUID(), "", now.minusSeconds(1), now.plusSeconds(60),
        BridgeSandboxDraft(device, "", "", "", null), taskManagement = BridgeSoftwareTaskChange(action,
            task?.bridgeTaskReference(device), task?.bridgeRevision?.takeIf { !action.readsText }, content.takeIf { action.editsContent }),
    )

    @Test fun editsOriginalTaskAndRequiresSecondReviewBeforeCompletion() {
        val rows = TaskRows(initial)
        val writer = BridgeSoftwareTaskWriter(rows) { now }
        val edit = command(BridgeOrdinaryTaskAction.Update, initial.tasks.first())
        assertEquals(BridgeDraftStatus.Denied, writer.run(edit, rows.state) { false }.status)
        val updated = writer.run(edit, rows.state) { true }.originalTask!!.task
        assertEquals("legacy-task", updated.id)
        assertEquals("阅读日语课本", updated.title)
        assertEquals(MissionValidationStatus.Draft, updated.validationStatus)
        assertEquals(0, updated.rewardTokens)
        assertEquals(1, updated.bridgeRevision)
        assertNull(writer.run(edit, rows.state) { true }.originalTask)
        assertEquals(BridgeDraftStatus.Stale,
            writer.run(edit.copy(operationId = UUID.randomUUID(), idempotencyKey = UUID.randomUUID()), rows.state) { true }.status)
        val reviewed = writer.run(command(BridgeOrdinaryTaskAction.Review, updated), rows.state) { true }.originalTask!!.task
        assertEquals(MissionValidationStatus.Validated, reviewed.validationStatus)
        assertEquals(5, reviewed.rewardTokens)
        assertTrue(reviewed.isOrdinarySoftwareRewardCandidate())
        val archived = writer.run(command(BridgeOrdinaryTaskAction.Archive, reviewed), rows.state) { true }.originalTask!!.task
        assertTrue(archived.bridgeArchived)
        assertFalse(archived.isOrdinarySoftwareRewardCandidate())
        assertEquals(18, rows.state.betaTokens)
        assertEquals(27L, rows.state.lockedUntilMillis)
        assertEquals(2, rows.state.tasks.size)
    }

    @Test fun appliesCreateAtomicallyAndReadOnlySharesTheApprovedProjection() {
        val rows = TaskRows(initial)
        val writer = BridgeSoftwareTaskWriter(rows) { now }
        val create = command(BridgeOrdinaryTaskAction.Create)
        rows.failReceipt = true
        assertThrows(IllegalStateException::class.java) { writer.run(create, rows.state) { true } }
        assertEquals(initial, rows.state)
        rows.failReceipt = false
        val createdReceipt = writer.run(create, rows.state) { true }.receipt!!
        assertFalse(createdReceipt.taskReportSharesText)
        assertEquals(0, JSONObject(createdReceipt.taskReportJson!!).getJSONArray("entries").getJSONObject(0).optString("title").length)
        assertEquals(3, rows.state.tasks.size)

        val list = command(BridgeOrdinaryTaskAction.ListTasks)
        val preview = softwareTaskReadPreview(rows.state.tasks, list.taskManagement!!, device)
        val approval = softwareTaskReadStamp(preview, device)
        val confirmed = writer.run(list.copy(approvedTaskRead = approval), rows.state) { true }.receipt!!
        assertTrue(confirmed.taskReportSharesText)
        val items = JSONObject(confirmed.taskReportJson!!).getJSONArray("entries")
        assertEquals(2, items.length())
        assertTrue((0 until items.length()).map { items.getJSONObject(it).getString("title") }.contains("日语阅读"))
        assertFalse(items.toString().contains("legacy-task"))

        val current = rows.state.tasks.first()
        val get = command(BridgeOrdinaryTaskAction.Get, current)
        val staleStamp = softwareTaskReadStamp(listOf(current), device)
        rows.state = rows.state.copy(tasks = rows.state.tasks.map { if (it.id == current.id) it.copy(title = "日语语法") else it })
        val stale = writer.run(get.copy(approvedTaskRead = staleStamp), rows.state) { true }
        assertEquals(BridgeDraftStatus.Stale, stale.status)
        assertNull(stale.receipt?.taskReportJson)
    }

    @Test fun softwareResetKeepsOneOffAndArchivedRecordsAndResetsDailyOrdinaryTask() {
        val single = DailyTask(id = "once", title = "阅读课本", completed = true, bridgeSchedule = "once")
        val daily = DailyTask(id = "daily", title = "复习单词", completed = true, bridgeSchedule = "daily")
        val archived = DailyTask(id = "archived", title = "阅读章节", completed = true, bridgeArchived = true)
        val changed = initial.copy(tasks = listOf(single, daily, archived), lastResetDay = "2000-01-01")
            .withDailyReset(legacyTimerEffects = false)
        assertEquals(single, changed.tasks.single { it.id == single.id })
        assertEquals(archived, changed.tasks.single { it.id == archived.id })
        assertFalse(changed.tasks.single { it.id == daily.id }.completed)
        assertEquals(initial.lockedUntilMillis, changed.lockedUntilMillis)
    }

    @Test fun scopedReadFiltersAndFingerprintDisallowSilentDisclosureOfChangedDetails() {
        val task = initial.tasks.first().copy(bridgeSchedule = "daily", bridgeCategory = "study", bridgeDetails = "读第一章")
        val rows = TaskRows(initial.copy(tasks = listOf(task)))
        val writer = BridgeSoftwareTaskWriter(rows) { now }
        val get = command(BridgeOrdinaryTaskAction.Get, task)
        val stamped = get.copy(approvedTaskRead = softwareTaskReadStamp(listOf(task), device))
        val result = writer.run(stamped, rows.state) { true }
        assertEquals("读第一章", JSONObject(result.receipt!!.taskReportJson!!).getJSONArray("entries").getJSONObject(0).getString("details"))
        val list = command(BridgeOrdinaryTaskAction.ListTasks)
        val filtered = list.taskManagement!!.copy(scheduleFilter = "once", completedFilter = false)
        val noItems = softwareTaskReadPreview(rows.state.tasks, filtered, device)
        assertTrue(noItems.isEmpty())
        val empty = writer.run(list.copy(taskManagement = filtered, approvedTaskRead = softwareTaskReadStamp(noItems, device)), rows.state) { true }
        assertEquals(0, JSONObject(empty.receipt!!.taskReportJson!!).getJSONArray("entries").length())
    }

    @Test fun tasksUseScopedCursorAndRetainReviewedCriteria() {
        val tasks = (1..15).map { DailyTask(id = "test-$it", title = "复习单词 $it", bridgeSchedule = "daily") }
        val rows = TaskRows(initial.copy(tasks = tasks))
        val writer = BridgeSoftwareTaskWriter(rows) { now }
        val first = command(BridgeOrdinaryTaskAction.ListTasks)
        val filter = first.taskManagement!!.copy(completedFilter = false, scheduleFilter = "daily")
        fun page(request: BridgeDraftRequest, change: BridgeSoftwareTaskChange): JSONObject {
            val visible = softwareTaskReadPreview(rows.state.tasks, change, device)
            val result = writer.run(request.copy(taskManagement = change,
                approvedTaskRead = softwareTaskReadStamp(visible, device)), rows.state) { true }
            return JSONObject(result.receipt!!.taskReportJson!!)
        }
        val firstPage = page(first, filter)
        assertEquals(12, firstPage.getJSONArray("entries").length())
        val second = page(command(BridgeOrdinaryTaskAction.ListTasks),
            filter.copy(afterTaskRef = firstPage.getString("next_cursor")))
        assertEquals(3, second.getJSONArray("entries").length())
        assertFalse(second.has("next_cursor"))

        val update = command(BridgeOrdinaryTaskAction.Update, tasks.first())
        val withCriteria = update.taskManagement!!.copy(content = content.copy(acceptance = "默写五个新词"))
        val saved = writer.run(update.copy(taskManagement = withCriteria), rows.state) { true }.originalTask!!.task
        assertEquals("默写五个新词", saved.bridgeAcceptance)
        val review = command(BridgeOrdinaryTaskAction.Review, saved)
        val result = writer.run(review.copy(taskManagement =
            review.taskManagement!!.copy(difficulty = com.roulete.chastity.MissionDifficulty.Hard)), rows.state) { true }
        assertEquals(10, result.originalTask!!.task.rewardTokens)
        val get = command(BridgeOrdinaryTaskAction.Get, result.originalTask.task)
        assertEquals("默写五个新词", page(get, get.taskManagement!!).getJSONArray("entries").getJSONObject(0).getString("acceptance"))
    }

    @Test fun nativeAndImportedRowsUseRealIdentityAndOrdinaryPrivacyFilter() {
        val ordinary = listOf(
            DailyTask(id = "native", title = "N1 备考", bridgeSchedule = "once", bridgeRevision = 4),
            DailyTask(id = "template", title = "锻炼或拉伸", missionSource = com.roulete.chastity.MissionSource.Template),
            DailyTask(id = "daily", title = "听写", missionSource = com.roulete.chastity.MissionSource.Daily, completed = true),
            DailyTask(id = "bridge-ordinary-fixture", title = "平板支撑", bridgeSchedule = "daily")
        )
        val untitled = DailyTask(id = "chapter", title = "第七章")
        assertFalse(untitled.isOriginalSoftwareTask())
        assertTrue(untitled.copy(bridgeCategory = "study").isOriginalSoftwareTask())
        assertFalse(untitled.copy(bridgeCategory = "study", title = "私聊记录").isOriginalSoftwareTask())
        val all = ordinary + listOf(ordinary[0].copy(id = "private", title = "日语私聊"),
            ordinary[1].copy(id = "excluded", bridgeDetails = "私人手机号"),
            ordinary[2].copy(id = "character", missionSource = com.roulete.chastity.MissionSource.Ai),
            ordinary[0].copy(id = "bridge-draft-old"))
        val filter = command(BridgeOrdinaryTaskAction.ListTasks).taskManagement!!
        assertEquals(ordinary.toSet(), softwareTaskReadPreview(all, filter, device).toSet())
        assertEquals(3, softwareTaskReadPreview(all, filter.copy(completedFilter = false), device).size)
        assertEquals(listOf(ordinary.first()), softwareTaskReadPreview(all, filter.copy(scheduleFilter = "once"), device))
        assertEquals(ordinary[0].bridgeTaskReference(device), ordinary[0].copy(title = "日语学习").bridgeTaskReference(device))
        assertNotEquals(ordinary[0].bridgeTaskReference(device), ordinary[0].bridgeTaskReference(UUID.randomUUID()))
        val rows = TaskRows(initial.copy(tasks = all))
        val writer = BridgeSoftwareTaskWriter(rows) { now }
        val create = command(BridgeOrdinaryTaskAction.Create)
        val proposal = create.taskManagement!!.copy(difficulty = com.roulete.chastity.MissionDifficulty.Medium)
        val draft = writer.run(create.copy(taskManagement = proposal), rows.state) { true }.originalTask!!.task
        assertEquals(0, draft.rewardTokens)
        val review = command(BridgeOrdinaryTaskAction.Review, draft)
        assertEquals(7, writer.run(review, rows.state) { true }.originalTask!!.task.rewardTokens)
    }

    private class TaskRows(var state: AppState) : BridgeSoftwareTaskRows {
        private val receipts = mutableListOf<BridgeDraftReceipt>()
        var failReceipt = false
        override fun meta() = state.toMetaEntity()
        override fun originalCustomTasks() = state.tasks
        override fun receipts(operation: String, key: String) = receipts.filter { it.operationId == operation || it.idempotencyKey == key }
        override fun insertReceipt(receipt: BridgeDraftReceipt) {
            check(!failReceipt)
            receipts += receipt
        }
        override fun changeOriginalTask(before: com.roulete.chastity.AppMetaEntity, projection: BridgeSoftwareTaskProjection, new: Boolean) {
            state = projection.publish(state)
        }
        override fun <T> transaction(block: () -> T): T {
            val old = state
            return try { block() } catch (failure: Exception) { state = old; throw failure }
        }
    }
}
