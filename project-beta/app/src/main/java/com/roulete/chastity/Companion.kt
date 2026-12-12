package com.roulete.chastity

import com.roulete.chastity.bridge.isBridgeDraft
import com.roulete.chastity.bridge.legacyMissions

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

internal data class ChatLine(
    val role: String,
    val text: String,
    val at: Long = System.currentTimeMillis(),
    val imagePath: String? = null,
    val id: String = UUID.randomUUID().toString(),
    val expressionProvider: String? = null,
    val expressionModel: String? = null,
    val replyVersions: String? = null,
    val promptMessageId: String? = null,
    val contextOwner: String? = null,
)

internal class ReplyEffects {
    var scene: ScenePrompt? = null
}

private const val PerMessageMinutes = 360
private const val DailyMinutes = 1440
private const val MinimumRemainingMinutes = 60
private const val EmergencyPenaltyTokens = 20
private const val EmergencyExtraMinutes = 24 * 60
internal const val EmergencyCooldownMillis = 3L * 24 * 60 * 60 * 1000
internal const val VaultViewMillis = 10L * 60 * 1000

internal fun AppState.emergencyAvailable(now: Long = System.currentTimeMillis()): Boolean {
    val locked = proofCheck != null || lockedUntilMillis > now
    if (!locked || lastEmergencyAt <= 0L) return locked
    if (now < lastEmergencyAt) return false
    return now >= lastEmergencyAt + EmergencyCooldownMillis
}

internal fun AppState.emergencyUnlock(now: Long = System.currentTimeMillis()): AppState? {
    if (!emergencyAvailable(now)) return null
    val line = ChatLine(
        role = "event",
        text = "你使用了紧急解锁。这次锁定已经结束，扣了 $EmergencyPenaltyTokens Beta 点。下一次开始锁定时，会在你选的时长上再加 24 小时。",
        at = now,
    )
    return copy(
        lockedUntilMillis = now,
        lockedSinceMillis = now,
        proofCheck = null,
        betaTokens = betaTokens - EmergencyPenaltyTokens,
        pendingExtensionMinutes = pendingExtensionMinutes + EmergencyExtraMinutes,
        lastEmergencyAt = now,
        messages = (messages + line).takeLast(ChatHistoryWindow),
        history = listOf(
            HistoryEntry(
                title = "紧急解锁",
                detail = "锁定结束，扣 $EmergencyPenaltyTokens Beta 点。下一次锁定额外加 24 小时。",
                minutesDelta = 0,
                kind = "emergency",
            ),
        ) + history,
    )
}

internal fun AppState.beginLock(hours: Int, now: Long = System.currentTimeMillis()): AppState {
    val chosen = hours.coerceIn(1, 24 * 14)
    val extra = pendingExtensionMinutes.coerceAtLeast(0)
    val totalMinutes = chosen * 60 + extra
    val detail = if (extra > 0) {
        "选择 $chosen 小时，另加紧急解锁留下的 ${extra / 60} 小时。"
    } else {
        "选择 $chosen 小时。"
    }
    return copy(
        lockedUntilMillis = now + totalMinutes * 60_000L,
        lockedSinceMillis = now,
        pendingExtensionMinutes = 0,
        proofCheck = null,
        history = listOf(
            HistoryEntry(
                title = "开始锁定",
                detail = detail,
                minutesDelta = totalMinutes,
                kind = "lock",
            ),
        ) + history,
    )
}

internal fun AppState.acceptReply(
    context: Context,
    userText: String,
    reply: CompanionReply,
    now: Long = System.currentTimeMillis(),
    effects: ReplyEffects = ReplyEffects(),
    expressionProvider: String? = null,
    expressionModel: String? = null,
): AppState {
    val spoken = reply.speech.ifBlank { "……" }
    val assistantLine = ChatLine(
        "assistant", spoken, now, expressionProvider = expressionProvider, expressionModel = expressionModel,
    )
    val withTalk = copy(
        messages = (messages + ChatLine("user", userText.trim(), now) + assistantLine).takeLast(ChatHistoryWindow),
    )
    return withTalk.applyActions(context, reply.actions, now, effects)
}

private fun AppState.applyActions(context: Context, actions: JSONArray, now: Long, effects: ReplyEffects): AppState {
    var next = this
    val notes = mutableListOf<String>()
    fun libraryItems(json: String): JSONArray =
        runCatching { JSONObject(json).optJSONArray("items") }.getOrNull() ?: JSONArray()

    val rewardItems by lazy { libraryItems(RurikoStore.body(context, "config:reward")) }
    val punishmentLibrary by lazy { RurikoStore.body(context, "config:punishment") }
    val punishmentItems by lazy { libraryItems(punishmentLibrary) }

    fun enabledItem(items: JSONArray, id: String): JSONObject? {
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            if (item.optString("id") == id && item.optBoolean("enabled")) return item
        }
        return null
    }

    var pointNote: String? = null
    fun changePoints(delta: Int, reason: String) {
        if (pointNote != null || delta == 0 || reason.isBlank()) return
        val library = if (delta > 0) rewardItems else punishmentItems
        if (enabledItem(library, "points") == null) {
            pointNote = if (delta > 0) "积分奖励未启用。" else "聊天扣分未启用。"
            return
        }
        val updated = next.applyChatPoints(delta, reason, now)
        if (updated === next) {
            pointNote = if (next.chatPointsRemaining(now) == 0) "今天的聊天奖扣分额度已用完。"
            else "当前余额无法执行这笔积分调整。"
            return
        }
        next = updated
        pointNote = "${next.history.first().detail} 今日还可变动 ${next.chatPointsRemaining(now)} 点。"
    }

    for (index in 0 until actions.length()) {
        val action = actions.optJSONObject(index) ?: continue
        when (action.optString("type")) {
            "assign_task" -> {
                val title = action.optString("title").trim().take(80)
                if (title.isBlank()) continue
                val difficulty = parseDifficulty(action.optString("difficulty"))
                val task = DailyTask(
                    id = UUID.randomUUID().toString(),
                    title = title,
                    rewardTokens = difficulty.tokens,
                    validationStatus = MissionValidationStatus.Validated,
                    difficulty = difficulty,
                    validationReason = "琉璃子布置的任务。",
                    missionSource = MissionSource.Ai,
                )
                next = next.copy(tasks = next.tasks + task)
                notes += "她布置了任务：$title"
            }
            "cancel_task" -> {
                val id = action.optString("id")
                val task = next.tasks.firstOrNull { it.id == id && !it.isBridgeDraft } ?: continue
                next = next.copy(tasks = next.tasks.filterNot { it.id == id })
                notes += "她取消了任务：${task.title}"
            }
            "adjust_minutes" -> {
                if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME) continue
                val requested = action.optInt("minutes", 0)
                val applied = next.clampMinutes(requested, now)
                if (applied == 0) {
                    notes += "这次加减时间没有执行。"
                    continue
                }
                val reason = action.optString("reason").trim().ifBlank { "按聊天里的判断" }
                val day = todayKey()
                val used = (if (next.timeBudgetDay == day) next.timeBudgetUsed else 0) + kotlin.math.abs(applied)
                next = next.adjustTime(applied, "聊天", reason).copy(
                    timeBudgetDay = day,
                    timeBudgetUsed = used,
                )
                notes += "锁定时间${if (applied > 0) "增加" else "减少"}了 ${kotlin.math.abs(applied)} 分钟。"
            }
            "adjust_points" -> {
                val delta = (action.opt("delta") as? Number)?.toString()?.toIntOrNull() ?: continue
                val reason = action.opt("reason") as? String ?: continue
                changePoints(delta, reason)
            }
            "grant_view" -> {
                next = next.copy(vaultGrantUntil = now + VaultViewMillis)
                notes += "她允许你看一张收藏，十分钟内有效，看过一次就收回。"
            }
            "remember" -> {
                if (action.optString("scope") == "relationship") {
                    RurikoStore.rememberRelationship(context, action.optString("text"))
                    notes += "她记下了一件和你们有关的事。"
                }
            }
            "upsert_rule" -> {
                val name = action.optString("name").trim()
                if (!RurikoLogic.ruleAllowed(name, action.optString("applies"))) {
                    notes += "这条规矩碰到了基本生活需要，没有记下。"
                } else if (name.isNotBlank()) {
                    RurikoStore.upsertRule(context, action)
                    notes += "规矩已记下：$name"
                }
            }
            "revoke_rule" -> {
                val name = action.optString("name").trim()
                if (name.isNotBlank()) {
                    RurikoStore.revokeRule(context, name)
                    notes += "规矩已撤销：$name"
                }
            }
            "assign_punishment" -> {
                val items = action.optJSONArray("items") ?: JSONArray()
                val choices = buildList {
                    for (itemIndex in 0 until items.length()) {
                        val item = items.optJSONObject(itemIndex) ?: continue
                        val id = item.optString("id")
                        if (id.isNotBlank()) add(PunishmentChoice(id, item.optInt("amount", 0)))
                    }
                }
                val used = RurikoStore.physicalUsedToday(context, now)
                val verdict = RurikoLogic.validatePunishment(
                    punishmentLibrary,
                    choices,
                    used.first,
                    used.second,
                )
                val otherPunishments = verdict.assigned.filter { it.id != "points" }
                if (otherPunishments.isNotEmpty()) RurikoStore.addPunishments(context, otherPunishments)
                val points = verdict.assigned.firstOrNull { it.id == "points" }
                if (otherPunishments.isNotEmpty() || points == null) notes += verdict.note
                if (points != null) {
                    changePoints(-points.amount, action.optString("reason").ifBlank { "本轮的违规表现" })
                }
            }
            "grant_reward" -> {
                val id = action.optString("id")
                val reward = enabledItem(rewardItems, id)
                if (reward == null) {
                    notes += "这个奖励没有启用，没有发放。"
                } else if (id == "points") {
                    changePoints(ChatPointsPerReply, action.optString("reason").ifBlank { "本轮表现值得奖励" })
                } else if (id == "image") {
                    notes += "图片奖励要等她给出画面，并且你确认之后才会画。"
                } else {
                    notes += "奖励已记下：${reward.optString("name")}"
                }
            }
            "generate_character_image" -> {
                val scene = RurikoLogic.parseScene(action)
                if (scene == null) notes += "生图参数没有通过，没有画。"
                else {
                    effects.scene = scene
                    notes += "她想画一张图。确认后才会使用 NovelAI 额度。"
                }
            }
        }
    }
    val feedback = (notes + listOfNotNull(pointNote)).joinToString(" ")
    if (feedback.isEmpty()) return next
    val line = ChatLine("event", feedback, now)
    val history = if (notes.isEmpty()) next.history else listOf(
        HistoryEntry(
            title = "琉璃子的决定",
            detail = notes.joinToString(" "),
            minutesDelta = 0,
            kind = "chat",
        ),
    ) + next.history
    return next.copy(
        messages = (next.messages + line).takeLast(ChatHistoryWindow),
        history = history,
    )
}

private fun AppState.clampMinutes(requested: Int, now: Long): Int {
    if (requested == 0) return 0
    var minutes = requested.coerceIn(-PerMessageMinutes, PerMessageMinutes)
    val day = todayKey()
    val used = if (timeBudgetDay == day) timeBudgetUsed else 0
    val room = (DailyMinutes - used).coerceAtLeast(0)
    minutes = minutes.coerceIn(-room, room)
    if (minutes >= 0) return minutes
    val remaining = (max(0L, lockedUntilMillis - now) / 60_000L).toInt()
    val maxCut = (remaining - MinimumRemainingMinutes).coerceAtLeast(0)
    return max(minutes, -maxCut)
}

private fun parseDifficulty(value: String): MissionDifficulty = when (value.lowercase()) {
    "easy", "简单" -> MissionDifficulty.Easy
    "hard", "困难" -> MissionDifficulty.Hard
    "hardcore", "硬核" -> MissionDifficulty.Hardcore
    else -> MissionDifficulty.Medium
}

internal data class CompanionReply(
    val speech: String,
    val actions: JSONArray,
    val memorySummary: String?,
    val memorySuggestions: JSONArray?,
)

internal fun decodeCompanionReply(raw: String): CompanionReply {
    val fenced = Regex("```(?:json)?\\s*(\\{.*?\\})\\s*```", RegexOption.DOT_MATCHES_ALL).findAll(raw).lastOrNull()
    val bare = if (fenced == null) Regex("""\{\s*"(?:actions|memory_summary|memory_suggestions)"\s*:""").find(raw) else null
    val payload = fenced?.groupValues?.getOrNull(1) ?: bare?.let { raw.substring(it.range.first).trim() }
    val root = payload?.let { runCatching { JSONObject(it) }.getOrNull() }
    val speech = when {
        fenced != null -> raw.removeRange(fenced.range)
        bare != null && root != null -> raw.substring(0, bare.range.first)
        else -> raw.substringBefore("```")
    }.trim()
    return CompanionReply(
        speech,
        root?.optJSONArray("actions") ?: JSONArray(),
        root?.opt("memory_summary") as? String,
        root?.optJSONArray("memory_suggestions"),
    )
}

internal fun chatPrompt(
    context: Context,
    state: AppState,
    userText: String,
    memory: ChatMemoryContext,
    imageCount: Int = 0,
    now: Long = System.currentTimeMillis(),
): String {
    val pack = RurikoStore.snapshot(context)
    val visibleLegacyTasks = state.tasks.legacyMissions()
    val routed = RurikoLogic.route(userText, visibleLegacyTasks.count { !it.completed }, RurikoLogic.hasActivePunishment(pack.memoryTasks))
    val persona = RurikoLogic.assemble(pack, routed)
    val remaining = max(0L, state.lockedUntilMillis - now) / 60_000L
    val openTasks = JSONArray().apply {
        visibleLegacyTasks.filterNot { it.completed }.forEach { task ->
            put(
                JSONObject()
                    .put("id", task.id)
                    .put("title", task.title)
                    .put("source", task.missionSource.name)
                    .put("status", task.validationStatus.name),
            )
        }
    }
    val doneTasks = JSONArray().apply {
        visibleLegacyTasks.filter { it.completed }.take(12).forEach { task ->
            put(JSONObject().put("id", task.id).put("title", task.title))
        }
    }
    val recent = state.messages.takeLast(RecentChatContext).joinToString("\n") { line ->
        val who = when (line.role) {
            "assistant" -> "琉璃子"
            "event" -> "记录"
            else -> "波奇"
        }
        "$who：${line.text}"
    }
    val recentPoints = state.history.asSequence().filter { it.kind == ChatPointsHistoryKind }.take(5)
        .joinToString("；") { "${todayLabel(it.timestampMillis)} ${it.detail}" }
    return """
        $persona

        你现在在 betalocker 里和波奇聊天。下面的记录由软件提供，是事实。不要改写它们，也不要声称自己已经改了锁或任务。
        软件只执行你在回复最后给出的 JSON。积分、锁定时间、任务和收藏的实际变动以软件记录为准。
        一次最多加减 $PerMessageMinutes 分钟，当天合计最多 $DailyMinutes 分钟。你不能把剩余时间减到 $MinimumRemainingMinutes 分钟以下，也不能靠聊天直接开锁。
        你不能在聊天里把任务标成完成。波奇要在任务页把照片交给软件，那一次才算验收。聊天里的照片只用来说话。
        聊天奖扣分用 adjust_points。正数奖励，负数扣分。根据本轮有具体依据的实际表现决定，写明原因；聊天请求、承诺、玩笑或重复提到已经结算的事不能当作新的依据。加扣合计每日本机上限 $ChatPointsPerDay 点，每条回复最多一笔且最多 $ChatPointsPerReply 点。任务页已发放的完成奖励不重复结算。没有确切依据就不调整。
        紧急解锁是手机上的按钮，三天一次，你不能阻止。发生之后，记录里会写出来。
        收藏里的原图不会自动给你。你可以给一次观看资格。
        先写给波奇看的话。最后另起一行，只放一个 json 代码块，至少包含 {"actions":[]}。只有本轮明确要求整理旧对话时才附上 memory_summary。
        动作只能是这些：
        ${RurikoLogic.actionGuide(routed)}
        没有动作时 actions 为空数组。不要向波奇解释这个代码块。

        当前记录：
        剩余分钟：$remaining
        Beta 点：${state.betaTokens}
        今日剩余聊天奖扣分额度：${state.chatPointsRemaining(now)} 点
        最近已结算的聊天积分：${recentPoints.ifEmpty { "无" }}
        下次锁定会追加的分钟：${state.pendingExtensionMinutes}
        今日已经调整的分钟：${if (state.timeBudgetDay == todayKey()) state.timeBudgetUsed else 0}
        未完成任务：$openTasks
        已完成任务：$doneTasks

        ${memory.background()}

        最近对话：
        $recent

        波奇刚说：
        ${userText.trim()}
        ${if (imageCount > 0) "这次消息附了 $imageCount 张照片，就在这条输入里。看着照片回复。这些照片不会把任务勾成完成。" else "这次没有附照片。"}
    """.trimIndent()
}

internal data class DatedShot(
    val bitmap: Bitmap,
    val takenAtMillis: Long?,
    val camera: Boolean,
)

internal fun todayLabel(now: Long = System.currentTimeMillis()): String {
    val date = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    return "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
}

internal fun loadDatedShot(context: Context, uri: android.net.Uri): DatedShot? {
    val takenAt = context.contentResolver.openInputStream(uri)?.use { stream -> exifTakenAt(stream) }
    val bitmap = context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
        ?: return null
    return DatedShot(bitmap, takenAt, camera = false)
}

internal fun freshnessError(shot: DatedShot, now: Long = System.currentTimeMillis()): String? {
    if (shot.camera) return null
    val taken = shot.takenAtMillis ?: return "这张相册照片没有拍摄时间。请现在拍，或换一张今天拍的。"
    val zone = java.time.ZoneId.systemDefault()
    val takenDay = java.time.Instant.ofEpochMilli(taken).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return if (takenDay == today) null else "这张照片的拍摄时间不是今天。请拍一张现在的。"
}

private fun exifTakenAt(stream: java.io.InputStream): Long? {
    val exif = android.media.ExifInterface(stream)
    val raw = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
        ?: exif.getAttribute(android.media.ExifInterface.TAG_DATETIME)
        ?: return null
    val text = raw.trim().take(19)
    val parsed = runCatching {
        java.time.LocalDateTime.parse(text, java.time.format.DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss"))
    }.getOrNull() ?: return null
    return parsed.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
}

internal fun taskProofPrompt(task: DailyTask, count: Int, today: String): String = """
    你是琉璃子，正在验收这个任务的照片。一共 $count 张，合在一起看。
    任务：${task.title}
    今天是 $today。
    照片要同时满足两件：能看出任务已经做了（笔记、单词、练习纸、现场都可以），并且至少一张里能看见今天的日期。日期可以写在纸上，也可以出现在屏幕、日历或时钟上。
    不要要求某一组随机数字。
    日期不是今天、看不清日期、或看不出任务已经做完时，verdict 是 FAILED。
    reason 用简体中文写一两句，像琉璃子在聊天里说话，不要写成审查报告。
    只返回 JSON：{"task_done":true,"date_visible":true,"confidence":0.0,"verdict":"PASSED","reason":""}
""".trimIndent()

internal fun lockStartPrompt(subject: ProofSubject, today: String): String {
    val need = if (subject == ProofSubject.CAGE) {
        "必须看见已经戴好并锁上的装置。"
    } else {
        "必须看见关好的锁盒，而且钥匙在盒子里面。"
    }
    return """
        你在确认现在能不能开始锁定倒计时。今天是 $today。
        $need
        ${subject.instruction}
        这是一张刚拍或今天拍的照片。看的是锁现在的状态，不要因为画面里没有额外数字就拒绝。
        看不清，或锁没有处于要求的状态时，verdict 是 FAILED。
        reason 用简体中文写一两句。
        只返回 JSON：{"subject_ok":true,"confidence":0.0,"verdict":"PASSED","reason":""}
    """.trimIndent()
}

internal object AiChannel {
    fun complete(context: Context, state: AppState, prompt: String, images: List<Bitmap> = emptyList()): String {
        if (images.isEmpty()) {
            return when (state.aiProvider) {
                "grok" -> GrokSubscription.completeText(context, prompt, state.grokModel)
                "chatgpt" -> ChatGptSubscription.completeText(context, prompt, state.chatGptModel, state.chatGptEffort)
                else -> geminiText(state.geminiApiKey, prompt)
            }
        }
        return when (state.aiProvider) {
            "grok" -> GrokSubscription.completeImages(context, prompt, images, state.grokModel)
            "chatgpt" -> ChatGptSubscription.completeImages(context, prompt, images, state.chatGptModel, state.chatGptEffort)
            else -> geminiImages(state.geminiApiKey, prompt, images)
        }
    }

    fun verifyTask(context: Context, state: AppState, task: DailyTask, shots: List<DatedShot>): ProofVerdict {
        val prompt = taskProofPrompt(task, shots.size, todayLabel())
        return parseTaskVerdict(complete(context, state, prompt, shots.map { it.bitmap }), requireDate = true)
    }

    fun verifyLockStart(context: Context, state: AppState, bitmap: Bitmap): ProofVerdict {
        val prompt = lockStartPrompt(ProofSubject.fromStorage(state.proofSubject), todayLabel())
        return parseTaskVerdict(complete(context, state, prompt, listOf(bitmap)), requireDate = false)
    }
}

private fun parseTaskVerdict(text: String, requireDate: Boolean): ProofVerdict {
    val cleaned = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    val start = cleaned.indexOf('{')
    val end = cleaned.lastIndexOf('}')
    val json = if (start >= 0 && end > start) JSONObject(cleaned.substring(start, end + 1)) else JSONObject(cleaned)
    val verdict = json.optString("verdict", "FAILED").uppercase()
    val passedVerdict = verdict == "PASSED" || verdict == "PASS"
    val subjectOk = if (json.has("subject_ok")) json.optBoolean("subject_ok") else true
    val taskDone = if (json.has("task_done")) json.optBoolean("task_done") else subjectOk
    val dateOk = when {
        json.has("date_visible") -> json.optBoolean("date_visible")
        requireDate -> false
        else -> true
    }
    val passed = passedVerdict && taskDone && subjectOk && dateOk
    return ProofVerdict(
        passed = passed,
        confidence = json.optDouble("confidence", 0.0).coerceIn(0.0, 1.0),
        reason = json.optString("reason", "没有看清。"),
    )
}

private fun geminiText(apiKey: String, prompt: String): String {
    val request = JSONObject()
        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
    return geminiReply(geminiCall(apiKey, request))
}

private fun geminiImages(apiKey: String, prompt: String, bitmaps: List<Bitmap>): String {
    val parts = JSONArray().put(JSONObject().put("text", prompt))
    bitmaps.forEach { bitmap ->
        parts.put(
            JSONObject().put(
                "inline_data",
                JSONObject().put("mime_type", "image/jpeg").put("data", bitmap.scaledForUpload().toJpegBase64()),
            ),
        )
    }
    val request = JSONObject().put(
        "contents",
        JSONArray().put(JSONObject().put("role", "user").put("parts", parts)),
    )
    return geminiReply(geminiCall(apiKey, request))
}

private fun geminiCall(apiKey: String, request: JSONObject): String {
    var last: Exception? = null
    for (model in DORO_FALLBACK_MODELS) {
        try {
            return callGemini(apiKey, model, request)
        } catch (error: Exception) {
            last = error
        }
    }
    throw last ?: IllegalStateException("Gemini 没有可用模型")
}

private fun geminiReply(raw: String): String =
    JSONObject(raw)
        .getJSONArray("candidates")
        .getJSONObject(0)
        .getJSONObject("content")
        .getJSONArray("parts")
        .getJSONObject(0)
        .getString("text")

internal fun chatLinesFrom(array: JSONArray?): List<ChatLine> {
    if (array == null) return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val text = item.optString("text")
            val imagePath = item.optString("imagePath").ifBlank { null }
            if (text.isBlank() && imagePath == null) continue
            add(ChatLine(item.optString("role", "user"), text, item.optLong("at", System.currentTimeMillis()), imagePath))
        }
    }
}

private fun todayKey(): String =
    java.time.LocalDate.now(java.time.ZoneId.systemDefault()).toString()
