package com.roulete.chastity.bridge

import com.roulete.chastity.DailyTask
import com.roulete.chastity.MissionEntity
import com.roulete.chastity.MissionSource
import com.roulete.chastity.MissionDifficulty
import com.roulete.chastity.MissionValidationStatus
import com.roulete.chastity.toDailyTask
import java.text.Normalizer

internal val ordinaryCategories = linkedMapOf("study" to "学习", "exercise" to "运动", "life" to "生活")

internal enum class TaskExclusion(val label: String) {
    Draft("旧草稿"), Source("来源不支持"), Character("角色任务"), Protected("受保护的系统任务"),
    SensitiveTitle("标题涉及隐私或受限内容"), SensitiveDetails("要求、标准或审核记录涉及受限内容"),
    Invalid("分类、周期、版本或奖励格式不兼容"), Unclassified("待本人分类"),
}

// Restrict automatic recognition to ordinary chores and routines. Ambiguous legacy titles
// require a local decision. A classification can never override provenance or content checks.
private val routine = Regex("^(?:今天|早上|中午|下午|晚上|每日|每天|睡前|按时|记得)?(?:整理(?:书桌|桌面|房间|床铺|衣柜)|打扫(?:房间|卫生|厨房)|做家务|扫地|拖地|洗碗|洗衣服|晾衣服|倒垃圾|浇花|买菜|做饭|吃(?:早|午|晚)饭|吃(?:早|午|晚)餐|喝水|刷牙|洗脸|洗澡|早睡|早起|铺床|遛狗|喂猫|洗澡并清洁干净|复盘)(?:[ ]?[0-9]{1,3}(?:次|分钟|杯))?$")
private val exerciseTitle = Regex("健身|跑步机|俯卧撑|深蹲|平板支撑|跳绳|游泳|骑行|仰卧起坐|运动|锻炼|慢跑|跑步|散步|拉伸|步行|瑜伽|cycling|exercise|walking", RegexOption.IGNORE_CASE)
private val protectedDaily = setOf("daily_health_check", "daily_lock_secure", "daily_reflection")
private val additionalPrivate = Regex("鎖|鑰匙|懲罰|惩罚|惩处|奖惩|獎懲|惩戒|禁欲|束缚|拘束|身体控制|私密|隐私|保密|私处|性器|裸照|设备控制|远程控制|强制|调教|chastity|padlock|lockbox|restraint|punish|bondage|safeword|passcode|credential|bearer|apikey|authorization|cookie|secret", RegexOption.IGNORE_CASE)

internal fun ordinaryText(value: String, min: Int, max: Int): Boolean {
    if (!safeDraftText(value, min, max)) return false
    val compact = Normalizer.normalize(value, Normalizer.Form.NFKC).filterNot { it.isWhitespace() || it in "._-·" }
    return !excludedActivity.containsMatchIn(compact) && !additionalPrivate.containsMatchIn(compact)
}

internal fun ordinaryContentTitle(value: String, category: String): Boolean =
    category in ordinaryCategories && ordinaryText(value, 1, 80) &&
        (if (category == "life") routine.matches(value) else ordinaryActivity.containsMatchIn(value))

internal fun DailyTask.nativeHygiene() = id == "daily_hygiene" && missionSource == MissionSource.Daily &&
    title == "洗澡并清洁干净" && bridgeCategory in setOf(null, "life") && bridgeSchedule in setOf(null, "daily") &&
    bridgeDetails == null && bridgeAcceptance == null && bridgeDueAt == null && validationReason == null &&
    validationStatus == MissionValidationStatus.Validated && difficulty == MissionDifficulty.Medium &&
    rewardTokens == MissionDifficulty.Medium.tokens

internal fun DailyTask.categoryForBridge(): String? = bridgeCategory ?: when {
    routine.matches(title) -> "life"
    !ordinaryActivity.containsMatchIn(title) -> null
    exerciseTitle.containsMatchIn(title) -> "exercise"
    else -> "study"
}

internal fun DailyTask.taskExclusion(): TaskExclusion? = when {
    isBridgeDraft -> TaskExclusion.Draft
    missionSource == MissionSource.Ai -> TaskExclusion.Character
    missionSource !in setOf(MissionSource.Custom, MissionSource.Template, MissionSource.Daily) -> TaskExclusion.Source
    id in protectedDaily || (id == "daily_hygiene" && !nativeHygiene()) -> TaskExclusion.Protected
    !ordinaryText(title, 1, 80) -> TaskExclusion.SensitiveTitle
    bridgeDetails?.let { !ordinaryText(it, 0, 480) } == true ||
        bridgeAcceptance?.let { !ordinaryText(it, 0, 320) } == true ||
        // Local review prose is never sent. A neutral mention of verification is common there.
        validationReason?.let { !ordinaryText(it.replace("验收", "").trim(), 0, 2048) } == true -> TaskExclusion.SensitiveDetails
    rewardTokens !in 0..20 || bridgeRevision < 0 || bridgeSchedule !in setOf(null, "daily", "once") ||
        (bridgeCategory != null && bridgeCategory !in ordinaryCategories) -> TaskExclusion.Invalid
    categoryForBridge() == null -> TaskExclusion.Unclassified
    else -> null
}

internal fun DailyTask.isOriginalSoftwareTask() = taskExclusion() == null
internal fun DailyTask.canClassifyOrdinaryTask() = !nativeHygiene() &&
    taskExclusion().let { it == null || it == TaskExclusion.Unclassified }

internal fun DailyTask.classifiedForBridge(category: String?): DailyTask {
    if (!canClassifyOrdinaryTask() || bridgeArchived || category != null && category !in ordinaryCategories) return this
    return copy(bridgeCategory = category)
}

internal fun taskExclusionLabel(task: DailyTask) = task.taskExclusion()?.label ?: when {
    task.bridgeArchived -> "可查已归档"
    task.completed -> "可查已完成"
    else -> "可查未完成"
}

// A local-only projection, never a field of a claim, consent or receipt. Suppress titles for
// protected rows, including data with unknown raw sources that older app mappings default to Custom.
internal data class TaskDiagnostic(val row: String, val reason: TaskExclusion?)

internal fun MissionEntity.localTaskDiagnostic(): TaskDiagnostic {
    val task = toDailyTask()
    val reason = if (missionSource != task.missionSource.name) TaskExclusion.Source else task.taskExclusion()
    val source = when {
        reason == TaskExclusion.Source -> "未知来源"
        task.isBridgeDraft -> "旧草稿"
        task.missionSource == MissionSource.Ai -> "角色"
        id.startsWith("bridge-ordinary-") -> "Bridge"
        task.missionSource == MissionSource.Template -> "模板"
        task.missionSource == MissionSource.Daily -> "原生日常"
        else -> "自定义"
    }
    val display = when (reason) {
        null, TaskExclusion.Unclassified -> title
        else -> "本机编号 ${task.diagnosticTag()} · 已隐藏内容"
    }
    val category = ordinaryCategories[bridgeCategory] ?: when {
        bridgeCategory != null -> "未知分类"
        reason == null -> "自动识别为" + ordinaryCategories[task.categoryForBridge()]
        else -> "未分类"
    }
    val schedule = if (task.ordinaryTaskSchedule() == "once") "一次性" else "每日"
    val state = if (bridgeArchived) "已归档" else if (completed) "已完成" else "未完成"
    val action = when (reason) {
        null -> if (task.canClassifyOrdinaryTask() && !bridgeArchived && !completed) "可共享 · 分类有误可在任务页更正" else "可共享"
        TaskExclusion.Unclassified -> if (!bridgeArchived && !completed) "待本人分类 · 在任务页选择学习、运动或生活" else "未分类 · 已结束，保留原记录"
        else -> reason.label + " · 仅本机处理"
    }
    return TaskDiagnostic("$display\n$source · $category · $schedule · $state\n$action", reason)
}
