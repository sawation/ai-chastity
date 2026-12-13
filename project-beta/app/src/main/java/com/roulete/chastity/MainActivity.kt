package com.roulete.chastity

import com.roulete.chastity.bridge.BridgeSimulatorDialog
import com.roulete.chastity.bridge.AndroidBridgeBusiness
import com.roulete.chastity.bridge.BridgeDisplay
import com.roulete.chastity.bridge.publishBusiness
import com.roulete.chastity.bridge.canClassifyOrdinaryTask
import com.roulete.chastity.bridge.ordinaryActivity
import com.roulete.chastity.bridge.ordinaryCategories
import com.roulete.chastity.bridge.classifiedForBridge
import com.roulete.chastity.bridge.categoryForBridge
import com.roulete.chastity.bridge.taskExclusion
import com.roulete.chastity.bridge.diagnosticTag
import com.roulete.chastity.bridge.BridgeDraftRequest
import com.roulete.chastity.bridge.BridgeDraftResult
import com.roulete.chastity.bridge.BridgeDraftStatus
import com.roulete.chastity.bridge.BridgeSoftwareRuntime
import com.roulete.chastity.bridge.BridgeSoftwareStatus
import com.roulete.chastity.bridge.BridgeSoftwareSettlementWriter
import com.roulete.chastity.bridge.BridgeSoftwarePointsWriter
import com.roulete.chastity.bridge.BridgeSoftwareTimerWriter
import com.roulete.chastity.bridge.BridgeTimerLimitStore
import com.roulete.chastity.bridge.BridgeTimerLimits
import com.roulete.chastity.bridge.BridgeSoftwareTaskWriter
import com.roulete.chastity.bridge.BridgeSoftwareStateReader
import com.roulete.chastity.bridge.LocalSoftwareTimerAction
import androidx.compose.material.icons.filled.Schedule
import com.roulete.chastity.bridge.RoomBridgeSoftwareSettlementRows
import com.roulete.chastity.bridge.BridgeTaskDraftWriter
import com.roulete.chastity.bridge.RoomBridgeDraftRows
import com.roulete.chastity.bridge.isBridgeDraft
import com.roulete.chastity.bridge.legacyMissions
import androidx.annotation.DrawableRes
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyRow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

internal val DORO_FALLBACK_MODELS = listOf(
    "gemini-3.6-flash",
    "gemini-3.5-flash",
    "gemini-3.5-flash-lite",
    "gemini-3.1-flash",
    "gemini-3.1-flash-lite",
)

private fun isRetryableHttpError(responseCode: Int, body: String): Boolean {
    if (responseCode in 500..599) return true
    if (responseCode != 429) return false
    return true
}

private class GeminiHttpException(
    val responseCode: Int,
    val responseBody: String,
) : java.io.IOException("HTTP $responseCode: $responseBody")

internal fun callGemini(apiKey: String, model: String, requestBody: JSONObject): String {
    val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
    val connection = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 20_000
        readTimeout = 45_000
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
    }
    return try {
        connection.outputStream.use { it.write(requestBody.toString().toByteArray(Charsets.UTF_8)) }
        val responseCode = connection.responseCode
        if (responseCode in 200..299) {
            connection.inputStream.bufferedReader().use { it.readText() }
        } else {
            val error = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            throw GeminiHttpException(responseCode, error)
        }
    } finally {
        connection.disconnect()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RouleteApp()
        }
    }
}

internal data class DailyTask(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val rewardTokens: Int = 0,
    val completed: Boolean = false,
    val rewardClaimedDay: String? = null,
    val validationStatus: MissionValidationStatus = MissionValidationStatus.Draft,
    val difficulty: MissionDifficulty? = null,
    val validationReason: String? = null,
    val missionSource: MissionSource = MissionSource.Custom,
    val bridgeCategory: String? = null,
    val bridgeDetails: String? = null,
    val bridgeAcceptance: String? = null,
    val bridgeSchedule: String? = null,
    val bridgeDueAt: String? = null,
    val bridgeRevision: Int = 0,
    val bridgeArchived: Boolean = false,
)

internal data class HistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val detail: String,
    val minutesDelta: Int,
    val kind: String,
    val rarity: String? = null,
    val timestampMillis: Long = System.currentTimeMillis(),
    val pointsDelta: Int = 0,
)

internal data class ProofCheck(
    val code: String,
    val frozenRemainingMillis: Long,
    val startedAtMillis: Long = System.currentTimeMillis(),
    val attempts: Int = 0,
    val lastMessage: String? = null,
)

internal data class ProofVerdict(
    val passed: Boolean,
    val confidence: Double,
    val reason: String,
)

internal data class ProofLog(
    val id: String = UUID.randomUUID().toString(),
    val code: String,
    val passed: Boolean,
    val confidence: Double,
    val reason: String,
    val penaltyMinutes: Int = 0,
    val timestampMillis: Long = System.currentTimeMillis(),
)

internal enum class MissionValidationStatus {
    Draft,
    Validated,
    Rejected,
    Failed,
}

internal enum class MissionSource {
    Template,
    Custom,
    Daily,
    Ai,
}

internal val DAILY_AUTO_MISSIONS: List<DailyTask> = listOf(
    DailyTask(
        id = "daily_health_check",
        title = "检查锁具和身体有没有不适",
        validationStatus = MissionValidationStatus.Validated,
        difficulty = MissionDifficulty.Easy,
        rewardTokens = MissionDifficulty.Easy.tokens,
        missionSource = MissionSource.Daily,
    ),
    DailyTask(
        id = "daily_lock_secure",
        title = "确认锁还锁着，钥匙不在身边",
        validationStatus = MissionValidationStatus.Validated,
        difficulty = MissionDifficulty.Easy,
        rewardTokens = MissionDifficulty.Easy.tokens,
        missionSource = MissionSource.Daily,
    ),
    DailyTask(
        id = "daily_hygiene",
        title = "洗澡并清洁干净",
        validationStatus = MissionValidationStatus.Validated,
        difficulty = MissionDifficulty.Medium,
        rewardTokens = MissionDifficulty.Medium.tokens,
        missionSource = MissionSource.Daily,
    ),
    DailyTask(
        id = "daily_reflection",
        title = "看着锁好的装置，安静五分钟",
        validationStatus = MissionValidationStatus.Validated,
        difficulty = MissionDifficulty.Medium,
        rewardTokens = MissionDifficulty.Medium.tokens,
        missionSource = MissionSource.Daily,
    ),
)

internal enum class MissionDifficulty(val label: String, val tokens: Int) {
    Easy("简单", 5),
    Medium("中等", 7),
    Hard("困难", 10),
    Hardcore("硬核", 20),
}

private data class MissionValidationResult(
    val id: String,
    val valid: Boolean,
    val difficulty: MissionDifficulty?,
    val reason: String,
)

internal data class AppState(
    val tasks: List<DailyTask> = emptyList(),
    val lockedUntilMillis: Long = System.currentTimeMillis(),
    val lockedSinceMillis: Long = System.currentTimeMillis(),
    val betaTokens: Int = 0,
    val history: List<HistoryEntry> = emptyList(),
    val discreetMode: Boolean = false,
    val lastResetDay: String = todayKey(),
    val onboardingComplete: Boolean = false,
    val tutorialComplete: Boolean = false,
    val strictMode: Boolean = false,
    val geminiApiKey: String = "",
    val aiProvider: String = "grok",
    val proofSubject: String = ProofSubject.LOCKBOX.storage,
    val grokLinked: Boolean = false,
    val proofChecksEnabled: Boolean = false,
    val proofCheck: ProofCheck? = null,
    val proofChancePercentPerHour: Int = 8,
    val proofQuietStartHour: Int = 0,
    val proofQuietEndHour: Int = 0,
    val proofFailurePenaltyMinutes: Int = 0,
    val proofHistory: List<ProofLog> = emptyList(),
    val selectedCase: CaseType = CaseType.Denial,
    val grokModel: String = "grok-4.7",
    val chatGptLinked: Boolean = false,
    val chatGptModel: String = "",
    val chatGptEffort: String = "",
    val chatGptConfirmed: Boolean = false,
    val messages: List<ChatLine> = emptyList(),
    val lastEmergencyAt: Long = 0L,
    val pendingExtensionMinutes: Int = 0,
    val timeBudgetDay: String = "",
    val timeBudgetUsed: Int = 0,
    val chatPointsBudgetDay: String = "",
    val chatPointsBudgetUsed: Int = 0,
    val vaultGrantUntil: Long = 0L,
    val bridgeSettlementEpoch: Long = 0L,
    val bridgeTimerRevision: Long = 0L,
    val bridgeTimerOwned: Boolean = false,
    val bridgeTimerAdjustmentSeconds: Int = 0,
    val bridgeTimerStartedAtMillis: Long? = null,
)

internal fun AppState.canAskAi(): Boolean = when (aiProvider) {
    "grok" -> grokLinked
    "chatgpt" -> chatGptLinked && chatGptModel.isNotBlank() && chatGptConfirmed
    else -> geminiApiKey.isNotBlank()
}

private fun AppState.aiMissingMessage(): String = when (aiProvider) {
    "grok" -> "先在设置里登录 Grok 订阅。"
    "chatgpt" -> "先在设置里登录 ChatGPT，选择模型，并确认使用订阅额度。"
    else -> "先在设置里填写 Gemini 密钥。"
}

private enum class Rarity {
    MilSpec,
    Restricted,
    Classified,
    Covert,
    Gold,
}

internal enum class CaseType(val title: String, val subtitle: String) {
    Pity("怜悯盒", "概率偏软。"),
    Denial("拒绝盒", "默认的那一档。"),
    Extinction("终结盒", "留给糟糕的决定。"),
}

private enum class GamblingMachine(val title: String, val subtitle: String) {
    Case("抽盒", "经典转盘。"),
    Roulette("轮盘", "选数字和颜色。"),
    Tower("锁塔", "往上爬，收手，或者塌掉。"),
    Drop("落锁", "球掉进时间格子。"),
}

private enum class DropRisk(val title: String) {
    Low("低"),
    Mid("中"),
    High("高"),
}

private enum class RouletteBetColor(val label: String) {
    Red("红"),
    Black("黑"),
    Green("绿"),
}

private data class GamblingResult(
    val title: String,
    val detail: String,
    val minutesDelta: Int,
    val machine: String,
)

private const val CaseCostTokens = 3
private const val RouletteCostTokens = 5
private const val TowerCostTokens = 6
private const val DropCostTokens = 5

private data class Prize(
    val label: String,
    val description: String,
    val minutesDelta: Int,
    val rarity: Rarity,
    val weight: Int,
)

private enum class Screen(val label: String, val icon: ImageVector) {
    Dashboard("首页", Icons.Filled.Home),
    Tasks("任务", Icons.Filled.TaskAlt),
    Chat("聊天", Icons.Filled.Email),
    Gacha("抽盒", Icons.Filled.Casino),
    History("记录", Icons.Filled.History),
    Shop("商店", Icons.Filled.ShoppingBag),
    Vault("收藏", Icons.Filled.Star),
    Settings("设置", Icons.Filled.Settings),
}

private val PrimaryScreens = listOf(Screen.Dashboard, Screen.Tasks, Screen.Chat, Screen.Gacha)
private val DrawerScreens = listOf(Screen.History, Screen.Shop, Screen.Vault, Screen.Settings)

private enum class TutorialTarget {
    Countdown,
    MissionActions,
    GamblingChoices,
    Menu,
    GeminiSetup,
}

private data class TutorialPage(
    val title: String,
    val body: String,
    val screen: Screen,
    val target: TutorialTarget,
    val actionLabel: String? = null,
    val actionUrl: String? = null,
)

private val tutorialPages = listOf(
    TutorialPage(
        title = "锁定倒计时",
        body = "这是正在走的锁定倒计时。时间记的是结束时刻，关掉软件也不会停。",
        screen = Screen.Dashboard,
        target = TutorialTarget.Countdown,
    ),
    TutorialPage(
        title = "今天的任务",
        body = "在这里添加任务，再点校验。只有新的或改过的任务会交给当前的 AI。通过之后，完成才发 Beta 点。",
        screen = Screen.Tasks,
        target = TutorialTarget.MissionActions,
    ),
    TutorialPage(
        title = "花掉 Beta 点",
        body = "从这里选一个玩法。每次都花点数，结果可能增加或减少锁定时间。",
        screen = Screen.Gacha,
        target = TutorialTarget.GamblingChoices,
    ),
    TutorialPage(
        title = "其他功能在菜单里",
        body = "打开菜单可以看记录、商店、收藏和设置，也可以重看这次引导。",
        screen = Screen.Dashboard,
        target = TutorialTarget.Menu,
    ),
    TutorialPage(
        title = "连接 Gemini",
        body = "把 Gemini 密钥贴在这里。它只存在这部手机上，用来校验任务和看证明照片。",
        screen = Screen.Settings,
        target = TutorialTarget.GeminiSetup,
        actionLabel = "打开 Google AI Studio",
        actionUrl = "https://aistudio.google.com/apikey",
    ),
)

private fun Modifier.tutorialTarget(
    target: TutorialTarget,
    onBounds: (TutorialTarget, Rect) -> Unit,
): Modifier = onGloballyPositioned { coordinates ->
    onBounds(target, coordinates.boundsInRoot())
}

private val prizeTables = mapOf(
    CaseType.Pity to listOf(
        Prize("小小警告", "加 30 分钟。先给一个轻的提醒。", 30, Rarity.MilSpec, 1350),
        Prize("可爱的小拖延", "加 1 小时。这点运气也不算什么。", 1.hoursMinutes, Rarity.MilSpec, 1250),
        Prize("还得靠辅助", "加 2 小时。锁还是得接着戴。", 2.hoursMinutes, Rarity.MilSpec, 1050),
        Prize("别高兴太早", "减 30 分钟。拿着这点碎屑就好。", -30, Rarity.MilSpec, 850),
        Prize("安慰奖", "减 1 小时。只是输得整齐一点。", -1.hoursMinutes, Rarity.MilSpec, 560),
        Prize("软拒绝", "加 4 小时。盼着出去也出不去。", 4.hoursMinutes, Rarity.Restricted, 520),
        Prize("乖孩子的拖延", "加 6 小时。这个称呼你还没挣到。", 6.hoursMinutes, Rarity.Restricted, 390),
        Prize("绳子松了一点", "减 3 小时。绳子动了，你没有。", -3.hoursMinutes, Rarity.Restricted, 220),
        Prize("一天的提醒", "加 1 天。让日历再记你一笔。", 1.daysMinutes, Rarity.Classified, 120),
        Prize("别谢我", "减 6 小时。收下就行，不必感激。", -6.hoursMinutes, Rarity.Classified, 85),
        Prize("可怜的券", "减 1 天。券花掉，人还在锁里。", -1.daysMinutes, Rarity.Covert, 20),
        Prize("幻想里的重置", "减 2 天。可以想，锁还关着。", -2.daysMinutes, Rarity.Gold, 3),
    ),
    CaseType.Denial to listOf(
        Prize("还是那么小", "加 2 小时。试了一次，结果还是那样。", 2.hoursMinutes, Rarity.MilSpec, 1300),
        Prize("又被拒绝", "加 4 小时。一盼，时间就加上了。", 4.hoursMinutes, Rarity.MilSpec, 1300),
        Prize("手放开", "加 6 小时。手离开，烦躁可以留下。", 6.hoursMinutes, Rarity.MilSpec, 1200),
        Prize("没有释放的一天", "加 1 天。把幻想收回去。", 1.daysMinutes, Rarity.MilSpec, 1050),
        Prize("手上的作业", "额外 100 次边缘。继续失败。", 0, Rarity.MilSpec, 950),
        Prize("滴一点，然后没有", "减 30 分钟。就这一点，别的没有。", -30, Rarity.MilSpec, 650),
        Prize("马上后悔的仁慈", "减 1 小时。刚减下来就该后悔。", -1.hoursMinutes, Rarity.MilSpec, 350),
        Prize("锁着睡", "加 12 小时。锁着睡，梦里也别碰。", 12.hoursMinutes, Rarity.Restricted, 420),
        Prize("两天的玩具", "加 2 天。玩具够不着，释放也够不着。", 2.daysMinutes, Rarity.Restricted, 360),
        Prize("拒绝的债", "当前剩余时间翻倍，最多加 3 天。利息马上收。", Int.MIN_VALUE, Rarity.Restricted, 300),
        Prize("没有出口的假期", "加 3 天。住下来，别找出口。", 3.daysMinutes, Rarity.Restricted, 260),
        Prize("松一下，再收紧", "减 3 小时。松完立刻又拉紧。", -3.hoursMinutes, Rarity.Restricted, 180),
        Prize("日历税", "加 5 天。日历再拿走一周。", 5.daysMinutes, Rarity.Classified, 95),
        Prize("在我下面的一周", "加 7 天。按原定计划再待一周。", 7.daysMinutes, Rarity.Classified, 80),
        Prize("看、滴、忍", "两周不许碰，并且每天报备。", 0, Rarity.Classified, 70),
        Prize("漏掉的仁慈", "减 12 小时。这点运气也浪费了。", -12.hoursMinutes, Rarity.Classified, 40),
        Prize("继续转的螺旋", "随机加 14 到 21 天。轮子不停。", Int.MAX_VALUE, Rarity.Covert, 26),
        Prize("刑期自己长", "当前剩余时间直接翻倍。人继续锁着。", Int.MIN_VALUE + 1, Rarity.Covert, 20),
        Prize("过期的券", "减 1 天。券是过期的，这点减免仍然寒酸。", -1.daysMinutes, Rarity.Covert, 12),
        Prize("完全黑掉", "加 120 天。四个月，不附带希望。", 120.daysMinutes, Rarity.Gold, 25),
        Prize("三十分钟的事故", "减 30 分钟。事故结束就回去。", -30, Rarity.Gold, 1),
    ),
    CaseType.Extinction to listOf(
        Prize("没有仁慈的热身", "加 6 小时。这还只是热身。", 6.hoursMinutes, Rarity.MilSpec, 1200),
        Prize("十二小时的提醒", "加 12 小时。用来记住盼头有多小。", 12.hoursMinutes, Rarity.MilSpec, 1150),
        Prize("一天的所有权", "加 1 天。让这个念头待久一点。", 1.daysMinutes, Rarity.MilSpec, 1000),
        Prize("两天的纠正", "加 2 天。用来纠正那点乐观。", 2.daysMinutes, Rarity.MilSpec, 850),
        Prize("微小的差错", "减 30 分钟。仁慈出了一点错。", -30, Rarity.MilSpec, 420),
        Prize("周末被拿掉", "加 3 天。周末从日程里拿掉。", 3.daysMinutes, Rarity.Restricted, 520),
        Prize("五天的课", "加 5 天。同一课再上五天。", 5.daysMinutes, Rarity.Restricted, 390),
        Prize("复利的债", "当前剩余时间翻倍，最多加 3 天。", Int.MIN_VALUE, Rarity.Restricted, 300),
        Prize("把漏掉的清掉", "减 1 小时。别把这叫运气。", -1.hoursMinutes, Rarity.Restricted, 130),
        Prize("在我下面的一周", "加 7 天。按原定计划再待一周。", 7.daysMinutes, Rarity.Classified, 160),
        Prize("抽走两周", "加 14 天。两周倒进锁里。", 14.daysMinutes, Rarity.Classified, 90),
        Prize("勉强饶过", "减 3 小时。没放出来。", -3.hoursMinutes, Rarity.Classified, 35),
        Prize("终结螺旋", "随机加 14 到 21 天。不管你的计划。", Int.MAX_VALUE, Rarity.Covert, 45),
        Prize("刑期繁殖", "当前剩余时间直接翻倍。自由不跟着长。", Int.MIN_VALUE + 1, Rarity.Covert, 36),
        Prize("没用的券", "减 1 天。短暂少一点，尊严不退回。", -1.daysMinutes, Rarity.Covert, 10),
        Prize("完全黑掉", "加 120 天。四个月从自由里划掉。", 120.daysMinutes, Rarity.Gold, 35),
        Prize("三十分钟事故", "减 30 分钟。行政差错，然后锁回去。", -30, Rarity.Gold, 1),
    ),
)

private val Int.hours: Long get() = this * 60L * 60L * 1_000L
private val Int.minutesMillis: Long get() = this * 60L * 1_000L
private val Int.hoursMinutes: Int get() = this * 60
private val Int.daysMinutes: Int get() = this * 24 * 60
private const val WinningPrizeIndex = 52

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun RouleteApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val reduceMotion = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == 0
    val initial = remember {
        try {
            AppStore.load(context).withDailyReset()
        } catch (_: SoftwareDatabaseRequired) {
            null
        }
    }
    if (initial == null) {
        RouleteTheme {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("当前构建无法打开纯软件数据")
                Text("本机记录保留。使用兼容的纯软件构建继续。")
            }
        }
        return
    }
    var state by remember { mutableStateOf(initial) }
    if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME) DisposableEffect(Unit) {
        val read = { state }
        BridgeDisplay.current = read
        BridgeDisplay.publish = { result -> state = result.publishBusiness(state) }
        onDispose {
            if (BridgeDisplay.current === read) {
                BridgeDisplay.current = null
                BridgeDisplay.publish = null
            }
        }
    }
    var selected by remember { mutableStateOf(Screen.Dashboard) }
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    var opening by remember { mutableStateOf(false) }
    var reel by remember { mutableStateOf(generateReel(null, state.casePrizes())) }
    var pendingPrize by remember { mutableStateOf<Prize?>(null) }
    var spinToken by remember { mutableLongStateOf(0L) }
    var skipToken by remember { mutableLongStateOf(0L) }
    var finishJob by remember { mutableStateOf<Job?>(null) }
    var proofBusy by remember { mutableStateOf(false) }
    var proofStatus by remember { mutableStateOf<String?>(null) }
    var showRuriko by remember { mutableStateOf(false) }
    var showChatMemory by remember { mutableStateOf(false) }
    var missionValidationBusy by remember { mutableStateOf(false) }
    var missionValidationStatus by remember { mutableStateOf<String?>(null) }
    var pendingLockHours by remember { mutableStateOf<Int?>(null) }
    var pendingLockFromWelcome by remember { mutableStateOf(false) }
    var lockShot by remember { mutableStateOf<DatedShot?>(null) }
    var lockNote by remember { mutableStateOf<String?>(null) }
    var lockBusy by remember { mutableStateOf(false) }
    val lockCamera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) {
            lockShot = DatedShot(bitmap, System.currentTimeMillis(), camera = true)
            lockNote = null
        }
    }
    val lockCameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) lockCamera.launch(null) else lockNote = "没有相机权限。"
    }
    val lockGallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val shot = withContext(Dispatchers.IO) { loadDatedShot(context, uri) }
            if (shot == null) {
                lockNote = "这张图没有读出来。"
            } else {
                lockShot = shot
                lockNote = freshnessError(shot)
            }
        }
    }
    var pendingGambleResult by remember { mutableStateOf<GamblingResult?>(null) }
    var doubleAttempt by remember { mutableStateOf(0) }
    var tutorialStep by remember { mutableStateOf(0) }
    val tutorialBounds = remember { mutableStateMapOf<TutorialTarget, Rect>() }
    val softwareOnly = BuildConfig.BRIDGE_SOFTWARE_RUNTIME
    val strictActive = state.strictMode
    val rejectedMissionBlock = !softwareOnly && state.tasks.legacyMissions().any { it.validationStatus == MissionValidationStatus.Rejected }

    fun startProofCheck() {
        if (softwareOnly) return
        val now = System.currentTimeMillis()
        val remaining = max(0L, state.lockedUntilMillis - now)
        if (remaining <= 0L || state.proofCheck != null) return
        state = state.copy(
            proofCheck = ProofCheck(
                code = Random.nextInt(0, 100_000).toString().padStart(5, '0'),
                frozenRemainingMillis = remaining,
            ),
            history = listOf(
                HistoryEntry(
                    title = "开始证明检查",
                    detail = "通过之前，倒计时先冻住。",
                    minutesDelta = 0,
                    kind = "proof",
                )
            ) + state.history,
        )
        proofStatus = null
    }

    fun applyProofVerdict(verdict: ProofVerdict) {
        if (softwareOnly) return
        val proof = state.proofCheck ?: return
        val penaltyMinutes = if (verdict.passed) 0 else state.proofFailurePenaltyMinutes
        val proofLog = ProofLog(
            code = proof.code,
            passed = verdict.passed,
            confidence = verdict.confidence,
            reason = verdict.reason,
            penaltyMinutes = penaltyMinutes,
        )
        val entry = HistoryEntry(
            title = if (verdict.passed) "证明通过" else "证明没过",
            detail = "数字 ${proof.code}。把握 ${(verdict.confidence * 100).roundToInt()}%。${verdict.reason}",
            minutesDelta = penaltyMinutes,
            kind = "proof",
        )
        state = if (verdict.passed) {
            state.copy(
                lockedUntilMillis = System.currentTimeMillis() + proof.frozenRemainingMillis,
                lockedSinceMillis = System.currentTimeMillis(),
                proofCheck = null,
                proofHistory = listOf(proofLog) + state.proofHistory,
                history = listOf(entry) + state.history,
            )
        } else {
            state.copy(
                proofCheck = proof.copy(
                    frozenRemainingMillis = proof.frozenRemainingMillis + penaltyMinutes.minutesMillis,
                    attempts = proof.attempts + 1,
                    lastMessage = verdict.reason,
                ),
                proofHistory = listOf(proofLog) + state.proofHistory,
                history = listOf(entry) + state.history,
            )
        }
        proofStatus = if (verdict.passed) {
            "通过。倒计时继续。"
        } else {
            "没通过：${verdict.reason}"
        }
    }

    fun finishOpeningNow() {
        val prize = pendingPrize
        if (opening && prize != null) {
            finishJob?.cancel()
            state = state.applyPrize(prize)
            skipToken += 1
            opening = false
        }
    }

    fun acceptGambleResult(result: GamblingResult) {
        state = state.applyGamblingResult(result)
        pendingGambleResult = null
        doubleAttempt = 0
    }

    fun offerGambleResult(result: GamblingResult) {
        pendingGambleResult = result
        doubleAttempt = 0
    }

    fun doubleGambleResult(result: GamblingResult) {
        val chance = doubleOdds(doubleAttempt)
        val won = Random.nextInt(100) < chance
        if (won) {
            pendingGambleResult = improveGamblingResult(result, doubleAttempt + 1)
            doubleAttempt += 1
        } else {
            pendingGambleResult = doubleFailureResult(result, doubleAttempt + 1)
            doubleAttempt = 0
        }
    }

    fun validateMissions() {
        if (missionValidationBusy) return
        val draftTasks = state.tasks.legacyMissions().filter { it.validationStatus == MissionValidationStatus.Draft }
        if (draftTasks.isEmpty()) {
            val validated = state.tasks.count { it.validationStatus == MissionValidationStatus.Validated }
            missionValidationStatus = "$validated/${state.tasks.size} 个任务已经校验过。被拒绝的先改掉再试。"
            return
        }
        if (!state.canAskAi()) {
            missionValidationStatus = state.aiMissingMessage()
            return
        }
        missionValidationBusy = true
        missionValidationStatus = "正在看这${if (draftTasks.size == 1) "条" else "些"}任务。先等结果。"
        scope.launch {
            val result = runCatching {
                if (state.aiProvider == "gemini") {
                    GeminiMissionClient.validate(
                        apiKey = state.geminiApiKey,
                        tasks = draftTasks,
                    )
                } else {
                    GrokMissionClient.validate(context, draftTasks) { prompt ->
                        AiChannel.complete(context, state, prompt)
                    }
                }
            }
            missionValidationBusy = false
            result
                .onSuccess { validations ->
                    val updatedState = state.applyMissionValidation(validations)
                    state = updatedState
                    val approved = updatedState.tasks.count { it.validationStatus == MissionValidationStatus.Validated }
                    missionValidationStatus = "$approved/${updatedState.tasks.size} 个任务已校验。"
                }
                .onFailure {
                    missionValidationStatus = "校验失败。${it.message ?: ""}"
                }
        }
    }

    LaunchedEffect(state) {
        AppStore.save(context, state)
    }

    if (softwareOnly) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    val day = todayKey()
                    if (state.lastResetDay != day) state = state.withDailyReset(legacyTimerEffects = false, today = day)
                    delay(30_000)
                }
            }
        }
    }

    LaunchedEffect(rejectedMissionBlock) {
        if (rejectedMissionBlock && selected != Screen.Tasks) {
            selected = Screen.Tasks
        }
    }

    LaunchedEffect(state.tutorialComplete, tutorialStep) {
        if (!state.tutorialComplete) {
            selected = tutorialPages[tutorialStep.coerceIn(tutorialPages.indices)].screen
            drawerState.close()
        }
    }

    if (!softwareOnly) LaunchedEffect(
        state.proofChecksEnabled,
        state.proofCheck,
        state.lockedUntilMillis,
        state.proofChancePercentPerHour,
        state.proofQuietStartHour,
        state.proofQuietEndHour,
    ) {
        while (state.proofChecksEnabled && state.proofCheck == null && state.lockedUntilMillis > System.currentTimeMillis()) {
            delay(60_000)
            val hour = Instant.now().atZone(ZoneId.systemDefault()).hour
            val allowedNow = !isQuietHour(hour, state.proofQuietStartHour, state.proofQuietEndHour)
            val perMinuteChance = state.proofChancePercentPerHour.coerceIn(0, 100) / 100f / 60f
            if (allowedNow && Random.nextFloat() < perMinuteChance) {
                startProofCheck()
                break
            }
        }
    }

    RouleteTheme {
        if (!state.onboardingComplete) {
            if (softwareOnly) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Project Beta · 纯软件模式")
                    Button(onClick = { state = state.copy(onboardingComplete = true) }) { Text("进入") }
                }
                return@RouleteTheme
            }
            OnboardingScreen(
                onEnter = {
                    state = state.copy(
                        onboardingComplete = true,
                        lockedUntilMillis = System.currentTimeMillis(),
                        lockedSinceMillis = System.currentTimeMillis(),
                        history = listOf(
                            HistoryEntry(
                                title = "未绑定锁盒进入",
                                detail = "没有绑定锁盒，计时还没有开始。",
                                minutesDelta = 0,
                                kind = "onboarding",
                            )
                        ) + state.history,
                    )
                },
                onStart = { _ ->
                    state = state.copy(
                        onboardingComplete = true,
                        lockedUntilMillis = System.currentTimeMillis(),
                        lockedSinceMillis = System.currentTimeMillis(),
                        tasks = state.tasks.map { it.copy(completed = false) },
                        betaTokens = max(state.betaTokens, CaseCostTokens),
                    )
                },
            )
            return@RouleteTheme
        }

        Box(modifier = Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                AppDrawer(
                    selected = selected,
                    navBlocked = rejectedMissionBlock,
                    onSelect = { screen ->
                        if (!rejectedMissionBlock || screen == Screen.Tasks) {
                            selected = screen
                            scope.launch { drawerState.close() }
                        }
                    },
                )
            },
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Column {
                                Text(if (state.discreetMode) "私人计时" else "betalocker", fontWeight = FontWeight.Black)
                            }
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = { scope.launch { drawerState.open() } },
                                modifier = Modifier.tutorialTarget(TutorialTarget.Menu) { target, bounds ->
                                    tutorialBounds[target] = bounds
                                },
                            ) {
                                Icon(Icons.Filled.Menu, contentDescription = "菜单")
                            }
                        },
                        actions = {
                            BetaTokenChip(count = state.betaTokens, modifier = Modifier.padding(end = 12.dp))
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Surface2.copy(alpha = 0.90f),
                            titleContentColor = Color.White,
                            navigationIconContentColor = Color.White,
                        ),
                    )
                },
                bottomBar = {
                    NavigationBar(
                        containerColor = Surface2.copy(alpha = 0.88f),
                        modifier = Modifier.clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)),
                    ) {
                        PrimaryScreens.forEach { screen ->
                            // A case opening can safely finish in the background. Keeping navigation
                            // available means a player is never trapped on the case screen by its reel.
                            val navAllowed = !rejectedMissionBlock || screen == Screen.Tasks
                            NavigationBarItem(
                                selected = selected == screen,
                                onClick = { if (navAllowed || selected == screen) selected = screen },
                                enabled = navAllowed || selected == screen,
                                icon = { Icon(screen.icon, contentDescription = screen.label) },
                                label = { Text(screen.label, maxLines = 1, fontSize = 11.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = Cyan,
                                    selectedTextColor = Cyan,
                                    indicatorColor = CyanDim,
                                    unselectedIconColor = Muted,
                                    unselectedTextColor = Muted,
                                ),
                            )
                        }
                    }
                }
            ) { padding ->
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    color = Ink,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(listOf(Ink, PanelAlt, Color(0xFF050608)))
                            )
                    ) {
                        AnimatedContent(
                            targetState = selected,
                            transitionSpec = {
                                if (reduceMotion) {
                                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                                } else {
                                    fadeIn(tween(180)) togetherWith fadeOut(tween(180))
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                            label = "screen-transition",
                        ) { screen ->
                            when (screen) {
                        Screen.Dashboard -> DashboardScreen(
                            state = state,
                            proofBusy = proofBusy,
                            proofStatus = proofStatus,
                            onTaskChecked = { task, checked ->
                                state = state.toggleTask(task, checked)
                            },
                            onStartProofCheck = { startProofCheck() },
                            onLocalSoftwareTimer = { action ->
                                val result = AppStore.applyLocalSoftwareTimer(context, action, state)
                                result.timer?.let { state = it.publish(state) }
                                result.status
                            },
                            onEmergency = {
                                if (softwareOnly) return@DashboardScreen
                                val next = state.emergencyUnlock()
                                if (next == null) {
                                    proofStatus = "紧急解锁还在冷却，三天一次。"
                                } else {
                                    state = next
                                    proofStatus = "紧急解锁已经生效。"
                                }
                            },
                            onBeginLock = { hours -> if (!softwareOnly) state = state.beginLock(hours) },
                            onVerifyProof = { bitmap ->
                                if (softwareOnly) return@DashboardScreen
                                val proof = state.proofCheck ?: return@DashboardScreen
                                if (!state.canAskAi()) {
                                    proofStatus = state.aiMissingMessage()
                                    return@DashboardScreen
                                }
                                proofBusy = true
                                proofStatus = "正在看照片..."
                                scope.launch {
                                    val verdict = runCatching {
                                        val subject = ProofSubject.fromStorage(state.proofSubject)
                                        if (state.aiProvider == "grok") {
                                            GrokSubscription.verifyProof(context, proof.code, subject, bitmap, state.grokModel)
                                        } else if (state.aiProvider == "chatgpt") {
                                            ChatGptSubscription.verifyImage(
                                                context,
                                                "验收证明照片。数字：${proof.code}。${subject.instruction}。reason 用简体中文。只返回 JSON，包含 code_matches、required_subject_visible、challenge_satisfied、confidence、verdict、reason。三项都为真才能 PASSED。",
                                                bitmap,
                                                state.chatGptModel,
                                                state.chatGptEffort,
                                            )
                                        } else {
                                            GeminiProofClient.verify(
                                                context = context,
                                                apiKey = state.geminiApiKey,
                                                code = proof.code,
                                                subject = subject,
                                                bitmap = bitmap,
                                            )
                                        }
                                    }.getOrElse {
                                        ProofVerdict(false, 0.0, "请求失败：${it.message ?: "未知错误"}")
                                    }
                                    proofBusy = false
                                    applyProofVerdict(verdict)
                                }
                            },
                            onTourTargetBounds = { target, bounds -> tutorialBounds[target] = bounds },
                        )

                        Screen.Tasks -> TasksScreen(
                            state = state,
                            strictActive = strictActive,
                            validationBusy = missionValidationBusy,
                            validationStatus = missionValidationStatus,
                            onValidateMissions = { validateMissions() },
                            onAdd = { title -> if (!strictActive) state = state.addTask(title) },
                            onClassify = { selectedTask, category ->
                                if (softwareOnly && !strictActive && selectedTask.canClassifyOrdinaryTask()) {
                                    state = state.copy(tasks = state.tasks.map {
                                        if (it == selectedTask) it.classifiedForBridge(category) else it
                                    })
                                }
                            },
                            onEdit = { task, title ->
                                if (!strictActive && !task.isBridgeDraft && task.missionSource != MissionSource.Daily) {
                                    state = state.editTask(task, title)
                                }
                            },
                            onDelete = { task ->
                                if (!strictActive && !task.isBridgeDraft && task.missionSource != MissionSource.Daily) {
                                    state = state.copy(tasks = state.tasks.filterNot { it.id == task.id })
                                }
                            },
                            onTaskChecked = { task, checked -> state = state.toggleTask(task, checked) },
                            onAskProof = { task, shots ->
                                if (task.isBridgeDraft) return@TasksScreen
                                if (!state.canAskAi()) {
                                    missionValidationStatus = state.aiMissingMessage()
                                    return@TasksScreen
                                }
                                val stale = shots.firstNotNullOfOrNull { freshnessError(it) }
                                if (stale != null) {
                                    missionValidationStatus = stale
                                    return@TasksScreen
                                }
                                missionValidationBusy = true
                                missionValidationStatus = "琉璃子正在看这些照片。"
                                scope.launch {
                                    val verdict = runCatching {
                                        withContext(Dispatchers.IO) {
                                            AiChannel.verifyTask(context, state, task, shots)
                                        }
                                    }.getOrElse { ProofVerdict(false, 0.0, it.message ?: "没有送到。") }
                                    missionValidationBusy = false
                                    if (verdict.passed) {
                                        val done = state.toggleTask(task, true)
                                        state = done.copy(
                                            messages = (done.messages + ChatLine("assistant", verdict.reason)).takeLast(ChatHistoryWindow),
                                        )
                                        missionValidationStatus = "她确认了：${verdict.reason}"
                                    } else {
                                        missionValidationStatus = "没有通过：${verdict.reason}"
                                    }
                                }
                            },
                            onTourTargetBounds = { target, bounds -> tutorialBounds[target] = bounds },
                        )

                        Screen.Gacha -> if (softwareOnly) {
                            EmptyPanel("时间类奖励在纯软件构建中暂停。")
                        } else GamblingScreen(
                            state = state,
                            reel = reel,
                            opening = opening,
                            pendingPrize = pendingPrize,
                            spinToken = spinToken,
                            skipToken = skipToken,
                            onOpen = {
                                if (state.betaTokens >= CaseCostTokens && !opening) {
                                    val prize = drawPrize(state.casePrizes())
                                    pendingPrize = prize
                                    reel = generateReel(prize, state.casePrizes())
                                    opening = true
                                    spinToken += 1
                                    finishJob?.cancel()
                                    finishJob = scope.launch {
                                        delay(5_300)
                                        if (opening && pendingPrize == prize) {
                                            state = state.applyPrize(prize)
                                            opening = false
                                        }
                                    }
                                }
                            },
                            onSkip = {
                                if (opening) {
                                    scope.launch {
                                        finishOpeningNow()
                                    }
                                }
                            },
                            onCaseSelected = { case ->
                                if (!opening) {
                                    state = state.copy(selectedCase = case)
                                    reel = generateReel(null, prizeTables.getValue(case))
                                    pendingPrize = null
                                }
                            },
                            onGambleResult = { result -> offerGambleResult(result) },
                            onTourTargetBounds = { target, bounds -> tutorialBounds[target] = bounds },
                        )

                        Screen.Chat -> key(state.aiProvider, state.chatGptLinked, state.chatGptModel, state.chatGptEffort, state.chatGptConfirmed) {
                            UnifiedChatScreen(
                                provider = state.aiProvider,
                                linked = state.chatGptLinked,
                                model = state.chatGptModel,
                                effort = state.chatGptEffort,
                                confirmed = state.chatGptConfirmed,
                                configuredModel = when (state.aiProvider) {
                                    "chatgpt" -> state.chatGptModel
                                    "grok" -> state.grokModel
                                    else -> ""
                                },
                                onSaveOrdinary = { lines ->
                                    state = state.copy(messages = (state.messages + lines).takeLast(ChatHistoryWindow))
                                },
                            )
                        }
                        Screen.Vault -> VaultScreen(
                            grantUntil = state.vaultGrantUntil,
                            onGrantUsed = { state = state.copy(vaultGrantUntil = 0L) },
                        )
                        Screen.Settings -> if (showChatMemory) {
                            ChatMemoryScreen(onBack = { showChatMemory = false })
                        } else if (showRuriko) {
                            RurikoStudioScreen(onBack = { showRuriko = false })
                        } else SettingsScreen(
                            state = state,
                            strictActive = strictActive,
                            tourActive = !state.tutorialComplete && tutorialPages[tutorialStep].target == TutorialTarget.GeminiSetup,
                            onDiscreetMode = { enabled -> state = state.copy(discreetMode = enabled) },
                            onStrictMode = { enabled -> state = state.copy(strictMode = enabled) },
                            onGeminiKey = { value -> state = state.copy(geminiApiKey = value) },
                            onAiProvider = { value -> state = state.copy(aiProvider = value) },
                            onProofSubject = { value -> state = state.copy(proofSubject = value) },
                            onGrokLinked = { linked -> state = state.copy(grokLinked = linked) },
                            onGrokModel = { model -> state = state.copy(grokModel = model) },
                            onChatGptLinked = { linked ->
                                state = state.copy(
                                    chatGptLinked = linked,
                                    chatGptModel = if (linked) ChatGptSubscription.model(context) else "",
                                    chatGptEffort = if (linked) ChatGptSubscription.effort(context) else "",
                                    chatGptConfirmed = if (linked) state.chatGptConfirmed else false,
                                )
                            },
                            onChatGptSelection = { model, effort ->
                                state = state.copy(chatGptModel = model, chatGptEffort = effort, chatGptLinked = true)
                            },
                            onChatGptConfirmed = { value -> state = state.copy(chatGptConfirmed = value) },
                            onProofChecksEnabled = { enabled -> state = state.copy(proofChecksEnabled = enabled) },
                            onProofChance = { value -> state = state.copy(proofChancePercentPerHour = value) },
                            onProofQuietStart = { value -> state = state.copy(proofQuietStartHour = value) },
                            onProofQuietEnd = { value -> state = state.copy(proofQuietEndHour = value) },
                            onProofFailurePenalty = { value -> state = state.copy(proofFailurePenaltyMinutes = value) },
                            onStartProofCheck = { startProofCheck() },
                            onResetDaily = {
                                if (!strictActive) {
                                    state = state.copy(
                                        tasks = state.tasks.map {
                                            it.copy(completed = false, rewardClaimedDay = if (softwareOnly) it.rewardClaimedDay else null)
                                        },
                                    )
                                }
                            },
                            onClearHistory = { if (!strictActive) state = state.copy(history = emptyList()) },
                            onResetLock = { if (!softwareOnly && !strictActive) state = state.resetLock() },
                            onReplayTutorial = { state = state.copy(tutorialComplete = false) },
                            onTourTargetBounds = { target, bounds -> tutorialBounds[target] = bounds },
                            onOpenCharacter = { showRuriko = true },
                            onOpenChatMemory = { showChatMemory = true },
                            onCreateBridgeDraft = { request, permitted ->
                                val result = if (request.sandbox == null) {
                                    AppStore.createBridgeDraft(context, request) { permitted() && !state.strictMode }
                                } else AndroidBridgeBusiness(context).execute(request, permitted, state)
                                state = result.publishBusiness(state)
                                result
                            },
                            onOpenTasks = { selected = Screen.Tasks },
                        )
                        Screen.History -> HistoryScreen(state.history)
                        Screen.Shop -> if (softwareOnly) {
                            EmptyPanel("商店换时与纯软件倒计时独立。")
                        } else ShopScreen(
                            state = state,
                            onBuyShopMercy = { minutes, cost -> state = state.buyShopMercy(minutes, cost) },
                        )
                            }
                        }
                        pendingGambleResult?.let { result ->
                        GamblingResultModal(
                            result = result,
                            attempt = doubleAttempt,
                            onAccept = { acceptGambleResult(result) },
                            onDouble = { doubleGambleResult(result) },
                        )
                    }
                }
            }
        }
        if (!softwareOnly) pendingLockHours?.let { hours ->
            val subject = ProofSubject.fromStorage(state.proofSubject)
            LockStartDialog(
                hours = hours,
                subject = subject,
                shot = lockShot,
                note = lockNote,
                busy = lockBusy,
                onDismiss = {
                    if (!lockBusy) pendingLockHours = null
                },
                onCamera = {
                    if (context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        lockCamera.launch(null)
                    } else {
                        lockCameraPermission.launch(android.Manifest.permission.CAMERA)
                    }
                },
                onGallery = { lockGallery.launch("image/*") },
                onSubmit = {
                    val shot = lockShot ?: return@LockStartDialog
                    val stale = freshnessError(shot)
                    if (stale != null) {
                        lockNote = stale
                        return@LockStartDialog
                    }
                    if (!state.canAskAi()) {
                        lockNote = state.aiMissingMessage()
                        return@LockStartDialog
                    }
                    lockBusy = true
                    lockNote = "正在看这张照片。"
                    val fromWelcome = pendingLockFromWelcome
                    scope.launch {
                        val verdict = runCatching {
                            withContext(Dispatchers.IO) { AiChannel.verifyLockStart(context, state, shot.bitmap) }
                        }.getOrElse { ProofVerdict(false, 0.0, it.message ?: "没有送到。") }
                        lockBusy = false
                        if (verdict.passed) {
                            state = state.beginLock(hours).copy(
                                tasks = if (fromWelcome) state.tasks.map { it.copy(completed = false) } else state.tasks,
                                betaTokens = if (fromWelcome) max(state.betaTokens, CaseCostTokens) else state.betaTokens,
                            )
                            pendingLockHours = null
                            pendingLockFromWelcome = false
                            proofStatus = "锁已经确认，倒计时开始。"
                        } else {
                            lockNote = "没有通过：${verdict.reason}"
                        }
                    }
                },
            )
        }
        if (!state.tutorialComplete) {
            TutorialOverlay(
                page = tutorialPages[tutorialStep],
                step = tutorialStep,
                pageCount = tutorialPages.size,
                targetBounds = tutorialBounds[tutorialPages[tutorialStep].target],
                onBack = { tutorialStep = (tutorialStep - 1).coerceAtLeast(0) },
                onNext = {
                    if (tutorialStep == tutorialPages.lastIndex) {
                        state = state.copy(tutorialComplete = true)
                        tutorialStep = 0
                    } else {
                        tutorialStep += 1
                    }
                },
                onSkip = {
                    state = state.copy(tutorialComplete = true)
                    tutorialStep = 0
                },
            )
        }
        }
    }
}
}

@Composable
private fun LockStartDialog(
    hours: Int,
    subject: ProofSubject,
    shot: DatedShot?,
    note: String?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onSubmit: () -> Unit,
) {
    val need = if (subject == ProofSubject.CAGE) "佩戴中的装置，并且已经锁上" else "关好的锁盒，钥匙要在盒子里"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("先确认锁") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("要开始 $hours 小时。先拍一张现在的照片，要看见$need。从相册选的话，拍摄时间必须是今天。没通过不会计时。")
                shot?.let {
                    Image(
                        bitmap = it.bitmap.asImageBitmap(),
                        contentDescription = "准备开始锁定的照片",
                        modifier = Modifier.fillMaxWidth().height(160.dp),
                        contentScale = ContentScale.Crop,
                    )
                }
                note?.let { Text(it, color = Muted, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onGallery, enabled = !busy) { Text("相册") }
                TextButton(onClick = onCamera, enabled = !busy) { Text("拍照") }
                TextButton(onClick = onSubmit, enabled = !busy && shot != null) { Text(if (busy) "正在看…" else "确认并开始") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
private fun AppDrawer(
    selected: Screen,
    navBlocked: Boolean,
    onSelect: (Screen) -> Unit,
) {
    ModalDrawerSheet(drawerContainerColor = Surface2, drawerContentColor = Color.White) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "betalocker",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.padding(10.dp),
            )
            HorizontalDivider(color = Divider)
            Text("主要", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp))
            PrimaryScreens.forEach { screen ->
                NavigationDrawerItem(
                    label = { Text(screen.label) },
                    selected = selected == screen,
                    onClick = { onSelect(screen) },
                    icon = { Icon(screen.icon, contentDescription = null) },
                    badge = if (screen == Screen.Tasks && navBlocked) {
                        { Text("先改") }
                    } else null,
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = CyanDim,
                        selectedIconColor = Cyan,
                        selectedTextColor = Cyan,
                    ),
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = Color.White.copy(alpha = 0.12f))
            Text("更多", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp))
            DrawerScreens.forEach { screen ->
                if (screen == Screen.Settings) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Divider)
                }
                NavigationDrawerItem(
                    label = { Text(screen.label, color = if (navBlocked) Muted.copy(alpha = 0.55f) else Color.White) },
                    selected = selected == screen,
                    onClick = { if (!navBlocked) onSelect(screen) },
                    icon = { Icon(screen.icon, contentDescription = null, tint = if (navBlocked) Muted.copy(alpha = 0.55f) else Color.White) },
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = CyanDim,
                        selectedIconColor = Cyan,
                        selectedTextColor = Cyan,
                    ),
                )
            }
            if (navBlocked) {
                Text(
                    "有被拒绝的任务，先在任务页改掉。",
                    color = Coral,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

@Composable
private fun TutorialOverlay(
    page: TutorialPage,
    step: Int,
    pageCount: Int,
    targetBounds: Rect?,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onSkip: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    var overlayBounds by remember { mutableStateOf(Rect.Zero) }
    val localTarget = targetBounds?.let { target ->
        Rect(
            left = target.left - overlayBounds.left,
            top = target.top - overlayBounds.top,
            right = target.right - overlayBounds.left,
            bottom = target.bottom - overlayBounds.top,
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayBounds = it.boundsInRoot() },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            drawRect(Color.Black.copy(alpha = 0.78f))
            localTarget?.let { target ->
                val padding = 8.dp.toPx()
                val left = (target.left - padding).coerceAtLeast(0f)
                val top = (target.top - padding).coerceAtLeast(0f)
                val right = (target.right + padding).coerceAtMost(size.width)
                val bottom = (target.bottom + padding).coerceAtMost(size.height)
                drawRoundRect(
                    color = Color.Transparent,
                    topLeft = androidx.compose.ui.geometry.Offset(left, top),
                    size = androidx.compose.ui.geometry.Size(right - left, bottom - top),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
                    blendMode = BlendMode.Clear,
                )
                drawRoundRect(
                    color = Cyan,
                    topLeft = androidx.compose.ui.geometry.Offset(left, top),
                    size = androidx.compose.ui.geometry.Size(right - left, bottom - top),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }

        Card(
            modifier = Modifier
                .align(
                    if ((localTarget?.center?.y ?: 0f) > constraints.maxHeight * 0.55f) {
                        Alignment.TopCenter
                    } else {
                        Alignment.BottomCenter
                    }
                )
                .fillMaxWidth()
                .padding(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF20252A)),
            shape = RoundedCornerShape(8.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("${step + 1}/$pageCount", color = Cyan, fontWeight = FontWeight.Black)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onSkip) { Text("跳过") }
                }
                Text(page.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black)
                Text(page.body, color = Muted, fontSize = 15.sp)
                if (page.actionLabel != null && page.actionUrl != null) {
                    OutlinedButton(
                        onClick = { uriHandler.openUri(page.actionUrl) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(page.actionLabel)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onBack,
                        enabled = step > 0,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("上一步")
                    }
                    Button(
                        onClick = onNext,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Ink),
                    ) {
                        Text(if (step == pageCount - 1) "完成" else "下一步")
                    }
                }
            }
        }
    }
}

@Composable
private fun ShopScreen(state: AppState, onBuyShopMercy: (Int, Int) -> Unit) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Header("商店", "用 Beta 点换一点时间。") }
        item { StatPill("余额", "${state.betaTokens} Beta 点", Modifier.fillMaxWidth()) }
        items(
            listOf(
                Triple("减少 2 小时", 2.hoursMinutes, 40),
                Triple("减少 4 小时", 4.hoursMinutes, 80),
                Triple("减少 6 小时", 6.hoursMinutes, 115),
            )
        ) { (label, minutes, cost) ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("$cost Beta 点", color = Muted, fontSize = 13.sp)
                    }
                    Button(
                        onClick = { onBuyShopMercy(minutes, cost) },
                        enabled = state.betaTokens >= cost,
                        colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Ink),
                    ) {
                        Text("购买")
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceholderScreen(title: String, subtitle: String, body: String) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Header(title, subtitle) }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(8.dp)) {
                Text(body, color = Muted, fontSize = 15.sp, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun OnboardingScreen(onStart: (Int) -> Unit, onEnter: () -> Unit) {
    var amountText by remember { mutableStateOf("24") }
    var unit by remember { mutableStateOf("hours") }
    val amount = amountText.toIntOrNull()?.coerceIn(1, 365) ?: 24
    val lockHours = if (unit == "days") amount * 24 else amount

    Surface(color = Ink, modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF080A0F), Charcoal, Color(0xFF050608))
                    )
                )
                .padding(22.dp),
            contentAlignment = Alignment.Center,
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Panel),
                shape = RoundedCornerShape(8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Cyan.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.HourglassTop, contentDescription = null, tint = Cyan, modifier = Modifier.size(32.dp))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("欢迎来到 betalocker", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black)
                        Text(
                            "进去之后在首页连接锁盒。打开、放入钥匙、关上，倒计时才开始。锁定期间不会再连蓝牙。",
                            color = Muted,
                            fontSize = 15.sp,
                        )
                    }
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { value -> amountText = value.filter { it.isDigit() }.take(3) },
                        label = { Text("起始锁定") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("hours" to "小时", "days" to "天").forEach { (option, label) ->
                            FilterChip(
                                selected = unit == option,
                                onClick = { unit = option },
                                label = { Text(label) },
                            )
                        }
                    }
                    Text("起始时长：${formatHoursLabel(lockHours)}", color = Cyan, fontWeight = FontWeight.Bold)
                    Button(
                        enabled = amountText.isNotBlank(),
                        onClick = { onStart(lockHours.coerceAtLeast(1)) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Ink),
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("进入软件")
                    }
                    TextButton(onClick = onEnter, modifier = Modifier.fillMaxWidth()) {
                        Text("不绑定锁盒，先进入软件")
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardScreen(
    state: AppState,
    proofBusy: Boolean,
    proofStatus: String?,
    onTaskChecked: (DailyTask, Boolean) -> Unit,
    onStartProofCheck: () -> Unit,
    onVerifyProof: (Bitmap) -> Unit,
    onLocalSoftwareTimer: (LocalSoftwareTimerAction) -> BridgeDraftStatus,
    onEmergency: () -> Unit,
    onBeginLock: (Int) -> Unit,
    onTourTargetBounds: (TutorialTarget, Rect) -> Unit,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val reduceMotion = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == 0
    val softwareOnly = BuildConfig.BRIDGE_SOFTWARE_RUNTIME
    val isLocked = if (softwareOnly) state.bridgeTimerOwned && state.lockedUntilMillis > now
        else state.proofCheck != null || state.lockedUntilMillis > now
    val glowAlpha = remember { Animatable(0.3f) }
    val tickAlpha = remember { Animatable(1f) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) onVerifyProof(bitmap)
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bitmap = context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
        if (bitmap != null) onVerifyProof(bitmap)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) cameraLauncher.launch(null)
    }

    LaunchedEffect(isLocked, reduceMotion) {
        if (reduceMotion) {
            glowAlpha.snapTo(0.25f)
        } else if (isLocked) {
            while (true) {
                glowAlpha.animateTo(0.75f, tween(1500, easing = FastOutSlowInEasing))
                glowAlpha.animateTo(0.25f, tween(1500, easing = FastOutSlowInEasing))
            }
        } else {
            glowAlpha.animateTo(0.25f, tween(300))
        }
    }

    LaunchedEffect(reduceMotion) {
        while (true) {
            now = System.currentTimeMillis()
            if (reduceMotion) {
                tickAlpha.snapTo(1f)
            } else {
                launch {
                    tickAlpha.snapTo(0.8f)
                    tickAlpha.animateTo(1f, tween(120))
                }
            }
            delay(1_000)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Header(
                title = if (state.discreetMode) "私人计时" else "betalocker",
                subtitle = "每天的规矩，和不太老实的奖励。",
            )
        }

        item {
            CountdownCard(
                remainingMillis = if (softwareOnly) {
                    if (state.bridgeTimerOwned) (state.lockedUntilMillis - now).coerceAtLeast(0L) else 0L
                } else state.remainingMillis(now),
                lockedUntilMillis = state.lockedUntilMillis,
                frozen = !softwareOnly && state.proofCheck != null,
                software = softwareOnly,
                softwareActive = isLocked,
                glowAlpha = glowAlpha.value,
                tickAlpha = tickAlpha.value,
                modifier = Modifier.tutorialTarget(TutorialTarget.Countdown, onTourTargetBounds),
            )
        }

        if (softwareOnly) item {
            SoftwareTimerControls(state, now, onLocalSoftwareTimer)
        } else item {
            LockControlCard(
                locked = isLocked,
                emergencyReady = state.emergencyAvailable(now),
                extraMinutes = state.pendingExtensionMinutes,
                onEmergency = onEmergency,
                onBeginLock = onBeginLock,
            )
        }

        if (!softwareOnly) item {
            ProofCheckCard(
                state = state,
                proofBusy = proofBusy,
                proofStatus = proofStatus,
                onStart = onStartProofCheck,
                onCapture = {
                    if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        cameraLauncher.launch(null)
                    } else {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                onPickGallery = { galleryLauncher.launch("image/*") },
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                GlassCard(modifier = Modifier.weight(1f), tier = 1) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Beta 点", color = Muted, fontSize = 13.sp)
                        Text(state.betaTokens.toString(), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                }
                GlassCard(modifier = Modifier.weight(1f), tier = 1) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("已完成", color = Muted, fontSize = 13.sp)
                        val activeTasks = state.tasks.filterNot { it.bridgeArchived }
                        Text("${activeTasks.count { it.completed }}/${activeTasks.size}", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item {
            Text(
                "今天的任务",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
            )
        }

        val dashboardTasks = state.tasks.filter { !it.completed && !it.bridgeArchived }.take(4)
        if (dashboardTasks.isEmpty()) {
            item {
                EmptyPanel("还没有任务。到任务页加几条。")
            }
        } else {
            items(dashboardTasks, key = { it.id }) { task ->
                TaskRow(task = task, onChecked = { checked -> onTaskChecked(task, checked) })
            }
        }

    }
}

@Composable
private fun SoftwareTimerControls(
    state: AppState, now: Long, submit: (LocalSoftwareTimerAction) -> BridgeDraftStatus,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val runtime = remember { BridgeSoftwareRuntime.status(context) }
    val active = state.lockedUntilMillis > now
    var minutes by remember { mutableStateOf("25") }
    val installedLimits = remember { BridgeTimerLimitStore.read(context) }
    var singleLimit by remember { mutableStateOf((installedLimits.perChangeSeconds / 60).toString()) }
    var sessionLimit by remember { mutableStateOf((installedLimits.perSessionSeconds / 60).toString()) }
    var editingLimits by remember { mutableStateOf(false) }

    var message by remember { mutableStateOf<String?>(null) }
    fun apply(action: LocalSoftwareTimerAction) {
        message = when (submit(action)) {
            BridgeDraftStatus.Saved -> if (action == LocalSoftwareTimerAction.Stop) "已在本机停止。" else "纯软件倒计时已启用。"
            BridgeDraftStatus.Stale -> "本机倒计时已变化，请重试。"
            else -> "当前配置或计时状态无法执行此动作。"
        }
    }

    GlassCard(modifier = Modifier.fillMaxWidth(), tier = 1) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(runtime.label)
            if (runtime == BridgeSoftwareStatus.Available) {
                when {
                    active && state.bridgeTimerOwned -> OutlinedButton(onClick = { apply(LocalSoftwareTimerAction.Stop) }) {
                        Text("离线停止倒计时")
                    }
                    active -> {
                        Text("检测到旧计时。只在确认它完全用于软件时接管。")
                        OutlinedButton(enabled = !state.strictMode && state.proofCheck == null,
                            onClick = { apply(LocalSoftwareTimerAction.Adopt) }) { Text("确认接管为纯软件倒计时") }
                    }
                    else -> {
                        val duration = minutes.toIntOrNull()
                        OutlinedTextField(value = minutes, onValueChange = { minutes = it.filter(Char::isDigit).take(4) },
                            singleLine = true, label = { Text("分钟（1–1440）") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Button(enabled = duration != null && duration in 1..1440 && !state.strictMode && state.proofCheck == null,
                            onClick = { apply(LocalSoftwareTimerAction.Start(checkNotNull(duration))) }) { Text("开始纯软件倒计时") }
                    }
                }
                if (state.bridgeTimerOwned) {
                    Text("本机计时版本 ${state.bridgeTimerRevision} · 本轮累计调整 ${state.bridgeTimerAdjustmentSeconds} 秒")
                }
                TextButton(onClick = { editingLimits = !editingLimits }) { Text("设置 Bridge 计时上限") }
                if (editingLimits) {
                    val one = singleLimit.toIntOrNull()
                    val total = sessionLimit.toIntOrNull()
                    val proposed = if (one != null && total != null) BridgeTimerLimits(one * 60, total * 60) else null
                    OutlinedTextField(singleLimit, { singleLimit = it.filter(Char::isDigit).take(2) },
                        label = { Text("单次上限（分钟，1–60）") }, singleLine = true)
                    OutlinedTextField(sessionLimit, { sessionLimit = it.filter(Char::isDigit).take(4) },
                        label = { Text("单轮累计上限（分钟，最多 1440）") }, singleLine = true)
                    TextButton(enabled = proposed?.valid() == true, onClick = {
                        if (proposed != null && BridgeTimerLimitStore.save(context, proposed)) {
                            editingLimits = false
                            message = "已保存本机上限。"
                        } else message = "无法保存本机上限。"
                    }) { Text("保存上限") }
                }
            }
            message?.let { Text(it) }
        }
    }
}

@Composable
private fun LockControlCard(
    locked: Boolean,
    emergencyReady: Boolean,
    extraMinutes: Int,
    onEmergency: () -> Unit,
    onBeginLock: (Int) -> Unit,
) {
    GlassCard(modifier = Modifier.fillMaxWidth(), tier = 1) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME) {
                LockBoxPanel(extraMinutes = extraMinutes, onBeginLock = onBeginLock)
            } else if (locked) {
                Text("锁定还没到点，不会连接锁盒。到点之后这里才会出现连接和打开。", color = Color.White, fontWeight = FontWeight.Bold)
                Text("紧急解锁三天一次。点下去立刻结束这次锁定，扣 20 Beta 点，下一次锁定加 24 小时。结束后才能连接锁盒取钥匙。", color = Muted, fontSize = 13.sp)
                Button(onClick = onEmergency, enabled = emergencyReady, modifier = Modifier.fillMaxWidth()) {
                    Text(if (emergencyReady) "紧急解锁" else "紧急解锁冷却中")
                }
            } else {
                LockBoxPanel(extraMinutes = extraMinutes, onBeginLock = onBeginLock)
            }
        }
    }
}

@Composable
private fun TasksScreen(
    state: AppState,
    strictActive: Boolean,
    validationBusy: Boolean,
    validationStatus: String?,
    onValidateMissions: () -> Unit,
    onAdd: (String) -> Unit,
    onClassify: (DailyTask, String?) -> Unit,
    onEdit: (DailyTask, String) -> Unit,
    onDelete: (DailyTask) -> Unit,
    onTaskChecked: (DailyTask, Boolean) -> Unit,
    onAskProof: (DailyTask, List<DatedShot>) -> Unit,
    onTourTargetBounds: (TutorialTarget, Rect) -> Unit,
) {
    var editorTask by remember { mutableStateOf<DailyTask?>(null) }
    var proofTask by remember { mutableStateOf<DailyTask?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var completingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val proofShots = remember { mutableStateListOf<DatedShot>() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val reduceMotion = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == 0
    fun addProofShots(incoming: List<DatedShot>) {
        incoming.forEach { shot ->
            if (proofShots.size >= 4) return
            proofShots.add(shot)
        }
    }
    val taskCamera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) addProofShots(listOf(DatedShot(bitmap, System.currentTimeMillis(), camera = true)))
    }
    val taskCameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) taskCamera.launch(null)
    }
    val taskGallery = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri -> loadDatedShot(context, uri) }
            }
            addProofShots(decoded)
        }
    }
    var showArchivedDrafts by remember { mutableStateOf(false) }
    val visibleTasks = state.tasks.filter { !it.bridgeArchived || showArchivedDrafts }.filter {
        !it.completed || it.id in completingIds ||
            it.validationStatus == MissionValidationStatus.Rejected ||
            it.validationStatus == MissionValidationStatus.Failed
    }
    val rejectedCount = state.tasks.count { it.validationStatus == MissionValidationStatus.Rejected }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "任务",
                    style = MaterialTheme.typography.headlineLarge,
                    color = Color.White,
                )
                Text(
                    "校验任务，拿到 Beta 点，再拿去抽。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Muted,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .tutorialTarget(TutorialTarget.MissionActions, onTourTargetBounds),
            ) {
                FilledTonalButton(
                    onClick = { showAdd = true },
                    enabled = !strictActive,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("添加")
                }
                Button(
                    onClick = onValidateMissions,
                    enabled = !validationBusy && state.tasks.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Ink),
                ) {
                    Text(if (validationBusy) "校验中..." else "校验")
                }
            }
            validationStatus?.let {
                StatusBanner(message = it, isLoading = validationBusy)
            }
            if (state.tasks.any { it.bridgeArchived }) {
                TextButton(onClick = { showArchivedDrafts = !showArchivedDrafts }) {
                    Text(if (showArchivedDrafts) "隐藏归档草稿" else "显示归档草稿")
                }
            }
            if (rejectedCount > 0) {
                Text(
                    "有 $rejectedCount 条任务被拒绝，先改掉才能去别的页面。",
                    color = Coral,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        if (visibleTasks.isEmpty()) {
            item { EmptyPanel("今天的任务板是空的。") }
        } else {
            items(visibleTasks, key = { it.id }) { task ->
                val completing = task.id in completingIds
                val failed = task.validationStatus == MissionValidationStatus.Failed
                val scale = remember(task.id) { Animatable(1f) }
                LaunchedEffect(task.completed) {
                    if (reduceMotion) {
                        scale.snapTo(1f)
                    } else if (task.completed) {
                        scale.animateTo(1.04f, tween(100))
                        scale.animateTo(1f, tween(100))
                    } else {
                        scale.snapTo(1f)
                    }
                }
                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            scaleX = scale.value
                            scaleY = scale.value
                        },
                    tier = 1,
                    backgroundColor = if (failed) CoralDim.copy(alpha = 0.10f) else null,
                    borderBrush = if (failed) Brush.linearGradient(listOf(CoralDim, CoralDim)) else null,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .width(3.dp)
                                .background(
                                    when (task.validationStatus) {
                                        MissionValidationStatus.Validated -> Mint
                                        MissionValidationStatus.Rejected -> Coral
                                        MissionValidationStatus.Failed -> Coral
                                        else -> Color.Transparent
                                    }
                                ),
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = (task.validationStatus == MissionValidationStatus.Validated && task.completed) || completing,
                                enabled = false,
                                onCheckedChange = {},
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        task.title,
                                        modifier = Modifier.weight(1f),
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textDecoration = if (completing) TextDecoration.LineThrough else null,
                                        color = if (completing) Muted else Color.White,
                                    )
                                    if (task.missionSource == MissionSource.Daily || task.missionSource == MissionSource.Ai) {
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = CyanDim,
                                        ) {
                                            Text(
                                                text = if (task.missionSource == MissionSource.Ai) "琉璃子" else "每日",
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Cyan,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                                if (failed) {
                                    Text(
                                        "昨天没完成",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Coral,
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    task.difficulty?.let { difficulty ->
                                        DifficultyChip(difficulty)
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Image(
                                            painter = painterResource(id = R.drawable.betacoin),
                                            contentDescription = "Beta 点",
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text("${task.rewardTokens}", color = Gold, fontSize = 13.sp)
                                    }
                                }
                                if (task.bridgeCategory != null) {
                                    val category = ordinaryCategories[task.bridgeCategory] ?: "未知分类"
                                    val schedule = if (task.bridgeSchedule == "once") "一次性" else "每日"
                                    Text("$category · $schedule", color = Muted, fontSize = 11.sp)
                                    task.bridgeDetails?.takeIf { it.isNotBlank() }?.let { Text(it, color = Muted, fontSize = 12.sp) }
                                    task.bridgeAcceptance?.takeIf { it.isNotBlank() }?.let { Text("完成标准：$it", color = Muted, fontSize = 12.sp) }
                                    task.bridgeDueAt?.let { Text("截止 $it", color = Muted, fontSize = 11.sp) }
                                }
                                if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME && !task.isBridgeDraft) {
                                    if (!strictActive && task.canClassifyOrdinaryTask() && !task.bridgeArchived) {
                                        var choose by remember(task.id, task.bridgeCategory) { mutableStateOf(false) }
                                        val label = ordinaryCategories[task.categoryForBridge()] ?: "待分类，暂不共享"
                                        TextButton(onClick = { choose = !choose }) { Text("Bridge · $label · 更改分类") }
                                        if (choose) {
                                            Text("仅限普通任务，分类后按已有授权共享。", fontSize = 11.sp)
                                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                                ordinaryCategories.forEach { (value, name) ->
                                                    TextButton(onClick = { choose = false; onClassify(task, value) }) { Text(name) }
                                                }
                                            }
                                            if (task.bridgeCategory != null) TextButton(onClick = {
                                                choose = false
                                                onClassify(task, null)
                                            }) { Text("恢复自动识别") }
                                        }
                                    } else {
                                        task.taskExclusion()?.let { Text("Bridge 仅本机 · ${it.label} · ${task.diagnosticTag()}", color = Muted, fontSize = 11.sp) }
                                    }
                                }
                                task.validationReason?.let {
                                    Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (task.isBridgeDraft) {
                                Text(when {
                                    task.bridgeArchived -> "已归档草稿"
                                    task.bridgeCategory != null -> "沙盒草稿 · 版本 ${task.bridgeRevision}"
                                    else -> "本机草稿"
                                }, color = Muted, fontSize = 11.sp)
                            } else if (task.bridgeArchived) {
                                Text("已归档", color = Muted, fontSize = 11.sp)
                            } else if (task.missionSource == MissionSource.Custom) {
                                IconButton(onClick = { editorTask = task }, enabled = !strictActive) {
                                    Icon(Icons.Filled.Edit, contentDescription = "修改")
                                }
                            }
                            if (!task.isBridgeDraft && !task.bridgeArchived && !task.completed && task.validationStatus == MissionValidationStatus.Validated) {
                                TextButton(onClick = {
                                    proofShots.clear()
                                    proofTask = task
                                }) { Text("请她验收") }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        TaskDialog(
            title = "添加任务",
            initialTask = null,
            onDismiss = { showAdd = false },
            onSave = { text ->
                onAdd(text)
                showAdd = false
            },
        )
    }

    proofTask?.let { task ->
        AlertDialog(
            onDismissRequest = { proofTask = null },
            title = { Text("交给她看") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("任务：${task.title}\n今天是 ${todayLabel()}。照片里要看见做完的证据，还要看见今天的日期，可以写在笔记上，或和日历、时钟拍在一起。相册照片的拍摄时间也必须是今天。一次最多四张。")
                    if (proofShots.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            proofShots.forEachIndexed { index, shot ->
                                Image(
                                    bitmap = shot.bitmap.asImageBitmap(),
                                    contentDescription = "第 ${index + 1} 张",
                                    modifier = Modifier.size(72.dp),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                        }
                        Text(
                            if (proofShots.size >= 4) "已经四张。" else "已选 ${proofShots.size} 张。",
                            color = Muted,
                            fontSize = 12.sp,
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { taskGallery.launch("image/*") }, enabled = proofShots.size < 4) { Text("相册") }
                    TextButton(
                        onClick = {
                            if (context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                taskCamera.launch(null)
                            } else {
                                taskCameraPermission.launch(android.Manifest.permission.CAMERA)
                            }
                        },
                        enabled = proofShots.size < 4,
                    ) { Text("拍照") }
                    TextButton(
                        onClick = {
                            val shots = proofShots.toList()
                            proofTask = null
                            if (shots.isNotEmpty()) onAskProof(task, shots)
                        },
                        enabled = proofShots.isNotEmpty(),
                    ) { Text("交给她") }
                }
            },
            dismissButton = { TextButton(onClick = { proofTask = null }) { Text("取消") } },
        )
    }

    editorTask?.let { task ->
        TaskDialog(
            title = "修改任务",
            initialTask = task,
            onDismiss = { editorTask = null },
            onSave = { text ->
                onEdit(task, text)
                editorTask = null
            },
        )
    }
}

@Composable
private fun GamblingScreen(
    state: AppState,
    reel: List<Prize>,
    opening: Boolean,
    pendingPrize: Prize?,
    spinToken: Long,
    skipToken: Long,
    onOpen: () -> Unit,
    onSkip: () -> Unit,
    onCaseSelected: (CaseType) -> Unit,
    onGambleResult: (GamblingResult) -> Unit,
    onTourTargetBounds: (TutorialTarget, Rect) -> Unit,
) {
    val prizes = state.casePrizes()
    var machine by remember { mutableStateOf(GamblingMachine.Case) }
    var oddsExpanded by remember { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("抽盒", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
        }

        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.tutorialTarget(TutorialTarget.GamblingChoices, onTourTargetBounds),
            ) {
                items(GamblingMachine.entries.toList()) { option ->
                    FilterChip(
                        selected = machine == option,
                        onClick = { machine = option },
                        // Let players move to another machine while the case reel finishes in the
                        // background instead of making the gambling screen feel frozen.
                        enabled = true,
                        label = { Text(option.title) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyanDim,
                            selectedLabelColor = Cyan,
                        ),
                    )
                }
            }
        }

        when (machine) {
            GamblingMachine.Case -> {
                item {
                    CaseMachineCard(
                        state = state,
                        prizes = prizes,
                        reel = reel,
                        opening = opening,
                        pendingPrize = pendingPrize,
                        spinToken = spinToken,
                        skipToken = skipToken,
                        onOpen = onOpen,
                        onSkip = onSkip,
                        onCaseSelected = onCaseSelected,
                    )
                }
                item {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { oddsExpanded = !oddsExpanded }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "概率",
                                style = MaterialTheme.typography.headlineSmall,
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                            )
                            Text(if (oddsExpanded) "收起 ▴" else "展开 ▾", color = Muted)
                        }
                        AnimatedVisibility(visible = oddsExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                prizes.forEach { prize ->
                                    PrizeOddsRow(prize, prizes)
                                }
                            }
                        }
                    }
                }
            }
            GamblingMachine.Roulette -> item {
                RouletteMachineCard(betaTokens = state.betaTokens, onResult = onGambleResult)
            }
            GamblingMachine.Tower -> item {
                TowerMachineCard(betaTokens = state.betaTokens, onResult = onGambleResult)
            }
            GamblingMachine.Drop -> item {
                LockDropMachineCard(betaTokens = state.betaTokens, onResult = onGambleResult)
            }
        }
    }
}

@DrawableRes
private fun caseChestDrawable(caseType: CaseType): Int = when (caseType) {
    CaseType.Pity -> R.drawable.chest_denial_transparent
    CaseType.Denial -> R.drawable.chest_extinction_transparent
    CaseType.Extinction -> R.drawable.chest_pity_transparent
}

private enum class CasePhase { Chest, Opening, Result }

@Composable
private fun ChestView(caseType: CaseType, isOpening: Boolean, modifier: Modifier = Modifier) {
    val scale by animateFloatAsState(
        targetValue = if (isOpening) 1.08f else 1f,
        animationSpec = tween(300, easing = FastOutSlowInEasing),
        label = "chestScale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (isOpening) 0f else 1f,
        animationSpec = tween(400, easing = FastOutSlowInEasing),
        label = "chestAlpha",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
            },
    ) {
        Image(
            painter = painterResource(id = caseChestDrawable(caseType)),
            contentDescription = caseType.title,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )

        if (!isOpening) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.85f)
                    .height(20.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color.Transparent,
                                Cyan.copy(alpha = 0.35f),
                                Color.Transparent,
                            )
                        )
                    )
                    .blur(12.dp),
            )
        }
    }
}

@Composable
private fun CaseMachineCard(
    state: AppState,
    prizes: List<Prize>,
    reel: List<Prize>,
    opening: Boolean,
    pendingPrize: Prize?,
    spinToken: Long,
    skipToken: Long,
    onOpen: () -> Unit,
    onSkip: () -> Unit,
    onCaseSelected: (CaseType) -> Unit,
) {
    var phase by remember { mutableStateOf(CasePhase.Chest) }

    LaunchedEffect(opening, pendingPrize) {
        phase = when {
            opening -> CasePhase.Opening
            pendingPrize != null && !opening -> CasePhase.Result
            else -> CasePhase.Chest
        }
    }

    GlassCard(
        tier = 2,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Casino, contentDescription = null, tint = Cyan, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(state.selectedCase.title, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    Text("${state.betaTokens} BetaTokens - cost $CaseCostTokens. ${state.selectedCase.subtitle}", color = Muted)
                }
            }

            // Keep the choice available after a result. Selecting a case clears
            // pendingPrize in the parent callback and takes the card back to Chest.
            AnimatedVisibility(
                visible = phase != CasePhase.Opening,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    CaseType.entries.forEach { case ->
                        FilterChip(
                            selected = state.selectedCase == case,
                            onClick = { onCaseSelected(case) },
                            enabled = !opening,
                            label = { Text(case.title.removeSuffix(" Case")) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CyanDim,
                                selectedLabelColor = Cyan,
                            ),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = phase == CasePhase.Chest,
                enter = fadeIn(tween(350)),
                exit = fadeOut(tween(400)) + shrinkVertically(tween(400)),
            ) {
                ChestView(
                    caseType = state.selectedCase,
                    isOpening = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp),
                )
            }

            AnimatedVisibility(
                visible = phase == CasePhase.Opening || phase == CasePhase.Result,
                enter = fadeIn(tween(400)) + expandVertically(tween(400)),
                exit = fadeOut(tween(300)) + shrinkVertically(tween(300)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AnimatedVisibility(visible = phase == CasePhase.Opening) {
                        ChestView(
                            caseType = state.selectedCase,
                            isOpening = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp),
                        )
                    }
                    ReelView(
                        reel = reel,
                        opening = opening,
                        spinToken = spinToken,
                        skipToken = skipToken,
                    )
                }
            }

            AnimatedVisibility(
                visible = phase == CasePhase.Result,
                enter = fadeIn(tween(400)) + expandVertically(),
                exit = fadeOut(),
            ) {
                pendingPrize?.let { OutcomePanel(it) }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                val insufficientTokens = state.betaTokens < CaseCostTokens
                Button(
                    enabled = !insufficientTokens && !opening,
                    onClick = onOpen,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = when (phase) {
                            CasePhase.Result -> Violet
                            else -> if (insufficientTokens) CoralDim else Cyan
                        },
                        contentColor = if (insufficientTokens) Color.White else Ink,
                        disabledContainerColor = if (insufficientTokens) CoralDim else Cyan,
                        disabledContentColor = if (insufficientTokens) Color.White else Ink,
                    ),
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            when {
                                opening -> "打开中..."
                                phase == CasePhase.Result -> "再开一次 · $CaseCostTokens"
                                insufficientTokens -> "还差 $CaseCostTokens 点"
                                else -> "开盒 · $CaseCostTokens"
                            }
                        )
                        if (!opening) {
                            Image(
                                painter = painterResource(id = R.drawable.betacoin),
                                contentDescription = "Beta 点",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
                AnimatedVisibility(opening) {
                    OutlinedButton(onClick = onSkip) {
                        Text("跳过")
                    }
                }
            }
        }
    }
}

@Composable
private fun MachineTile(
    machine: GamblingMachine,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .height(54.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .border(
                1.dp,
                if (selected) Cyan.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.08f),
                RoundedCornerShape(8.dp),
            ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) Color(0xFF223437) else Panel,
        ),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(machine.title, color = Color.White, fontWeight = FontWeight.Black, maxLines = 1, fontSize = 16.sp)
            Text(machine.subtitle, color = Muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RouletteMachineCard(betaTokens: Int, onResult: (GamblingResult) -> Unit) {
    val scope = rememberCoroutineScope()
    val rotation = remember { Animatable(0f) }
    val ballAngle = remember { Animatable(-PI.toFloat() / 2f) }
    var spinning by remember { mutableStateOf(false) }
    var pointerBounce by remember { mutableStateOf(false) }
    var lastNumber by remember { mutableStateOf<Int?>(null) }
    var colorBets by remember { mutableStateOf(setOf(RouletteBetColor.Black)) }
    var numberBets by remember { mutableStateOf(setOf(17)) }
    val pointerOffset by animateDpAsState(
        targetValue = if (pointerBounce) 6.dp else (-2).dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioHighBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        finishedListener = { pointerBounce = false },
        label = "pointerBounce",
    )
    val rouletteNumbers = listOf(0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10, 5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26)

    GlassCard(tier = 2, shape = RoundedCornerShape(20.dp)) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text("轮盘", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black)
                Text("选颜色和数字，猜中会叠加。每次 $RouletteCostTokens Beta 点。", color = Muted, fontSize = 13.sp)
            }
            BoxWithConstraints(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
                val wheelSize = maxWidth - 16.dp
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(wheelSize)) {
                    RouletteWheel(
                        rotation = rotation.value,
                        numbers = rouletteNumbers,
                        landedNumber = if (!spinning) lastNumber else null,
                        ballAngle = ballAngle.value,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Canvas(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .size(width = 14.dp, height = 22.dp)
                            .offset(y = pointerOffset),
                    ) {
                        val w = size.width
                        val h = size.height
                        val markerColor = if (!spinning && lastNumber != null) Cyan else Gold
                        val path = androidx.compose.ui.graphics.Path().apply {
                            moveTo(w / 2f, h)
                            lineTo(0f, 0f)
                            lineTo(w, 0f)
                            close()
                        }
                        drawPath(path, color = markerColor)
                        drawPath(
                            path,
                            color = Color.White.copy(alpha = 0.4f),
                            style = Stroke(width = 1.5f),
                        )
                        if (!spinning && lastNumber != null) {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(CyanGlow, Color.Transparent),
                                    radius = 24f,
                                    center = androidx.compose.ui.geometry.Offset(w / 2f, h),
                                ),
                                radius = 24f,
                                center = androidx.compose.ui.geometry.Offset(w / 2f, h),
                            )
                        }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                Text("押颜色", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    RouletteBetColor.entries.forEach { color ->
                        FilterChip(
                            selected = color in colorBets,
                            onClick = {
                                colorBets = if (color in colorBets) colorBets - color else colorBets + color
                            },
                            enabled = !spinning,
                            label = { Text(color.label) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Text("押数字", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                RouletteNumberTable(
                    selectedNumbers = numberBets,
                    enabled = !spinning,
                    onToggle = { number ->
                        numberBets = if (number in numberBets) numberBets - number else numberBets + number
                    },
                )
                Text(
                    "当前下注：${rouletteBetSummary(colorBets, numberBets)}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = {
                        colorBets = emptySet()
                        numberBets = emptySet()
                    },
                    enabled = !spinning && (colorBets.isNotEmpty() || numberBets.isNotEmpty()),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("清空下注", color = Coral)
                }
            }
            lastNumber?.let { number ->
                Text(
                    "上次结果：$number ${rouletteColorLabel(number)}",
                    color = if (rouletteBetWon(number, colorBets, numberBets)) Cyan else Coral,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
            Button(
                enabled = betaTokens >= RouletteCostTokens && !spinning && (colorBets.isNotEmpty() || numberBets.isNotEmpty()),
                onClick = {
                    spinning = true
                    val landedIndex = Random.nextInt(rouletteNumbers.size)
                    val landed = rouletteNumbers[landedIndex]
                    scope.launch {
                        val slice = (2f * PI.toFloat()) / rouletteNumbers.size
                        val currentAngle = rotation.value
                        val targetFinalAngle = -(landedIndex + 0.5f) * slice
                        var forwardDelta = positiveModulo(targetFinalAngle - currentAngle, 2f * PI.toFloat())
                        if (forwardDelta < 0.01f) forwardDelta += 2f * PI.toFloat()
                        val totalDelta = 5f * 2f * PI.toFloat() + forwardDelta
                        val ballSpins = 8f
                        val ballStartAngle = ballAngle.value
                        val ballTotalDelta = -(ballSpins * 2f * PI.toFloat())

                        launch {
                            rotation.animateTo(
                                currentAngle + totalDelta,
                                animationSpec = tween(4_500, easing = FastOutSlowInEasing),
                            )
                        }
                        launch {
                            ballAngle.animateTo(
                                ballStartAngle + ballTotalDelta,
                                animationSpec = tween(4_200, easing = FastOutSlowInEasing),
                            )
                            ballAngle.snapTo(-PI.toFloat() / 2f)
                            pointerBounce = true
                        }
                        delay(4_500)
                        spinning = false
                        lastNumber = landed
                        onResult(rouletteResult(landed, colorBets, numberBets))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
            ) {
                Text(
                    when {
                        betaTokens < RouletteCostTokens -> "还差 $RouletteCostTokens 点"
                        spinning -> "转动中..."
                        else -> "转动轮盘"
                    }
                )
            }
        }
    }
}

@Composable
private fun RouletteNumberTable(
    selectedNumbers: Set<Int>,
    enabled: Boolean,
    onToggle: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        val zeroSelected = 0 in selectedNumbers
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (zeroSelected) Gold else Color(0xFF159447).copy(alpha = 0.86f)
                )
                .border(
                    width = if (zeroSelected) 2.dp else 1.dp,
                    color = if (zeroSelected) Color.White else Color.White.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(6.dp),
                )
                .clickable(enabled = enabled) { onToggle(0) },
        ) {
            Text(
                text = "0",
                color = if (zeroSelected) Ink else Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Black,
            )
        }

        (1..36).toList().chunked(9).forEach { rowNumbers ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                rowNumbers.forEach { number ->
                    val selected = number in selectedNumbers
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(30.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(
                                when {
                                    selected -> Gold
                                    else -> rouletteNumberColor(number).copy(alpha = 0.86f)
                                }
                            )
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) Color.White else Color.White.copy(alpha = 0.10f),
                                shape = RoundedCornerShape(5.dp),
                            )
                            .clickable(enabled = enabled) { onToggle(number) },
                    ) {
                        Text(
                            text = number.toString(),
                            color = if (selected) Ink else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Black,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RouletteWheel(
    rotation: Float,
    numbers: List<Int>,
    landedNumber: Int? = null,
    ballAngle: Float = -PI.toFloat() / 2f,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val diameter = min(size.width, size.height)
        val topLeft = androidx.compose.ui.geometry.Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
        val arcSize = androidx.compose.ui.geometry.Size(diameter, diameter)
        val slice = (2f * PI.toFloat()) / numbers.size
        drawCircle(Color(0xFF1A1208), radius = diameter / 2f - 1f)
        drawCircle(Gold, radius = diameter / 2f - 1f, style = Stroke(width = 6f))
        drawCircle(Color(0xFF8A6B1F), radius = diameter / 2f - 18f, style = Stroke(width = 2f))

        numbers.forEachIndexed { index, number ->
            val startAngleRad = rotation + index * slice - PI.toFloat() / 2f
            val color = when {
                number == 0 -> Color(0xFF1A5C30)
                rouletteIsRed(number) -> Color(0xFF8B1A1A)
                else -> Color(0xFF111111)
            }
            drawArc(
                color = color,
                startAngle = Math.toDegrees(startAngleRad.toDouble()).toFloat(),
                sweepAngle = Math.toDegrees(slice.toDouble()).toFloat() - 0.4f,
                useCenter = true,
                topLeft = topLeft,
                size = arcSize,
            )
            drawArc(
                color = Gold.copy(alpha = 0.38f),
                startAngle = Math.toDegrees(startAngleRad.toDouble()).toFloat(),
                sweepAngle = Math.toDegrees(slice.toDouble()).toFloat() - 0.4f,
                useCenter = true,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = 0.8f),
            )
            if (number == landedNumber) {
                drawArc(
                    color = Color.White.copy(alpha = 0.30f),
                    startAngle = Math.toDegrees(startAngleRad.toDouble()).toFloat(),
                    sweepAngle = Math.toDegrees(slice.toDouble()).toFloat() - 0.4f,
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize,
                )
                drawArc(
                    color = Cyan.copy(alpha = 0.90f),
                    startAngle = Math.toDegrees(startAngleRad.toDouble()).toFloat(),
                    sweepAngle = Math.toDegrees(slice.toDouble()).toFloat() - 0.4f,
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 3f),
                )
            }

            val midAngle = startAngleRad + slice / 2f
            val labelRadius = diameter / 2f - 28f
            val lx = center.x + cos(midAngle.toDouble()).toFloat() * labelRadius
            val ly = center.y + sin(midAngle.toDouble()).toFloat() * labelRadius
            val textPaint = Paint().apply {
                this.color = android.graphics.Color.WHITE
                textSize = if (number == landedNumber) 16.sp.toPx() else 13.sp.toPx()
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isAntiAlias = true
                if (number == landedNumber) {
                    setShadowLayer(6f, 0f, 0f, android.graphics.Color.WHITE)
                }
            }
            drawContext.canvas.nativeCanvas.save()
            drawContext.canvas.nativeCanvas.translate(lx, ly)
            drawContext.canvas.nativeCanvas.rotate(Math.toDegrees((midAngle + PI.toFloat() / 2f).toDouble()).toFloat())
            drawContext.canvas.nativeCanvas.drawText(number.toString(), 0f, 0f, textPaint)
            drawContext.canvas.nativeCanvas.restore()
        }

        drawCircle(color = Ink, radius = diameter * 0.17f)
        drawCircle(color = Gold, radius = diameter * 0.18f, style = Stroke(width = 4f))

        val ballRadius = diameter * 0.41f
        val bx = center.x + cos(ballAngle.toDouble()).toFloat() * ballRadius
        val by = center.y + sin(ballAngle.toDouble()).toFloat() * ballRadius
        drawCircle(
            color = Color.Black.copy(alpha = 0.45f),
            radius = 9f,
            center = androidx.compose.ui.geometry.Offset(bx + 2f, by + 2f),
        )
        drawCircle(
            color = Color.White,
            radius = 8f,
            center = androidx.compose.ui.geometry.Offset(bx, by),
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.8f),
            radius = 3f,
            center = androidx.compose.ui.geometry.Offset(bx - 2f, by - 2f),
        )
    }
}

@Composable
private fun TowerMachineCard(betaTokens: Int, onResult: (GamblingResult) -> Unit) {
    var active by remember { mutableStateOf(false) }
    var floor by remember { mutableStateOf(0) }
    var collapsed by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf<Map<Int, Int>>(emptyMap()) }
    val floors = 8
    val columns = 4
    val multipliers = listOf(1.27, 1.60, 2.03, 2.57, 3.26, 4.13, 5.23, 6.63)

    fun resetTower() {
        active = true
        floor = 0
        collapsed = false
        revealed = emptyMap()
    }

    GlassCard(tier = 2, shape = RoundedCornerShape(20.dp)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("锁塔", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black)
                    Text("往上爬，收手，或者塌掉。每次 $TowerCostTokens Beta 点。", color = Muted, fontSize = 13.sp)
                }
                Text(
                    if (floor > 0) towerRewardLabel(floor, multipliers[floor - 1]) else "--",
                    color = Gold,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Black,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                (floors - 1 downTo 0).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${row + 1}", color = Muted, fontSize = 11.sp, modifier = Modifier.width(18.dp))
                        repeat(columns) { col ->
                            val isPicked = revealed[row] == col
                            val isCurrent = active && row == floor && !collapsed
                            val safeTint = if (isPicked) Color(0xFF14532D) else PanelAlt
                            val bg = when {
                                collapsed && isPicked && row == floor -> Color(0xFF7F1D1D)
                                isPicked -> safeTint
                                isCurrent -> Color(0xFF213840)
                                else -> PanelAlt.copy(alpha = 0.7f)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(31.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(bg)
                                    .border(
                                        1.dp,
                                        when {
                                            collapsed && isPicked && row == floor -> Coral
                                            isPicked -> Gold
                                            isCurrent -> Cyan.copy(alpha = 0.5f)
                                            else -> Color.Transparent
                                        },
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable(enabled = isCurrent) {
                                        val hitCollapse = Random.nextInt(columns) == 0
                                        revealed = revealed + (row to col)
                                        if (hitCollapse) {
                                            active = false
                                            collapsed = true
                                            onResult(towerCollapseResult(row + 1))
                                        } else if (row == floors - 1) {
                                            active = false
                                            onResult(towerCashoutResult(row + 1, multipliers[row]))
                                        } else {
                                            floor += 1
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    when {
                                        collapsed && isPicked && row == floor -> "塌"
                                        isPicked -> "过"
                                        else -> ""
                                    },
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                        Text("${multipliers[row]}x", color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(38.dp))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { resetTower() },
                    enabled = !active && betaTokens >= TowerCostTokens,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Ink),
                ) { Text(if (betaTokens >= TowerCostTokens) "开始爬" else "还差 $TowerCostTokens 点") }
                Button(
                    onClick = {
                        if (floor > 0) {
                            active = false
                            onResult(towerCashoutResult(floor, multipliers[floor - 1]))
                        }
                    },
                    enabled = active && floor > 0,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
                ) { Text("收手") }
            }
        }
    }
}

@Composable
private fun LockDropMachineCard(betaTokens: Int, onResult: (GamblingResult) -> Unit) {
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    var dropping by remember { mutableStateOf(false) }
    var risk by remember { mutableStateOf(DropRisk.Mid) }
    var targetSlot by remember { mutableStateOf(6) }
    val slots = dropSlots(risk)

    GlassCard(tier = 2, shape = RoundedCornerShape(20.dp)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.fillMaxWidth()) {
                Text("落锁", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black)
                Text("看时间落在哪一格。每次 $DropCostTokens Beta 点。", color = Muted, fontSize = 13.sp)
            }
            Box(modifier = Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
                LockDropBoard(slots = slots, progress = progress.value, targetSlot = targetSlot)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                DropRisk.entries.forEach { option ->
                    FilterChip(
                        selected = risk == option,
                        onClick = { risk = option },
                        enabled = !dropping,
                        label = { Text(option.title) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Button(
                enabled = !dropping && betaTokens >= DropCostTokens,
                onClick = {
                    dropping = true
                    targetSlot = weightedDropSlot(slots)
                    scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, animationSpec = tween(2_800, easing = FastOutSlowInEasing))
                        dropping = false
                        onResult(slots[targetSlot].toGamblingResult())
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Ink),
            ) {
                Text(
                    when {
                        betaTokens < DropCostTokens -> "还差 $DropCostTokens 点"
                        dropping -> "落下中..."
                        else -> "抛球"
                    }
                )
            }
        }
    }
}

private data class DropSlot(val label: String, val minutesDelta: Int, val weight: Int, val color: Color)

@Composable
private fun LockDropBoard(slots: List<DropSlot>, progress: Float, targetSlot: Int) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val boardWidth = size.width
        val boardHeight = size.height
        val rows = 10
        for (row in 0 until rows) {
            val count = row + 4
            val y = 36f + row * ((boardHeight - 120f) / rows)
            repeat(count) { index ->
                val x = boardWidth * (index + 1f) / (count + 1f)
                drawCircle(Color.White.copy(alpha = 0.72f), radius = 4.5f, center = androidx.compose.ui.geometry.Offset(x, y))
                drawCircle(Cyan.copy(alpha = 0.24f), radius = 8f, center = androidx.compose.ui.geometry.Offset(x, y), style = Stroke(width = 1.4f))
            }
        }
        val slotWidth = boardWidth / slots.size
        slots.forEachIndexed { index, slot ->
            val slotLeft = index * slotWidth + 2f
            val slotTop = boardHeight - 54f
            val slotRight = slotLeft + slotWidth - 4f
            val slotBottom = slotTop + 36f

            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(slot.color.copy(alpha = 0.55f), slot.color),
                    startY = slotTop,
                    endY = slotBottom,
                ),
                topLeft = androidx.compose.ui.geometry.Offset(slotLeft, slotTop),
                size = androidx.compose.ui.geometry.Size(slotWidth - 4f, 36f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f, 8f),
            )
            drawRoundRect(
                color = Color.White.copy(alpha = 0.18f),
                topLeft = androidx.compose.ui.geometry.Offset(slotLeft, slotTop),
                size = androidx.compose.ui.geometry.Size(slotWidth - 4f, 36f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f, 8f),
                style = Stroke(width = 1.2f),
            )
        }
        val labelPaint = android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE
            textSize = 11.sp.toPx()
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD
            )
            isAntiAlias = true
            setShadowLayer(4f, 0f, 1f, android.graphics.Color.BLACK)
        }

        slots.forEachIndexed { index, slot ->
            val slotCenterX = index * slotWidth + slotWidth / 2f
            val slotCenterY = boardHeight - 54f + 22f
            drawContext.canvas.nativeCanvas.drawText(
                slot.label,
                slotCenterX,
                slotCenterY,
                labelPaint,
            )
        }
        if (progress >= 0.95f) {
            val highlightLeft = targetSlot * slotWidth + 1f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.22f),
                topLeft = androidx.compose.ui.geometry.Offset(highlightLeft, boardHeight - 55f),
                size = androidx.compose.ui.geometry.Size(slotWidth - 2f, 38f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(9f, 9f),
                style = Stroke(width = 2.5f),
            )
        }
        val wave = sin(progress * PI * 8).toFloat()
        val targetX = slotWidth * targetSlot + slotWidth / 2f
        val startX = boardWidth / 2f
        val x = startX + (targetX - startX) * progress + wave * (1f - progress) * 28f
        val y = 18f + (boardHeight - 92f) * progress
        drawCircle(Gold.copy(alpha = 0.32f), radius = 17f, center = androidx.compose.ui.geometry.Offset(x, y))
        drawCircle(Color.White, radius = 10f, center = androidx.compose.ui.geometry.Offset(x, y))
        drawCircle(Gold, radius = 10f, center = androidx.compose.ui.geometry.Offset(x, y), style = Stroke(width = 3f))
    }
}

@Composable
private fun ResultModal(title: String, body: String, color: Color, dismissible: Boolean, onDismiss: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable { if (dismissible) onDismiss() },
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF3A1016)),
            shape = RoundedCornerShape(8.dp),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(title, color = color, fontSize = 32.sp, fontWeight = FontWeight.Black)
                Text(body, color = Color.White, fontSize = 15.sp)
                if (dismissible) {
                    TextButton(onClick = onDismiss) {
                        Text("关闭")
                    }
                }
            }
        }
    }
}

@Composable
private fun GamblingResultModal(
    result: GamblingResult,
    attempt: Int,
    onAccept: () -> Unit,
    onDouble: () -> Unit,
) {
    val deltaColor = if (result.minutesDelta <= 0) Cyan else Coral
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.68f))
            .clickable { },
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF171018)),
            shape = RoundedCornerShape(8.dp),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(result.title, color = deltaColor, fontSize = 26.sp, fontWeight = FontWeight.Black)
                Text(result.detail, color = Muted, fontSize = 14.sp)
                Text(gamblingDeltaLabel(result.minutesDelta), color = deltaColor, fontSize = 34.sp, fontWeight = FontWeight.Black)
                if (result.minutesDelta < 0) {
                    Text(
                        if (attempt >= 4) "最后一次。再按就没有退路了。"
                        else "收下这次减少，或者再赌一把。",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = onAccept, modifier = Modifier.weight(1f)) {
                            Text("收下")
                        }
                        Button(
                            onClick = onDouble,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Coral, contentColor = Color.White),
                        ) {
                            Text("再赌")
                        }
                    }
                } else {
                    Button(
                        onClick = onAccept,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Coral, contentColor = Color.White),
                    ) {
                        Text("生效")
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryScreen(history: List<HistoryEntry>) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Header("记录", "每次决定都会留下一条。") }
        if (history.isEmpty()) {
            item { EmptyPanel("还没有记录。") }
        } else {
            items(history, key = { it.id }) { entry ->
                HistoryRow(entry)
            }
        }
    }
}

@Composable
private fun ProofHistoryPanel(logs: List<ProofLog>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (logs.isEmpty()) {
            EmptyPanel("还没有证明记录。")
        } else {
            logs.take(6).forEach { log ->
                ProofLogRow(log)
            }
        }
    }
}

@Composable
private fun ProofLogRow(log: ProofLog) {
    Card(
        colors = CardDefaults.cardColors(containerColor = PanelAlt),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(if (log.passed) Cyan.copy(alpha = 0.18f) else Coral.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (log.passed) "过" else "没过", color = if (log.passed) Cyan else Coral, fontWeight = FontWeight.Black, fontSize = 11.sp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "${if (log.passed) "通过" else "没通过"} · 数字 ${log.code}",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "把握 ${(log.confidence * 100).roundToInt()}%。${log.reason}",
                    color = Muted,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (log.penaltyMinutes > 0) {
                    Text("已加时 ${formatPenaltyLabel(log.penaltyMinutes)}", color = Coral, fontSize = 12.sp)
                }
            }
            Text(formatShortDate(log.timestampMillis), color = Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun GrokLoginPanel(linked: Boolean, onLinked: (Boolean) -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var status by remember { mutableStateOf(if (linked) "已登录 Grok 订阅。" else "还没有登录。批准后，照片和任务都走你的订阅额度。") }
    var pending by remember { mutableStateOf<GrokSubscription.DeviceLogin?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(pending?.deviceCode) {
        val login = pending ?: return@LaunchedEffect
        while (true) {
            delay(login.intervalMs)
            val outcome = runCatching { withContext(Dispatchers.IO) { GrokSubscription.pollLogin(context, login.deviceCode) } }
            outcome.onFailure {
                status = it.message ?: "登录失败。"
                pending = null
                return@LaunchedEffect
            }
            when (outcome.getOrNull()) {
                "linked" -> {
                    onLinked(true)
                    status = "已登录。之后的照片和任务走 Grok 订阅。"
                    pending = null
                    return@LaunchedEffect
                }
                "denied" -> {
                    status = "这次登录被拒绝了。"
                    pending = null
                    return@LaunchedEffect
                }
                "expired" -> {
                    status = "登录码过期了。再点一次。"
                    pending = null
                    return@LaunchedEffect
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(status, color = Muted, fontSize = 13.sp)
        pending?.let { login ->
            Text(login.userCode, color = Color.White, fontWeight = FontWeight.Black, fontSize = 28.sp, fontFamily = FontFamily.Monospace)
            TextButton(onClick = { runCatching { uriHandler.openUri(login.verificationUri) } }) {
                Text("打开确认页")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy && pending == null,
                onClick = {
                    busy = true
                    status = "正在申请登录码。"
                    scope.launch {
                        val login = runCatching { withContext(Dispatchers.IO) { GrokSubscription.startLogin() } }
                        busy = false
                        login.onSuccess {
                            pending = it
                            status = "用 Grok 账号批准这组码。批准后这一页会自己完成登录。"
                        }.onFailure {
                            status = it.message ?: "登录没有开始。"
                        }
                    }
                },
            ) { Text(if (linked) "重新登录" else "登录 Grok") }
            if (linked) {
                OutlinedButton(onClick = {
                    GrokSubscription.logout(context)
                    pending = null
                    onLinked(false)
                    status = "已退出 Grok。"
                }) { Text("退出") }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    state: AppState,
    strictActive: Boolean,
    tourActive: Boolean,
    onDiscreetMode: (Boolean) -> Unit,
    onStrictMode: (Boolean) -> Unit,
    onGeminiKey: (String) -> Unit,
    onAiProvider: (String) -> Unit,
    onProofSubject: (String) -> Unit,
    onGrokLinked: (Boolean) -> Unit,
    onGrokModel: (String) -> Unit,
    onChatGptLinked: (Boolean) -> Unit,
    onChatGptSelection: (String, String) -> Unit,
    onChatGptConfirmed: (Boolean) -> Unit,
    onProofChecksEnabled: (Boolean) -> Unit,
    onProofChance: (Int) -> Unit,
    onProofQuietStart: (Int) -> Unit,
    onProofQuietEnd: (Int) -> Unit,
    onProofFailurePenalty: (Int) -> Unit,
    onStartProofCheck: () -> Unit,
    onResetDaily: () -> Unit,
    onClearHistory: () -> Unit,
    onResetLock: () -> Unit,
    onReplayTutorial: () -> Unit,
    onTourTargetBounds: (TutorialTarget, Rect) -> Unit,
    onOpenCharacter: () -> Unit,
    onOpenChatMemory: () -> Unit,
    onCreateBridgeDraft: (BridgeDraftRequest, () -> Boolean) -> BridgeDraftResult,
    onOpenTasks: () -> Unit,
) {
    var showBridgeSimulator by remember { mutableStateOf(false) }
    var showApiDialog by remember { mutableStateOf(false) }
    var showResetLockDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(tourActive) {
        if (tourActive) {
            listState.animateScrollToItem(3)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { Header("设置", "都存在这部手机上。") }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                SettingsRow(
                    title = "琉璃子",
                    subtitle = "改人格、技能、处罚、奖励、规矩和生图。",
                    trailing = {
                        TextButton(onClick = onOpenCharacter) { Text("打开") }
                    },
                )
                SettingsRow(
                    title = "聊天记忆",
                    subtitle = "核对 AI 建议，编辑重要记忆和聊天摘要。",
                    trailing = {
                        TextButton(onClick = onOpenChatMemory) { Text("打开") }
                    },
                )
            }
        }
        item {
            SettingsRow(
                title = "低调模式",
                subtitle = "首页标题改成更普通的字。",
                trailing = {
                    Switch(checked = state.discreetMode, onCheckedChange = onDiscreetMode)
                },
            )
        }
        item {
            SettingsRow(
                title = "严格模式",
                subtitle = if (strictActive) {
                    "已开启：不能改任务、不能重置、不能清记录。"
                } else {
                    "开启后，规则和会清掉数据的操作都会冻住。"
                },
                trailing = {
                    Switch(checked = state.strictMode, onCheckedChange = onStrictMode)
                },
            )
        }
        item {
            SectionTitle("AI")
            Card(
                colors = CardDefaults.cardColors(containerColor = Panel),
                shape = RoundedCornerShape(8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("用哪一个模型看照片和任务", color = Muted, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.aiProvider == "grok",
                            onClick = { onAiProvider("grok") },
                            label = { Text("Grok 订阅") },
                        )
                        FilterChip(
                            selected = state.aiProvider == "chatgpt",
                            onClick = { onAiProvider("chatgpt") },
                            label = { Text("ChatGPT 订阅") },
                        )
                        FilterChip(
                            selected = state.aiProvider == "gemini",
                            onClick = { onAiProvider("gemini") },
                            label = { Text("Gemini") },
                        )
                    }
                    if (state.aiProvider == "grok") {
                        GrokLoginPanel(linked = state.grokLinked, onLinked = onGrokLinked)
                        Text("模型", color = Muted, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GrokModels.forEach { model ->
                                FilterChip(
                                    selected = state.grokModel == model,
                                    onClick = { onGrokModel(model) },
                                    label = { Text(model) },
                                )
                            }
                        }
                        Text("这条订阅通道没有单独的思考强度开关，用的是默认强度。", color = Muted, fontSize = 12.sp)
                    }
                    if (state.aiProvider == "chatgpt") {
                        ChatGptLoginPanel(
                            linked = state.chatGptLinked,
                            model = state.chatGptModel,
                            effort = state.chatGptEffort,
                            onLinked = onChatGptLinked,
                            onSelection = onChatGptSelection,
                            onConfirmed = onChatGptConfirmed,
                        )
                    }
                    if (!BuildConfig.BRIDGE_SOFTWARE_RUNTIME) {
                    Text("证明照片看什么", color = Muted, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProofSubject.entries.forEach { subject ->
                            FilterChip(
                                selected = ProofSubject.fromStorage(state.proofSubject) == subject,
                                onClick = { onProofSubject(subject.storage) },
                                label = { Text(subject.label) },
                            )
                        }
                    }
                    }
                }
            }
        }
        item {
            SectionTitle(if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME) "模型密钥" else "证明检查")
            Card(
                modifier = Modifier.tutorialTarget(TutorialTarget.GeminiSetup, onTourTargetBounds),
                colors = CardDefaults.cardColors(containerColor = Panel),
                shape = RoundedCornerShape(8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { showApiDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val hasKey = state.geminiApiKey.isNotBlank()
                        Icon(
                            if (hasKey) Icons.Filled.CheckCircle else Icons.Filled.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(if (hasKey) "Gemini 密钥已填写" else "填写 Gemini 密钥")
                    }
                    if (!BuildConfig.BRIDGE_SOFTWARE_RUNTIME) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("随机证明检查", color = Color.White, fontWeight = FontWeight.Bold)
                            Text("每小时 ${state.proofChancePercentPerHour}% 的概率。安静时段 ${hourLabel(state.proofQuietStartHour)}-${hourLabel(state.proofQuietEndHour)}。", color = Muted, fontSize = 13.sp)
                        }
                        Switch(checked = state.proofChecksEnabled, onCheckedChange = onProofChecksEnabled)
                    }
                    OutlinedTextField(
                        value = state.proofChancePercentPerHour.toString(),
                        onValueChange = { value -> onProofChance(value.filter { it.isDigit() }.take(3).toIntOrNull()?.coerceIn(0, 100) ?: 0) },
                        label = { Text("每小时概率") },
                        suffix = { Text("%") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = state.proofQuietStartHour.toString(),
                            onValueChange = { value -> onProofQuietStart(value.filter { it.isDigit() }.take(2).toIntOrNull()?.coerceIn(0, 23) ?: 0) },
                            label = { Text("安静开始") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = state.proofQuietEndHour.toString(),
                            onValueChange = { value -> onProofQuietEnd(value.filter { it.isDigit() }.take(2).toIntOrNull()?.coerceIn(0, 23) ?: 0) },
                            label = { Text("安静结束") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("证明失败加时", color = Color.White, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(0, 30, 60, 1.daysMinutes).forEach { minutes ->
                                FilterChip(
                                    selected = state.proofFailurePenaltyMinutes == minutes,
                                    onClick = { onProofFailurePenalty(minutes) },
                                    label = { Text(if (minutes == 0) "不加" else "+${formatPenaltyLabel(minutes)}") },
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = onStartProofCheck,
                        enabled = state.lockedUntilMillis > System.currentTimeMillis() && state.proofCheck == null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("现在开始一次检查")
                    }
                    }
                }
            }
        }
        item {
            SectionTitle("证明记录")
            ProofHistoryPanel(state.proofHistory)
        }
        item {
            SettingsRow(
                title = "引导",
                subtitle = "再看一次引导。",
                trailing = {
                    OutlinedButton(onClick = onReplayTutorial) {
                        Text("重看")
                    }
                }
            )
        }
        if (BuildConfig.DEBUG) item {
            SettingsRow(
                title = "ProjectBeta Bridge",
                subtitle = "同步、业务授权与操作记录",
                trailing = { TextButton(onClick = { showBridgeSimulator = true }) { Text("打开") } },
            )
        }
        item {
            val cageResetEnabled = !BuildConfig.BRIDGE_SOFTWARE_RUNTIME && !strictActive
            SettingsRow(
                title = "锁定倒计时",
                subtitle = "把锁定倒计时清成未锁定。",
                trailing = {
                    OutlinedButton(
                        onClick = { if (cageResetEnabled) showResetLockDialog = true },
                        enabled = cageResetEnabled,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Coral),
                        border = BorderStroke(
                            1.dp,
                            Coral.copy(alpha = if (cageResetEnabled) 0.55f else 0.25f),
                        ),
                    ) {
                        Text("重置")
                    }
                },
            )
        }
        item {
            val dailyResetEnabled = !strictActive
            SettingsRow(
                title = "每日重置",
                subtitle = "清掉今天已经打勾的任务。",
                trailing = {
                    OutlinedButton(
                        onClick = onResetDaily,
                        enabled = dailyResetEnabled,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Coral),
                        border = BorderStroke(
                            1.dp,
                            Coral.copy(alpha = if (dailyResetEnabled) 0.55f else 0.25f),
                        ),
                    ) {
                        Text("重置")
                    }
                },
            )
        }
        item {
            SettingsRow(
                title = "记录",
                subtitle = "清掉这部手机上的任务和抽盒记录。",
                trailing = {
                    OutlinedButton(onClick = onClearHistory, enabled = !strictActive) {
                        Text("清空")
                    }
                },
            )
        }
    }

    if (showBridgeSimulator) BridgeSimulatorDialog(onCreateBridgeDraft, onOpenTasks) { showBridgeSimulator = false }

    if (showApiDialog) {
        var draftKey by remember { mutableStateOf(state.geminiApiKey) }
        AlertDialog(
            onDismissRequest = { showApiDialog = false },
            title = { Text("Gemini 密钥") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "只存在这部手机上，用来校验任务和看证明照片。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    OutlinedTextField(
                        value = draftKey,
                        onValueChange = { draftKey = it },
                        label = { Text("密钥") },
                        placeholder = { Text("AIza...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "自动依次使用：gemini-3.6-flash → 3.5-flash → 3.5-flash-lite → 3.1-flash → 3.1-flash-lite",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted.copy(alpha = 0.7f),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onGeminiKey(draftKey.trim())
                    showApiDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showApiDialog = false }) { Text("取消") }
            },
        )
    }

    if (!BuildConfig.BRIDGE_SOFTWARE_RUNTIME && showResetLockDialog) {
        AlertDialog(
            onDismissRequest = { showResetLockDialog = false },
            title = { Text("重置锁定倒计时？") },
            text = {
                Text("这一步不能撤销。想清楚再清掉现在的锁定。")
            },
            confirmButton = {
                HoldToResetButton(
                    onComplete = {
                        if (!strictActive) onResetLock()
                        showResetLockDialog = false
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { showResetLockDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun HoldToResetButton(onComplete: () -> Unit) {
    var isHolding by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var completed by remember { mutableStateOf(false) }
    val latestOnComplete by rememberUpdatedState(onComplete)

    LaunchedEffect(isHolding) {
        if (!isHolding || completed) {
            if (!isHolding && !completed) progress = 0f
            return@LaunchedEffect
        }

        val startedAt = SystemClock.elapsedRealtime()
        while (isHolding && !completed) {
            progress = (
                (SystemClock.elapsedRealtime() - startedAt) / 4_000L.toFloat()
            ).coerceIn(0f, 1f)
            if (progress >= 1f) {
                progress = 1f
                completed = true
                isHolding = false
                return@LaunchedEffect
            }
            delay(16L)
        }
    }

    LaunchedEffect(completed) {
        if (!completed) return@LaunchedEffect
        delay(450L)
        latestOnComplete()
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(CoralDim)
            .pointerInput(completed) {
                detectTapGestures(
                    onPress = {
                        if (!completed) {
                            isHolding = true
                            tryAwaitRelease()
                            isHolding = false
                        }
                    },
                )
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(progress)
                .background(Coral),
        )
        Text(
            text = when {
                completed -> "已重置"
                progress > 0f -> "继续按住..."
                else -> "按住 4 秒重置"
            },
            modifier = Modifier.align(Alignment.Center),
            color = Color.White,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun Header(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
        Text(subtitle, color = Muted, fontSize = 15.sp)
    }
}

@Composable
private fun CountdownCard(
    remainingMillis: Long,
    lockedUntilMillis: Long,
    frozen: Boolean,
    software: Boolean = false,
    softwareActive: Boolean = false,
    glowAlpha: Float = 0.25f,
    tickAlpha: Float = 1f,
    modifier: Modifier = Modifier,
) {
    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                drawRoundRect(
                    color = CyanGlow.copy(alpha = glowAlpha),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx()),
                    style = Stroke(width = 8.dp.toPx()),
                )
            },
        tier = 2,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Cyan.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (software) Icons.Filled.Schedule else Icons.Filled.Lock, contentDescription = null, tint = Cyan)
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(if (software) "纯软件倒计时" else "锁定倒计时", color = Muted, fontSize = 13.sp)
                    val deadline = if (software && !softwareActive) "未运行" else formatDateTime(lockedUntilMillis)
                    Text(deadline, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
            val totalSeconds = remainingMillis / 1_000
            val days = totalSeconds / 86_400
            val hours = (totalSeconds % 86_400) / 3_600
            val minutes = (totalSeconds % 3_600) / 60
            val seconds = totalSeconds % 60
            if (days > 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { alpha = tickAlpha },
                    verticalArrangement = Arrangement.spacedBy((-4).dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "${days}天",
                            color = Cyan,
                            fontWeight = FontWeight.Black,
                            fontSize = 44.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = "${hours}时",
                            color = Cyan,
                            fontWeight = FontWeight.Black,
                            fontSize = 44.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Text(
                        text = "%02d分 %02d秒".format(minutes, seconds),
                        color = Cyan.copy(alpha = 0.65f),
                        fontWeight = FontWeight.Medium,
                        fontSize = 22.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            } else {
                Text(
                    text = "%02d:%02d:%02d".format(hours, minutes, seconds),
                    color = Cyan,
                    fontWeight = FontWeight.Black,
                    fontSize = 52.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { alpha = tickAlpha },
                )
            }
            Text(
                text = when {
                    frozen -> "证明通过之前先冻住。"
                    remainingMillis == 0L -> "还没有锁定。"
                    else -> "剩余锁定时间。"
                },
                color = Muted,
                fontStyle = if (remainingMillis == 0L && !frozen) FontStyle.Italic else FontStyle.Normal,
            )
        }
    }
}

@Composable
private fun ProofCheckCard(
    state: AppState,
    proofBusy: Boolean,
    proofStatus: String?,
    onStart: () -> Unit,
    onCapture: () -> Unit,
    onPickGallery: () -> Unit,
) {
    val proof = state.proofCheck
    GlassCard(
        tier = 1,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("证明检查", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(
                        if (proof == null) {
                            "随机检查会先冻住倒计时，直到照片通过。"
                        } else {
                            "数字 ${proof.code}。写在纸上，或显示在另一块屏幕上，拍进照片里。"
                        },
                        color = Muted,
                        fontSize = 13.sp,
                    )
                }
                Switch(checked = state.proofChecksEnabled, onCheckedChange = null, enabled = false)
            }

            proofStatus?.let {
                Text(it, color = if (it.startsWith("通过")) Cyan else Coral, fontSize = 13.sp)
            }
            proof?.lastMessage?.let {
                Text("上次原因：$it", color = Muted, fontSize = 12.sp)
            }

            if (proof == null) {
                AnimatedVisibility(visible = state.proofChecksEnabled) {
                    OutlinedButton(
                        onClick = onStart,
                        enabled = state.lockedUntilMillis > System.currentTimeMillis(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("开始一次检查")
                    }
                }
            } else {
                    Button(
                    onClick = onCapture,
                    enabled = !proofBusy && state.canAskAi(),
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Ink),
                ) {
                    Text(if (proofBusy) "正在看..." else "拍照")
                }
                OutlinedButton(
                    onClick = onPickGallery,
                    enabled = !proofBusy && state.canAskAi(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("从相册选择")
                }
                if (!state.canAskAi()) {
                    Text(state.aiMissingMessage(), color = Coral, fontSize = 13.sp)
                } else {
                    val subjectHint = if (ProofSubject.fromStorage(state.proofSubject) == ProofSubject.CAGE) {
                        "拍摄已经戴好并锁上的装置，验证码必须出现在照片里。"
                    } else {
                        "拍摄关好的锁盒，钥匙要在盒子里，验证码必须出现在照片里。"
                    }
                    Text(subjectHint, color = Muted, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun StatPill(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = PanelAlt),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(label, color = Muted, fontSize = 13.sp)
            Text(value, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun TimeButton(label: String, minutes: Int, modifier: Modifier, onManualTime: (Int, String) -> Unit) {
    FilledTonalButton(
        onClick = { onManualTime(minutes, label) },
        modifier = modifier,
    ) {
        Icon(if (minutes >= 0) Icons.Filled.Add else Icons.Filled.Remove, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, maxLines = 1)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        color = Color.White,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun TaskRow(task: DailyTask, onChecked: (Boolean) -> Unit) {
    val failed = task.validationStatus == MissionValidationStatus.Failed
    Card(
        modifier = Modifier.border(
            width = 1.dp,
            color = if (failed) CoralDim else Color.Transparent,
            shape = RoundedCornerShape(8.dp),
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (failed) CoralDim.copy(alpha = 0.10f) else Panel,
        ),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(3.dp)
                    .background(if (failed) Coral else Color.Transparent),
            )
            Checkbox(
                checked = task.completed,
                enabled = false,
                onCheckedChange = {},
            )
            Column(Modifier.weight(1f)) {
                Text(task.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (failed) {
                    Text(
                        "昨天没完成",
                        style = MaterialTheme.typography.labelSmall,
                        color = Coral,
                    )
                }
                Text(taskRewardLine(task), color = taskStatusColor(task), fontSize = 13.sp)
            }
            if (task.completed) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Cyan)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskDialog(
    title: String,
    initialTask: DailyTask?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initialTask?.title.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("任务") },
                    singleLine = true,
                )
                Text(
                    "保存后交给当前的 AI 校验，通过才发 Beta 点。",
                    color = Muted,
                    fontSize = 13.sp,
                )
            }
        },
        confirmButton = {
            Button(
                enabled = text.isNotBlank(),
                onClick = { onSave(text.trim()) },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun ReelView(
    reel: List<Prize>,
    opening: Boolean,
    spinToken: Long,
    skipToken: Long,
) {
    val scrollState = rememberScrollState()
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(128.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF080A0F))
            .border(1.dp, Cyan.copy(alpha = 0.28f), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val tileWidth = 100.dp
        val tileGap = 6.dp
        val targetScrollPx = with(density) {
            (((tileWidth + tileGap) * WinningPrizeIndex) + (tileWidth / 2) - (maxWidth / 2))
                .toPx()
                .roundToInt()
                .coerceAtLeast(0)
        }

        LaunchedEffect(spinToken, targetScrollPx) {
            if (spinToken > 0L) {
                scrollState.scrollTo(0)
                scrollState.animateScrollTo(
                    value = targetScrollPx,
                    animationSpec = tween(durationMillis = 5_000, easing = FastOutSlowInEasing),
                )
            }
        }

        LaunchedEffect(skipToken, targetScrollPx) {
            if (skipToken > 0L) {
                scrollState.animateScrollTo(
                    value = targetScrollPx,
                    animationSpec = tween(durationMillis = 160),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxHeight()
                .horizontalScroll(scrollState, enabled = false)
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(tileGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            reel.forEachIndexed { index, prize ->
                val isCenter = index == WinningPrizeIndex
                Box(
                    modifier = Modifier.graphicsLayer {
                        val scale = if (isCenter) 1.0f else 0.85f
                        scaleX = scale
                        scaleY = scale
                        alpha = if (isCenter) 1.0f else 0.6f
                    }
                ) {
                    PrizeTile(prize = prize, width = tileWidth)
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(86.dp)
                .fillMaxHeight()
                .background(Brush.horizontalGradient(listOf(Color(0xFF080A0F), Color.Transparent))),
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(86.dp)
                .fillMaxHeight()
                .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0xFF080A0F)))),
        )
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(122.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.White, Cyan, Color.White, Color.Transparent)
                    )
                ),
        )
    }
}

@Composable
private fun PrizeTile(prize: Prize, width: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(width = width, height = 90.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                Brush.verticalGradient(
                    listOf(rarityColor(prize.rarity).copy(alpha = 0.95f), rarityColor(prize.rarity).copy(alpha = 0.36f))
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp)),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(5.dp)
                .background(rarityColor(prize.rarity)),
        )
        Text(
            text = prize.label.take(18),
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 8.dp),
            color = Color.White,
            fontWeight = FontWeight.Black,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun OutcomePanel(prize: Prize) {
    val relief = prize.minutesDelta < 0
    Card(
        colors = CardDefaults.cardColors(containerColor = rarityColor(prize.rarity).copy(alpha = 0.14f)),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(if (relief) "时间少了一点。" else "时间加上了。", color = Color.White, fontWeight = FontWeight.Bold)
            Text(prize.label, color = rarityColor(prize.rarity))
            Text(prize.description, color = Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun PrizeOddsRow(prize: Prize, prizes: List<Prize>) {
    Card(
        colors = CardDefaults.cardColors(containerColor = PanelAlt),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(rarityColor(prize.rarity))
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(prize.label, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(prize.description, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            AssistChip(onClick = {}, label = { Text(prize.oddsText(prizes)) })
        }
    }
}

@Composable
private fun HistoryRow(entry: HistoryEntry) {
    val accent = entry.rarity?.let { runCatching { rarityColor(Rarity.valueOf(it)) }.getOrNull() }
        ?: if (entry.minutesDelta >= 0) Coral else Cyan
    Card(
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (entry.minutesDelta >= 0) "+" else "-", color = accent, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(entry.detail, color = Muted, fontSize = 13.sp)
            }
            Text(formatShortDate(entry.timestampMillis), color = Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun SettingsRow(title: String, subtitle: String, trailing: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontWeight = FontWeight.Bold)
                Text(subtitle, color = Muted, fontSize = 13.sp)
            }
            trailing()
        }
    }
}

@Composable
private fun EmptyPanel(text: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = PanelAlt),
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = text,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            color = Muted,
        )
    }
}

@Composable
private fun GlassCard(
    modifier: Modifier = Modifier,
    tier: Int = 1,
    shape: Shape = RoundedCornerShape(20.dp),
    backgroundColor: Color? = null,
    borderBrush: Brush? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val bgColor = when (tier) {
        1 -> Surface1
        2 -> Surface2
        3 -> Surface3
        else -> Surface1
    }
    val rimAlpha = when (tier) {
        1 -> 0.07f
        2 -> 0.10f
        3 -> 0.14f
        else -> 0.07f
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundColor ?: bgColor.copy(alpha = if (Build.VERSION.SDK_INT >= 31) 0.65f else 0.90f))
            .border(
                width = 1.dp,
                brush = borderBrush ?: Brush.linearGradient(
                    0f to Color.White.copy(alpha = rimAlpha + 0.08f),
                    0.5f to Color.White.copy(alpha = rimAlpha),
                    1f to Color.White.copy(alpha = rimAlpha + 0.04f),
                ),
                shape = shape,
            ),
        content = content,
    )
}

@Composable
private fun BetaTokenChip(count: Int, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = GoldDim,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Image(
                painter = painterResource(id = R.drawable.betacoin),
                contentDescription = "Beta 点",
                modifier = Modifier.size(16.dp),
            )
            Text(
                "$count",
                style = MaterialTheme.typography.labelMedium,
                color = Gold,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun DifficultyChip(difficulty: MissionDifficulty, modifier: Modifier = Modifier) {
    val (bg, fg) = when (difficulty) {
        MissionDifficulty.Easy     -> MintDim to Mint
        MissionDifficulty.Medium   -> GoldDim to Gold
        MissionDifficulty.Hard     -> CoralDim to Coral
        MissionDifficulty.Hardcore -> VioletDim to Violet
    }
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = bg,
    ) {
        Text(
            text = difficulty.label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun RarityChip(rarity: Rarity, modifier: Modifier = Modifier) {
    val (bg, fg, label) = when (rarity) {
        Rarity.MilSpec    -> Triple(RarityMilSpec.copy(alpha = 0.15f), RarityMilSpec, "普通")
        Rarity.Restricted -> Triple(RarityRestricted.copy(alpha = 0.15f), RarityRestricted, "少见")
        Rarity.Classified -> Triple(RarityClassified.copy(alpha = 0.15f), RarityClassified, "稀有")
        Rarity.Covert     -> Triple(RarityCovert.copy(alpha = 0.15f), RarityCovert, "罕见")
        Rarity.Gold       -> Triple(RarityGold.copy(alpha = 0.20f), RarityGold, "金色")
    }
    Surface(modifier = modifier, shape = CircleShape, color = bg) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun StatusBanner(
    message: String,
    isLoading: Boolean = false,
    isError: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val bg = if (isError) CoralDim else CyanDim
    val fg = if (isError) Coral else Cyan
    Column(modifier = modifier) {
        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                color = if (isError) Coral else Cyan,
                trackColor = bg,
            )
        }
        Surface(
            shape = if (isLoading) RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
                    else RoundedCornerShape(12.dp),
            color = bg,
        ) {
            Text(
                text = message,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = fg,
            )
        }
    }
}

@Composable
private fun RouleteTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Cyan,
        onPrimary = Ink,
        primaryContainer = CyanDim,
        onPrimaryContainer = CyanOnDark,
        secondary = Gold,
        onSecondary = Ink,
        secondaryContainer = GoldDim,
        onSecondaryContainer = Gold,
        tertiary = Mint,
        onTertiary = Ink,
        tertiaryContainer = MintDim,
        onTertiaryContainer = Mint,
        error = Coral,
        errorContainer = CoralDim,
        background = Ink,
        onBackground = Color.White,
        surface = Surface1,
        onSurface = Color.White,
        surfaceVariant = Surface2,
        onSurfaceVariant = Muted,
        outline = Rim,
        outlineVariant = Divider,
    )
    MaterialTheme(colorScheme = colors, content = content)
}

internal fun AppState.withDailyReset(
    legacyTimerEffects: Boolean = !BuildConfig.BRIDGE_SOFTWARE_RUNTIME,
    today: String = todayKey(),
): AppState {
    if (lastResetDay == today) return this

    val incompleteValidated = tasks.legacyMissions().count { task ->
        !task.completed && task.validationStatus == MissionValidationStatus.Validated
    }
    val penaltyMinutes = if (legacyTimerEffects) incompleteValidated * 10 else 0

    val penaltyEntry = if (penaltyMinutes > 0) {
        HistoryEntry(
            title = "跨日惩罚",
            detail = "有 $incompleteValidated 条任务没完成，锁定加 ${penaltyMinutes} 分钟。",
            minutesDelta = penaltyMinutes,
            kind = "penalty",
        )
    } else {
        null
    }

    val resetTasks = tasks.map { task ->
        when {
            task.isBridgeDraft || (!legacyTimerEffects && (task.bridgeArchived || task.bridgeSchedule == "once")) -> task
            task.completed -> task.copy(
                completed = false,
                rewardClaimedDay = null,
                validationStatus = if (task.validationStatus == MissionValidationStatus.Failed) {
                    MissionValidationStatus.Draft
                } else {
                    task.validationStatus
                },
            )
            task.validationStatus == MissionValidationStatus.Validated -> task.copy(
                completed = false,
                rewardClaimedDay = null,
                validationStatus = MissionValidationStatus.Failed,
            )
            task.validationStatus == MissionValidationStatus.Failed -> task.copy(
                completed = false,
                rewardClaimedDay = null,
                validationStatus = MissionValidationStatus.Draft,
            )
            else -> task.copy(completed = false, rewardClaimedDay = null)
        }
    }
    val dailyIds = DAILY_AUTO_MISSIONS.map { it.id }.toSet()
    val userTasks = resetTasks.filterNot { it.id in dailyIds }
    val freshDailyTasks = DAILY_AUTO_MISSIONS.map { mission ->
        mission.copy(completed = false, rewardClaimedDay = null)
    }
    val allTasks = freshDailyTasks + userTasks

    return copy(
        tasks = allTasks,
        lastResetDay = today,
        lockedUntilMillis = if (penaltyMinutes > 0) {
            lockedUntilMillis + penaltyMinutes.minutesMillis
        } else {
            lockedUntilMillis
        },
        lockedSinceMillis = if (legacyTimerEffects) System.currentTimeMillis() else lockedSinceMillis,
        history = penaltyEntry?.let { listOf(it) + history } ?: history,
    )
}

private fun AppState.addTask(title: String): AppState =
    copy(tasks = tasks + DailyTask(title = title))

private fun AppState.editTask(task: DailyTask, title: String): AppState =
    copy(
        tasks = tasks.map {
            if (it.id == task.id) {
                it.copy(
                    title = title,
                    rewardTokens = 0,
                    validationStatus = MissionValidationStatus.Draft,
                    difficulty = null,
                    validationReason = "改过之后需要重新校验。",
                    bridgeCategory = if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME && !ordinaryActivity.containsMatchIn(title)) null else it.bridgeCategory,
                    missionSource = MissionSource.Custom,
                )
            } else {
                it
            }
        }
    )

private fun AppState.remainingMillis(now: Long): Long =
    proofCheck?.frozenRemainingMillis ?: max(0L, lockedUntilMillis - now)

private fun AppState.applyMissionValidation(results: List<MissionValidationResult>): AppState {
    val byId = results.associateBy { it.id }
    val updated = tasks.map { task ->
        val result = byId[task.id]
        when {
            task.isBridgeDraft || result == null -> task
            result.valid && result.difficulty != null -> task.copy(
                rewardTokens = result.difficulty.tokens,
                validationStatus = MissionValidationStatus.Validated,
                difficulty = result.difficulty,
                validationReason = result.reason,
            )
            else -> task.copy(
                rewardTokens = 0,
                completed = false,
                validationStatus = MissionValidationStatus.Rejected,
                difficulty = null,
                validationReason = result.reason,
            )
        }
    }
    val approved = updated.count { it.validationStatus == MissionValidationStatus.Validated }
    val entry = HistoryEntry(
        title = "任务已校验",
        detail = "$approved/${tasks.size} 条任务通过校验。",
        minutesDelta = 0,
        kind = "task",
    )
    return copy(tasks = updated, history = listOf(entry) + history)
}

internal fun AppState.adjustTime(minutes: Int, kind: String, label: String): AppState {
    if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME) return this
    val base = max(lockedUntilMillis, System.currentTimeMillis())
    val newLockedUntil = max(System.currentTimeMillis(), base + minutes.minutesMillis)
    val entry = HistoryEntry(
        title = kind,
        detail = label,
        minutesDelta = minutes,
        kind = kind.lowercase(),
    )
    return copy(
        lockedUntilMillis = newLockedUntil,
        lockedSinceMillis = System.currentTimeMillis(),
        history = listOf(entry) + history,
    )
}

private fun AppState.resetLock(): AppState {
    val entry = HistoryEntry(
        title = "锁定已重置",
        detail = "在设置里把锁定倒计时清掉了。",
        minutesDelta = 0,
        kind = "settings",
    )
    return copy(
        lockedUntilMillis = System.currentTimeMillis(),
        lockedSinceMillis = System.currentTimeMillis(),
        proofCheck = null,
        history = listOf(entry) + history,
    )
}

private fun AppState.applyPrize(prize: Prize): AppState {
    val resolvedMinutes = resolvePrizeMinutes(prize, lockedUntilMillis)
    val base = max(lockedUntilMillis, System.currentTimeMillis())
    val newLockedUntil = max(System.currentTimeMillis(), base + resolvedMinutes.minutesMillis)
    val entry = HistoryEntry(
        title = "开盒",
        detail = "${prize.label}: ${prize.description}",
        minutesDelta = resolvedMinutes,
        kind = "gacha",
        rarity = prize.rarity.name,
    )
    return copy(
        lockedUntilMillis = newLockedUntil,
        lockedSinceMillis = System.currentTimeMillis(),
        betaTokens = max(0, betaTokens - CaseCostTokens),
        history = listOf(entry) + history,
    )
}

private fun AppState.applyGamblingResult(result: GamblingResult): AppState {
    val base = max(lockedUntilMillis, System.currentTimeMillis())
    val newLockedUntil = max(System.currentTimeMillis(), base + result.minutesDelta.minutesMillis)
    val cost = gamblingCostTokens(result.machine)
    val entry = HistoryEntry(
        title = result.machine,
        detail = "${result.title}：${result.detail} 花费 $cost Beta 点。",
        minutesDelta = result.minutesDelta,
        kind = "gambling",
    )
    return copy(
        lockedUntilMillis = newLockedUntil,
        lockedSinceMillis = System.currentTimeMillis(),
        betaTokens = max(0, betaTokens - cost),
        history = listOf(entry) + history,
    )
}

private fun AppState.buyShopMercy(minutes: Int, cost: Int): AppState {
    if (betaTokens < cost) return this
    val base = max(lockedUntilMillis, System.currentTimeMillis())
    val newLockedUntil = max(System.currentTimeMillis(), base - minutes.minutesMillis)
    val entry = HistoryEntry(
        title = "商店换时",
        detail = "花 $cost Beta 点，减少 ${formatPenaltyLabel(minutes)}。",
        minutesDelta = -minutes,
        kind = "shop",
    )
    return copy(
        lockedUntilMillis = newLockedUntil,
        lockedSinceMillis = System.currentTimeMillis(),
        betaTokens = betaTokens - cost,
        history = listOf(entry) + history,
    )
}

private fun resolvePrizeMinutes(prize: Prize, lockedUntilMillis: Long): Int {
    val now = System.currentTimeMillis()
    val currentRemainingMinutes = ((max(lockedUntilMillis, now) - now) / 60_000L).toInt()
    return when (prize.minutesDelta) {
        Int.MIN_VALUE -> currentRemainingMinutes.coerceAtMost(3.daysMinutes)
        Int.MIN_VALUE + 1 -> currentRemainingMinutes
        Int.MAX_VALUE -> Random.nextInt(14.daysMinutes, 21.daysMinutes + 1)
        else -> prize.minutesDelta
    }
}

private fun rouletteResult(number: Int, colorBets: Set<RouletteBetColor>, numberBets: Set<Int>): GamblingResult {
    val color = rouletteBetColor(number)
    val stake = colorBets.size + numberBets.size
    val winnings = colorBets.count { it == color } * 2 + numberBets.count { it == number } * 36
    val profitUnits = winnings - stake
    val detail = "停在 $number ${rouletteColorLabel(number)}。下注：${rouletteBetSummary(colorBets, numberBets)}。"
    return when {
        profitUnits > 0 -> GamblingResult(
            title = "轮盘猜中",
            detail = "$detail 净胜 $profitUnits。",
            minutesDelta = -profitUnits.hoursMinutes.coerceAtMost(1.daysMinutes),
            machine = "轮盘",
        )
        profitUnits == 0 -> GamblingResult(
            title = "轮盘打平",
            detail = "$detail 不增不减。",
            minutesDelta = 0,
            machine = "轮盘",
        )
        number == 0 && RouletteBetColor.Green !in colorBets -> GamblingResult(
            title = "零被收税",
            detail = "$detail 零把没押中的都罚了。",
            minutesDelta = 1.daysMinutes,
            machine = "轮盘",
        )
        else -> GamblingResult(
            title = "轮盘没中",
            detail = "$detail 净负 ${-profitUnits}。",
            minutesDelta = (-profitUnits * 2).hoursMinutes,
            machine = "轮盘",
        )
    }
}

private fun rouletteIsBlack(number: Int): Boolean =
    number in setOf(2, 4, 6, 8, 10, 11, 13, 15, 17, 20, 22, 24, 26, 28, 29, 31, 33, 35)

private fun rouletteIsRed(number: Int): Boolean =
    number in setOf(1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36)

private fun rouletteBetColor(number: Int): RouletteBetColor =
    when {
        number == 0 -> RouletteBetColor.Green
        rouletteIsRed(number) -> RouletteBetColor.Red
        else -> RouletteBetColor.Black
    }

private fun rouletteColorLabel(number: Int): String =
    when {
        number == 0 -> "绿"
        rouletteIsRed(number) -> "红"
        else -> "黑"
    }

private fun rouletteNumberColor(number: Int): Color =
    when {
        number == 0 -> Color(0xFF159447)
        rouletteIsRed(number) -> Color(0xFFB52626)
        else -> Color(0xFF111111)
    }

private fun rouletteColorMatches(number: Int, color: RouletteBetColor): Boolean =
    when (color) {
        RouletteBetColor.Green -> number == 0
        RouletteBetColor.Black -> number != 0 && rouletteIsBlack(number)
        RouletteBetColor.Red -> number != 0 && rouletteIsRed(number)
    }

private fun rouletteBetWon(number: Int, colorBets: Set<RouletteBetColor>, numberBets: Set<Int>): Boolean =
    rouletteBetColor(number) in colorBets || number in numberBets

private fun rouletteBetSummary(colorBets: Set<RouletteBetColor>, numberBets: Set<Int>): String {
    val colors = colorBets.joinToString { it.label }
    val numbers = numberBets.sorted().joinToString(prefix = "#")
    return listOf(colors, numbers).filter { it.isNotBlank() && it != "#" }.joinToString(" + ").ifBlank { "未下注" }
}

private fun positiveModulo(value: Float, mod: Float): Float =
    ((value % mod) + mod) % mod

private fun towerCashoutResult(floor: Int, multiplier: Double): GamblingResult {
    val minutes = when (floor) {
        1 -> -30
        2 -> -1.hoursMinutes
        3 -> -2.hoursMinutes
        4 -> -4.hoursMinutes
        5 -> -8.hoursMinutes
        6 -> -12.hoursMinutes
        7 -> -1.daysMinutes
        else -> -2.daysMinutes
    }
    return GamblingResult(
        title = "收手",
        detail = "第 $floor 层，倍率 ${"%.2f".format(multiplier)}。",
        minutesDelta = minutes,
        machine = "锁塔",
    )
}

private fun towerCollapseResult(floor: Int): GamblingResult {
    val minutes = when (floor) {
        1 -> 2.hoursMinutes
        2 -> 4.hoursMinutes
        3 -> 8.hoursMinutes
        4 -> 12.hoursMinutes
        5 -> 1.daysMinutes
        6 -> 2.daysMinutes
        7 -> 3.daysMinutes
        else -> 5.daysMinutes
    }
    return GamblingResult(
        title = "锁塔塌了",
        detail = "第 $floor 层塌了。",
        minutesDelta = minutes,
        machine = "锁塔",
    )
}

private fun towerRewardLabel(floor: Int, multiplier: Double): String =
    "${gamblingDeltaLabel(towerCashoutResult(floor, multiplier).minutesDelta)}"

private fun dropSlots(risk: DropRisk): List<DropSlot> =
    when (risk) {
        DropRisk.Low -> listOf(
            DropSlot("+1天", 1.daysMinutes, 3, Coral),
            DropSlot("+6小时", 6.hoursMinutes, 7, CoralDim),
            DropSlot("+2小时", 2.hoursMinutes, 14, Violet),
            DropSlot("+1小时", 1.hoursMinutes, 18, Violet.copy(alpha = 0.6f)),
            DropSlot("-30分钟", -30, 12, CyanDim),
            DropSlot("-1小时", -1.hoursMinutes, 7, CyanDim),
            DropSlot("-6小时", -6.hoursMinutes, 2, Cyan),
        )
        DropRisk.Mid -> listOf(
            DropSlot("+3天", 3.daysMinutes, 3, Coral),
            DropSlot("+1天", 1.daysMinutes, 8, CoralDim),
            DropSlot("+8小时", 8.hoursMinutes, 14, Violet),
            DropSlot("+3小时", 3.hoursMinutes, 18, Violet.copy(alpha = 0.6f)),
            DropSlot("-1小时", -1.hoursMinutes, 10, CyanDim),
            DropSlot("-4小时", -4.hoursMinutes, 5, Cyan),
            DropSlot("-1天", -1.daysMinutes, 1, Mint),
        )
        DropRisk.High -> listOf(
            DropSlot("+7天", 7.daysMinutes, 4, Coral),
            DropSlot("+3天", 3.daysMinutes, 8, CoralDim),
            DropSlot("+1天", 1.daysMinutes, 14, Violet),
            DropSlot("+12小时", 12.hoursMinutes, 20, Violet.copy(alpha = 0.6f)),
            DropSlot("-3小时", -3.hoursMinutes, 7, CyanDim),
            DropSlot("-12小时", -12.hoursMinutes, 3, Cyan),
            DropSlot("-2天", -2.daysMinutes, 1, Mint),
        )
    }

private fun weightedDropSlot(slots: List<DropSlot>): Int {
    val total = slots.sumOf { it.weight }
    var roll = Random.nextInt(total)
    slots.forEachIndexed { index, slot ->
        roll -= slot.weight
        if (roll < 0) return index
    }
    return slots.lastIndex
}

private fun DropSlot.toGamblingResult(): GamblingResult =
    GamblingResult(
        title = "落锁 $label",
        detail = if (minutesDelta >= 0) "球落在加时上。" else "球落在减时上。",
        minutesDelta = minutesDelta,
        machine = "落锁",
    )

private fun doubleOdds(attempt: Int): Int =
    listOf(45, 40, 36, 33).getOrElse(attempt) { 30 }

private fun improveGamblingResult(result: GamblingResult, attempt: Int): GamblingResult {
    val improved = when {
        result.minutesDelta < 0 -> result.minutesDelta * 2
        result.minutesDelta > 0 -> result.minutesDelta / 2
        else -> -30
    }
    return result.copy(
        title = "再赌赢了 x$attempt",
        detail = "这次按对了。下一次更难。",
        minutesDelta = improved,
    )
}

private fun worsenGamblingResult(result: GamblingResult, attempt: Int): GamblingResult {
    val worsened = when {
        result.minutesDelta < 0 -> -result.minutesDelta * 2
        result.minutesDelta > 0 -> result.minutesDelta * 2
        else -> 2.hoursMinutes
    }
    return result.copy(
        title = "再赌输了 x$attempt",
        detail = "这一把把结果吃回去了。",
        minutesDelta = worsened,
    )
}

private fun doubleFailureResult(result: GamblingResult, attempt: Int): GamblingResult {
    val basePunishment = listOf(
        1.hoursMinutes,
        2.hoursMinutes,
        4.hoursMinutes,
        6.hoursMinutes,
        12.hoursMinutes,
        1.daysMinutes,
    ).random()
    val finalPunishment = basePunishment * 2
    return GamblingResult(
        title = "再赌被反咬",
        detail = "再赌被加了 ${formatPenaltyLabel(basePunishment)}，并且翻倍。",
        minutesDelta = finalPunishment,
        machine = result.machine,
    )
}

private fun gamblingDeltaLabel(minutes: Int): String =
    when {
        minutes == 0 -> "不变"
        minutes > 0 -> "+${formatPenaltyLabel(minutes)}"
        else -> "-${formatPenaltyLabel(-minutes)}"
    }

private fun AppState.casePrizes(): List<Prize> = prizeTables.getValue(selectedCase)

private fun drawPrize(prizes: List<Prize>): Prize {
    val total = prizes.sumOf { it.weight }
    var roll = Random.nextInt(total)
    for (prize in prizes) {
        roll -= prize.weight
        if (roll < 0) return prize
    }
    return prizes.first()
}

private fun Prize.oddsText(prizes: List<Prize>): String {
    val percent = weight * 100.0 / prizes.sumOf { it.weight }
    return "%.2f%%".format(percent)
}

private fun generateReel(winningPrize: Prize?, prizes: List<Prize>): List<Prize> {
    val reel = MutableList(60) { visualPrize(prizes) }
    if (winningPrize != null) {
        reel[WinningPrizeIndex] = winningPrize
    }
    return reel
}

private fun visualPrize(prizes: List<Prize>): Prize {
    val roll = Random.nextFloat()
    val pool = when {
        roll < 0.55f -> prizes.filter { it.rarity == Rarity.MilSpec }
        roll < 0.80f -> prizes.filter { it.rarity == Rarity.Restricted }
        roll < 0.93f -> prizes.filter { it.rarity == Rarity.Classified }
        roll < 0.99f -> prizes.filter { it.rarity == Rarity.Covert }
        else -> prizes.filter { it.rarity == Rarity.Gold }
    }.ifEmpty { prizes }
    return pool.random()
}

private fun rarityColor(rarity: Rarity): Color = when (rarity) {
    Rarity.MilSpec -> RarityMilSpec
    Rarity.Restricted -> RarityRestricted
    Rarity.Classified -> RarityClassified
    Rarity.Covert -> RarityCovert
    Rarity.Gold -> RarityGold
}

private fun formatDuration(milliseconds: Long): String {
    val totalSeconds = milliseconds / 1_000
    val days = totalSeconds / 86_400
    val hours = (totalSeconds % 86_400) / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return if (days > 0) {
        "${days}天${hours}小时${minutes}分"
    } else {
        "%02d:%02d:%02d".format(hours, minutes, seconds)
    }
}

private fun formatPenaltyLabel(minutes: Int): String =
    when {
        minutes % 1.daysMinutes == 0 -> "${minutes / 1.daysMinutes}天"
        minutes % 60 == 0 -> "${minutes / 60}小时"
        else -> "${minutes}分钟"
    }

private fun hourLabel(hour: Int): String = "${hour.coerceIn(0, 23).toString().padStart(2, '0')}:00"

private fun taskRewardLine(task: DailyTask): String =
    when (task.validationStatus) {
        MissionValidationStatus.Validated -> {
            val difficulty = task.difficulty?.label ?: "已通过"
            "$difficulty · ${task.rewardTokens} Beta 点"
        }
        MissionValidationStatus.Rejected -> "未通过，没有 Beta 点"
        MissionValidationStatus.Failed -> "昨天没完成，锁定加 10 分钟"
        MissionValidationStatus.Draft -> "还需要校验"
    }

private fun taskStatusColor(task: DailyTask): Color =
    when (task.validationStatus) {
        MissionValidationStatus.Validated -> Cyan
        MissionValidationStatus.Rejected -> Coral
        MissionValidationStatus.Failed -> Coral
        MissionValidationStatus.Draft -> Muted
    }

private fun parseMissionDifficulty(value: String?): MissionDifficulty? =
    when (value?.trim()?.lowercase()?.replace("-", "")?.replace("_", "")?.replace(" ", "")) {
        "easy" -> MissionDifficulty.Easy
        "medium", "normal" -> MissionDifficulty.Medium
        "hard" -> MissionDifficulty.Hard
        "hardcore", "appendhardcore" -> MissionDifficulty.Hardcore
        else -> null
    }

private fun gamblingCostTokens(machine: String): Int =
    when (machine) {
        "轮盘", "Roulette" -> RouletteCostTokens
        "锁塔", "Cage Tower" -> TowerCostTokens
        "落锁", "Lock Drop" -> DropCostTokens
        else -> 0
    }

private fun isQuietHour(hour: Int, start: Int, end: Int): Boolean {
    val safeHour = hour.coerceIn(0, 23)
    val safeStart = start.coerceIn(0, 23)
    val safeEnd = end.coerceIn(0, 23)
    return when {
        safeStart == safeEnd -> false
        safeStart < safeEnd -> safeHour in safeStart until safeEnd
        else -> safeHour >= safeStart || safeHour < safeEnd
    }
}

private fun formatDateTime(milliseconds: Long): String {
    val formatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")
    return Instant.ofEpochMilli(milliseconds).atZone(ZoneId.systemDefault()).format(formatter)
}

private fun formatShortDate(milliseconds: Long): String {
    val formatter = DateTimeFormatter.ofPattern("M月d日")
    return Instant.ofEpochMilli(milliseconds).atZone(ZoneId.systemDefault()).format(formatter)
}

private fun formatHoursLabel(hours: Int): String {
    return if (hours % 24 == 0) {
        val days = hours / 24
        "$days 天"
    } else {
        "$hours 小时"
    }
}

private fun todayKey(): String = LocalDate.now(ZoneId.systemDefault()).toString()

private object GrokMissionClient {
    suspend fun validate(
        context: Context,
        tasks: List<DailyTask>,
        complete: (String) -> String,
    ): List<MissionValidationResult> =
        withContext(Dispatchers.IO) {
            val taskList = JSONArray().apply {
                tasks.forEach { task ->
                    put(
                        JSONObject()
                            .put("id", task.id)
                            .put("title", task.title)
                            .put("currently_completed", task.completed)
                            .put("source", task.missionSource.name.lowercase()),
                    )
                }
            }
            val reply = complete(
                """
                You validate solo app missions for a private gamified chastity timer.
                Judge whether each mission is real, actionable, and not obvious low-effort credit farming.
                Short natural-language missions are allowed.
                Reject a mission when it is impossible, nonsensical, duplicate, credit-farming, non-consensual, or asks for serious injury or permanent harm.
                Rank each valid mission as exactly one of: easy, medium, hard, hardcore.
                Write reason in Simplified Chinese.
                Return JSON only:
                {"missions":[{"id":"same id","valid":true,"difficulty":"easy|medium|hard|hardcore","reason":"short reason"}]}

                Missions:
                $taskList
                """.trimIndent(),
            )
            val cleaned = reply.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            val json = JSONObject(if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned)
            val missions = json.optJSONArray("missions") ?: JSONArray()
            missions.mapObjects { item ->
                val valid = item.optBoolean("valid", false)
                val difficulty = parseMissionDifficulty(item.optString("difficulty"))
                MissionValidationResult(
                    id = item.getString("id"),
                    valid = valid && difficulty != null,
                    difficulty = difficulty,
                    reason = item.optString("reason", if (valid) "已通过。" else "未通过。"),
                )
            }
        }
}

private object GeminiMissionClient {
    suspend fun validate(
        apiKey: String,
        tasks: List<DailyTask>,
    ): List<MissionValidationResult> = withContext(Dispatchers.IO) {
        val taskList = JSONArray().apply {
            tasks.forEach { task ->
                put(
                    JSONObject()
                        .put("id", task.id)
                        .put("title", task.title)
                        .put("currently_completed", task.completed)
                        .put("source", task.missionSource.name.lowercase())
                )
            }
        }
        val request = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "text",
                            """
                            You validate solo app missions for a private gamified chastity timer.
                            Judge whether each mission is real, actionable, non-duplicate, and not obvious low-effort credit farming.
                            Short natural-language missions are allowed. Do not reject a task just because it is brief when the action is understandable.
                            Accept ordinary real-life tasks such as "shower", "clean dishes", or "talk with a girl" as valid when they are plausible for the user to do.
                            This app allows consensual adult kink missions, including chastity, edging, orgasm control, femdom roleplay, humiliation roleplay, and mild/moderate self-controlled CBT-style tasks.
                            Do not reject a mission solely because it mentions CBT, genital impact, pain, discomfort, or kink punishment.
                            Reject only if the mission is impossible, nonsensical, duplicate, credit-farming, non-consensual, or asks for serious injury/permanent harm.
                            Rank each valid mission as exactly one of: easy, medium, hard, hardcore.
                            easy means quick/light but still real. medium means normal effort. hard means meaningful effort. hardcore means unusually demanding or time-consuming.
                            Return JSON only. Write reason in Simplified Chinese.
                            """.trimIndent()
                        )
                    )
                )
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put(
                                    "text",
                                    """
                                    Validate this full mission board in one pass.
                                    Write every reason in Simplified Chinese.
                                    Return exactly:
                                    {
                                      "missions": [
                                        {"id":"same id", "valid":true, "difficulty":"easy|medium|hard|hardcore", "reason":"short reason"}
                                      ]
                                    }

                                    Missions:
                                    $taskList
                                    """.trimIndent()
                                )
                            )
                        )
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("temperature", 0.2)
            )
            .put(
                "safetySettings",
                JSONArray()
                    .put(geminiSafety("HARM_CATEGORY_HARASSMENT"))
                    .put(geminiSafety("HARM_CATEGORY_HATE_SPEECH"))
                    .put(geminiSafety("HARM_CATEGORY_SEXUALLY_EXPLICIT"))
                    .put(geminiSafety("HARM_CATEGORY_DANGEROUS_CONTENT"))
                    .put(geminiSafety("HARM_CATEGORY_CIVIC_INTEGRITY"))
            )

        var lastException: Exception? = null
        for (model in DORO_FALLBACK_MODELS) {
            try {
                return@withContext parseMissionValidations(callGemini(apiKey, model, request))
            } catch (error: GeminiHttpException) {
                if (isRetryableHttpError(error.responseCode, error.responseBody)) {
                    lastException = error
                    continue
                }
                throw error
            }
        }
        throw lastException ?: IllegalStateException("Gemini 的模型都试过了，没有成功。")
    }

    private fun parseMissionValidations(responseText: String): List<MissionValidationResult> {
        val root = JSONObject(responseText)
        val text = root
            .getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val json = JSONObject(text)
        val missions = json.optJSONArray("missions") ?: JSONArray()
        return missions.mapObjects { item ->
            val valid = item.optBoolean("valid", false)
            val difficulty = parseMissionDifficulty(item.optString("difficulty"))
            MissionValidationResult(
                id = item.getString("id"),
                valid = valid && difficulty != null,
                difficulty = difficulty,
                reason = item.optString("reason", if (valid) "已通过。" else "未通过。"),
            )
        }
    }
}

private fun geminiSafety(category: String): JSONObject =
    JSONObject().put("category", category).put("threshold", "BLOCK_NONE")

private object GeminiProofClient {
    suspend fun verify(
        context: Context,
        apiKey: String,
        code: String,
        subject: ProofSubject,
        bitmap: Bitmap,
    ): ProofVerdict = withContext(Dispatchers.IO) {
        val masterPrompt = context.assets.open("gemini.txt").bufferedReader().use { it.readText() }
        val imageBase64 = bitmap.proofJpegBase64()
        val request = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", masterPrompt))
                )
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "parts",
                            JSONArray()
                                .put(
                                    JSONObject().put(
                                        "text",
                                        """
                                        Evaluate this proof check.
                                        Required code: $code
                                        ${subject.instruction}
                                        The required code must be visible in the photo itself, handwritten or displayed on another device. Do not count the prompt text as code visibility.
                                        Write reason in Simplified Chinese.
                                        challenge_satisfied should be true when both the required code and required subject are visible; no extra gesture is required for this check.
                                        Return JSON only with:
                                        code_matches, required_subject_visible, challenge_satisfied, confidence, verdict, reason.
                                        verdict must be PASSED only if code_matches, required_subject_visible, and challenge_satisfied are all true.
                                        """.trimIndent()
                                    )
                                )
                                .put(
                                    JSONObject().put(
                                        "inlineData",
                                        JSONObject()
                                            .put("mimeType", "image/jpeg")
                                            .put("data", imageBase64)
                                    )
                                )
                        )
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("temperature", 0.1)
            )
            .put(
                "safetySettings",
                JSONArray()
                    .put(safety("HARM_CATEGORY_HARASSMENT"))
                    .put(safety("HARM_CATEGORY_HATE_SPEECH"))
                    .put(safety("HARM_CATEGORY_SEXUALLY_EXPLICIT"))
                    .put(safety("HARM_CATEGORY_DANGEROUS_CONTENT"))
                    .put(safety("HARM_CATEGORY_CIVIC_INTEGRITY"))
            )

        var lastException: Exception? = null
        for (model in DORO_FALLBACK_MODELS) {
            try {
                return@withContext parseVerdict(callGemini(apiKey, model, request))
            } catch (error: GeminiHttpException) {
                if (isRetryableHttpError(error.responseCode, error.responseBody)) {
                    lastException = error
                    continue
                }
                throw error
            }
        }
        throw lastException ?: IllegalStateException("Gemini 的模型都试过了，没有成功。")
    }

    private fun safety(category: String): JSONObject =
        JSONObject().put("category", category).put("threshold", "BLOCK_NONE")

    private fun parseVerdict(responseText: String): ProofVerdict {
        val root = JSONObject(responseText)
        val text = root
            .getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val json = JSONObject(text)
        val verdict = json.optString("verdict", "FAILED").uppercase()
        return ProofVerdict(
            passed = verdict == "PASSED" || verdict == "PASS",
            confidence = json.optDouble("confidence", 0.0).coerceIn(0.0, 1.0),
            reason = json.optString("reason", "没有返回原因。"),
        )
    }
}

private fun Bitmap.proofJpegBase64(): String {
    val output = ByteArrayOutputStream()
    compress(Bitmap.CompressFormat.JPEG, 88, output)
    return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
}

internal object AppStore {
    private const val Prefs = "roulete_store"
    private const val StateKey = "state"
    private const val GeminiApiKey = "gemini_api_key"
    private const val AiProviderKey = "ai_provider"
    private const val ProofSubjectKey = "proof_subject"

    fun load(context: Context): AppState {
        val database = BetalockerDatabase.get(context)
        val dao = database.dao()
        val prefs = context.getSharedPreferences(Prefs, Context.MODE_PRIVATE)
        val json = prefs.getString(StateKey, null)
        val messages = MessageRepository(dao)
        dao.insertChatMemory(ChatMemoryEntity())
        val legacyMessages = legacyMessages(json)
        if (legacyMessages != null && dao.getLatestChatId() == null) {
            // A failed import leaves the preferences source in place for the next launch.
            runCatching {
                database.runInTransaction {
                    messages.importLegacyPreferences(legacyMessages, File(context.noBackupFilesDir, "conversation-legacy-backups"))
                }
            }
        }
        val recent = messages.recentLegacy(ChatHistoryWindow)
        val fromRoom = loadRoom(context, dao, recent)
        if (fromRoom != null) return fromRoom

        val state = (if (json == null) seedState() else loadLegacyJson(json).getOrElse { seedState() }).copy(messages = recent)
        save(context, state)
        return state
    }

    fun save(context: Context, state: AppState) {
        val database = BetalockerDatabase.get(context)
        val dao = database.dao()
        val saved = database.runInTransaction(java.util.concurrent.Callable {
            val previous = dao.getMeta()
            if ((previous?.bridgeSettlementEpoch ?: 0L) != state.bridgeSettlementEpoch) return@Callable false
            val version = previous?.bridgeBalanceRevision ?: 0L
            val changedBalance = previous != null && previous.betaTokens != state.betaTokens
            val snapshot = state.toMetaEntity().copy(bridgeBalanceRevision = if (changedBalance) version + 1 else version)
            val stored = if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME && previous != null) snapshot.copy(
                lockedUntilMillis = previous.lockedUntilMillis, bridgeTimerRevision = previous.bridgeTimerRevision,
                bridgeTimerOwned = previous.bridgeTimerOwned, bridgeTimerAdjustmentSeconds = previous.bridgeTimerAdjustmentSeconds,
                bridgeTimerStartedAtMillis = previous.bridgeTimerStartedAtMillis,
            ) else snapshot
            dao.insertMeta(stored)
            val priorTasks = if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME) dao.getOriginalCustomMissions().associateBy { it.id } else emptyMap()
            val legacyTasks = state.tasks.legacyMissions().map { task ->
                val entity = task.toEntity()
                val prior = priorTasks[task.id] ?: return@map entity
                val next = entity.copy(bridgeRevision = prior.bridgeRevision)
                if (next == prior) next else next.copy(bridgeRevision = prior.bridgeRevision + 1)
            }
            dao.clearLegacyMissions()
            dao.insertMissions(legacyTasks)
            dao.clearHistory()
            dao.insertHistory(state.history.take(150).map { it.toEntity() })
            dao.clearProofLogs()
            dao.insertProofLogs(state.proofHistory.take(80).map { it.toEntity() })
            if (BuildConfig.BRIDGE_SOFTWARE_RUNTIME) dao.clearUnretainedTokenTransactions()
            else dao.clearTokenTransactions()
            dao.insertTokenTransactions(tokenTransactionsFromHistory(state.history))
            MessageRepository(dao).appendLegacy(state.messages)
            true
        })
        if (!saved) return
        val prefs = context.getSharedPreferences(Prefs, Context.MODE_PRIVATE)
        if (state.bridgeSettlementEpoch > 0) {
            // This mirror is read by the same software build, but is excluded from the software build's transfers.
            check(BuildConfig.BRIDGE_SOFTWARE_RUNTIME)
        }
        val serialized = state.toLegacyJson()
        val previousMessages = legacyMessages(prefs.getString(StateKey, null))
        val retained = if (previousMessages == null) serialized
            else JSONObject(serialized).put("messages", previousMessages).toString()
        prefs
            .edit()
            .putString(GeminiApiKey, state.geminiApiKey)
            .putString(AiProviderKey, state.aiProvider)
            .putString(ProofSubjectKey, state.proofSubject)
            .putString(StateKey, retained)
            .apply()
    }

    fun createBridgeDraft(context: Context, request: BridgeDraftRequest, permitted: () -> Boolean): BridgeDraftResult {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        if (!permitted()) return BridgeDraftResult(BridgeDraftStatus.Denied)
        val database = BetalockerDatabase.get(context)
        return BridgeTaskDraftWriter(RoomBridgeDraftRows(database)).create(request, permitted)
    }

    fun applyBridgeSoftwareWrite(
        context: Context, request: BridgeDraftRequest, state: AppState, permitted: () -> Boolean,
    ): BridgeDraftResult {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        val authorized = {
            permitted() && (request.decline || request.stateRead != null || request.taskManagement?.action?.readsText == true || (!state.strictMode && state.proofCheck == null)) &&
                BridgeSoftwareRuntime.status(context) == BridgeSoftwareStatus.Available
        }
        if (!authorized()) return BridgeDraftResult(BridgeDraftStatus.Denied)
        val rows = RoomBridgeSoftwareSettlementRows(BetalockerDatabase.get(context))
        return when {
            request.pointsChange != null -> BridgeSoftwarePointsWriter(rows).adjust(request, state, authorized)
            request.timerChange != null -> BridgeSoftwareTimerWriter(rows, limits = { BridgeTimerLimitStore.read(context) })
                .adjust(request, state, authorized)
            request.taskManagement != null -> BridgeSoftwareTaskWriter(rows).run(request, state, authorized)
            request.stateRead != null -> BridgeSoftwareStateReader(rows).run(request, authorized)
            request.batch.isNotEmpty() -> com.roulete.chastity.bridge.BridgeBatch(rows).complete(request, state, authorized)
            else -> BridgeSoftwareSettlementWriter(rows).complete(request, state, authorized)
        }
    }

    fun applyLocalSoftwareTimer(context: Context, action: LocalSoftwareTimerAction, state: AppState): BridgeDraftResult {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        val authorized = { BridgeSoftwareRuntime.status(context) == BridgeSoftwareStatus.Available }
        if (!authorized()) return BridgeDraftResult(BridgeDraftStatus.Denied)
        val rows = RoomBridgeSoftwareSettlementRows(BetalockerDatabase.get(context))
        return BridgeSoftwareTimerWriter(rows).local(action, state, authorized)
    }

    private fun seedState(): AppState = AppState(
        tasks = listOf(
            templateTask("早晨报备", MissionDifficulty.Easy),
            templateTask("锻炼或拉伸", MissionDifficulty.Medium),
            templateTask("晚上复盘", MissionDifficulty.Easy),
        ),
        history = listOf(
            HistoryEntry(
                title = "可以开始了",
                detail = "选一段起始锁定，或者先不绑定直接进入。",
                minutesDelta = 0,
                kind = "system",
            )
        ),
    )

    private fun legacyMessages(state: String?): JSONArray? =
        state?.let { runCatching { JSONObject(it).optJSONArray("messages") }.getOrNull() }

    private fun loadRoom(context: Context, dao: BetalockerDao, chat: List<ChatLine>): AppState? {
        val meta = dao.getMeta() ?: return null
        val prefs = context.getSharedPreferences(Prefs, Context.MODE_PRIVATE)
        val legacy = prefs.getString(StateKey, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val lockedSinceMillis = legacy?.optLong("lockedSinceMillis", System.currentTimeMillis())
            ?: System.currentTimeMillis()
        return AppState(
            tasks = dao.getMissions().map { it.toDailyTask() },
            lockedUntilMillis = meta.lockedUntilMillis,
            lockedSinceMillis = lockedSinceMillis,
            betaTokens = meta.betaTokens,
            history = dao.getHistory().map { it.toHistoryEntry() },
            discreetMode = meta.discreetMode,
            lastResetDay = meta.lastResetDay,
            onboardingComplete = meta.onboardingComplete,
            tutorialComplete = meta.tutorialComplete,
            strictMode = meta.strictMode,
            geminiApiKey = prefs.getString(GeminiApiKey, null)
                ?: prefs.getString(StateKey, null)?.let { legacy ->
                    runCatching { JSONObject(legacy).optString("geminiApiKey", "") }.getOrDefault("")
                }.orEmpty(),
            aiProvider = prefs.getString(AiProviderKey, "grok") ?: "grok",
            proofSubject = prefs.getString(ProofSubjectKey, ProofSubject.LOCKBOX.storage) ?: ProofSubject.LOCKBOX.storage,
            grokLinked = GrokSubscription.isLinked(context),
            grokModel = legacy?.optString("grokModel", "grok-4.7") ?: "grok-4.7",
            chatGptLinked = ChatGptSubscription.isLinked(context),
            chatGptModel = ChatGptSubscription.model(context),
            chatGptEffort = ChatGptSubscription.effort(context),
            chatGptConfirmed = ChatGptSubscription.confirmed(context),
            messages = chat,
            lastEmergencyAt = legacy?.optLong("lastEmergencyAt", 0L) ?: 0L,
            pendingExtensionMinutes = legacy?.optInt("pendingExtensionMinutes", 0) ?: 0,
            timeBudgetDay = legacy?.optString("timeBudgetDay", "") ?: "",
            timeBudgetUsed = legacy?.optInt("timeBudgetUsed", 0) ?: 0,
            chatPointsBudgetDay = meta.chatPointsBudgetDay,
            chatPointsBudgetUsed = meta.chatPointsBudgetUsed,
            bridgeSettlementEpoch = meta.bridgeSettlementEpoch,
            bridgeTimerRevision = meta.bridgeTimerRevision,
            bridgeTimerOwned = meta.bridgeTimerOwned,
            bridgeTimerAdjustmentSeconds = meta.bridgeTimerAdjustmentSeconds,
            bridgeTimerStartedAtMillis = meta.bridgeTimerStartedAtMillis,
            vaultGrantUntil = legacy?.optLong("vaultGrantUntil", 0L) ?: 0L,
            proofChecksEnabled = meta.proofChecksEnabled,
            proofCheck = meta.proofCheckJson?.let(::proofCheckFromJson),
            proofChancePercentPerHour = meta.proofChancePercentPerHour,
            proofQuietStartHour = meta.proofQuietStartHour,
            proofQuietEndHour = meta.proofQuietEndHour,
            proofFailurePenaltyMinutes = meta.proofFailurePenaltyMinutes,
            proofHistory = dao.getProofLogs().map { it.toProofLog() },
            selectedCase = runCatching { CaseType.valueOf(meta.selectedCase) }.getOrDefault(CaseType.Denial),
        )
    }

    private fun loadLegacyJson(json: String): Result<AppState> = runCatching {
        val root = JSONObject(json)
        AppState(
            tasks = root.getJSONArray("tasks").mapObjects { task ->
                val legacyRewardBoxes = task.optInt("rewardBoxes", 0)
                val difficulty = runCatching {
                    MissionDifficulty.valueOf(task.optString("difficulty"))
                }.getOrNull() ?: legacyDifficulty(legacyRewardBoxes)
                val status = runCatching {
                    MissionValidationStatus.valueOf(task.optString("validationStatus"))
                }.getOrNull() ?: if (task.has("rewardTokens") || legacyRewardBoxes > 0) {
                    MissionValidationStatus.Validated
                } else {
                    MissionValidationStatus.Draft
                }
                val source = runCatching {
                    MissionSource.valueOf(task.optString("missionSource", MissionSource.Custom.name))
                }.getOrDefault(MissionSource.Custom)
                DailyTask(
                    id = task.getString("id"),
                    title = task.getString("title"),
                    rewardTokens = task.optInt("rewardTokens", difficulty?.tokens ?: 0),
                    completed = task.getBoolean("completed"),
                    rewardClaimedDay = task.optString("rewardClaimedDay").ifBlank { null },
                    validationStatus = status,
                    difficulty = difficulty,
                    validationReason = task.optString("validationReason").ifBlank { "从旧奖励迁移过来。" },
                    missionSource = source,
                )
            },
            lockedUntilMillis = root.getLong("lockedUntilMillis"),
            lockedSinceMillis = root.optLong("lockedSinceMillis", System.currentTimeMillis()),
            betaTokens = if (root.has("betaTokens")) root.optInt("betaTokens", 0) else root.optInt("availableBoxes", 0) * CaseCostTokens,
            history = root.getJSONArray("history").mapObjects { entry ->
                HistoryEntry(
                    id = entry.getString("id"),
                    title = entry.getString("title"),
                    detail = entry.getString("detail"),
                    minutesDelta = entry.getInt("minutesDelta"),
                    kind = entry.getString("kind"),
                    rarity = entry.optString("rarity").ifBlank { null },
                    timestampMillis = entry.getLong("timestampMillis"),
                    pointsDelta = entry.optInt("pointsDelta", 0),
                )
            },
            discreetMode = root.optBoolean("discreetMode", false),
            lastResetDay = root.optString("lastResetDay", todayKey()),
            onboardingComplete = root.optBoolean("onboardingComplete", false),
            tutorialComplete = root.optBoolean("tutorialComplete", false),
            strictMode = root.optBoolean("strictMode", false),
            geminiApiKey = root.optString("geminiApiKey", ""),
            aiProvider = root.optString("aiProvider", "grok"),
            proofSubject = root.optString("proofSubject", ProofSubject.LOCKBOX.storage),
            grokLinked = false,
            grokModel = root.optString("grokModel", "grok-4.7"),
            lastEmergencyAt = root.optLong("lastEmergencyAt", 0L),
            pendingExtensionMinutes = root.optInt("pendingExtensionMinutes", 0),
            timeBudgetDay = root.optString("timeBudgetDay", ""),
            timeBudgetUsed = root.optInt("timeBudgetUsed", 0),
            chatPointsBudgetDay = root.optString("chatPointsBudgetDay", ""),
            chatPointsBudgetUsed = root.optInt("chatPointsBudgetUsed", 0),
            vaultGrantUntil = root.optLong("vaultGrantUntil", 0L),
            proofChecksEnabled = root.optBoolean("proofChecksEnabled", false),
            proofChancePercentPerHour = root.optInt("proofChancePercentPerHour", 8).coerceIn(0, 100),
            proofQuietStartHour = root.optInt("proofQuietStartHour", 0).coerceIn(0, 23),
            proofQuietEndHour = root.optInt("proofQuietEndHour", 0).coerceIn(0, 23),
            proofFailurePenaltyMinutes = root.optInt("proofFailurePenaltyMinutes", 0).let { minutes ->
                if (minutes in listOf(0, 30, 60, 1.daysMinutes)) minutes else 0
            },
            proofHistory = root.optJSONArray("proofHistory")?.mapObjects { log ->
                ProofLog(
                    id = log.optString("id").ifBlank { UUID.randomUUID().toString() },
                    code = log.getString("code"),
                    passed = log.getBoolean("passed"),
                    confidence = log.optDouble("confidence", 0.0).coerceIn(0.0, 1.0),
                    reason = log.optString("reason", "没有保存原因。"),
                    penaltyMinutes = log.optInt("penaltyMinutes", 0),
                    timestampMillis = log.optLong("timestampMillis", System.currentTimeMillis()),
                )
            } ?: emptyList(),
            selectedCase = runCatching { CaseType.valueOf(root.optString("selectedCase", CaseType.Denial.name)) }.getOrDefault(CaseType.Denial),
            proofCheck = root.optJSONObject("proofCheck")?.let { proof ->
                ProofCheck(
                    code = proof.getString("code"),
                    frozenRemainingMillis = proof.getLong("frozenRemainingMillis"),
                    startedAtMillis = proof.getLong("startedAtMillis"),
                    attempts = proof.optInt("attempts", 0),
                    lastMessage = proof.optString("lastMessage").ifBlank { null },
                )
            },
        )
    }
}

private fun AppState.toLegacyJson(): String = JSONObject().apply {
    put(
        "tasks",
        JSONArray().apply {
            tasks.legacyMissions().forEach { task ->
                val taskJson = JSONObject()
                    .put("id", task.id)
                    .put("title", task.title)
                    .put("rewardTokens", task.rewardTokens)
                    .put("completed", task.completed)
                    .put("validationStatus", task.validationStatus.name)
                    .put("missionSource", task.missionSource.name)
                task.rewardClaimedDay?.let { taskJson.put("rewardClaimedDay", it) }
                task.difficulty?.let { taskJson.put("difficulty", it.name) }
                task.validationReason?.let { taskJson.put("validationReason", it) }
                put(taskJson)
            }
        },
    )
    put("lockedUntilMillis", lockedUntilMillis)
    put("lockedSinceMillis", lockedSinceMillis)
    put("betaTokens", betaTokens)
    put(
        "history",
        JSONArray().apply {
            history.forEach { entry ->
                val entryJson = JSONObject()
                    .put("id", entry.id)
                    .put("title", entry.title)
                    .put("detail", entry.detail)
                    .put("minutesDelta", entry.minutesDelta)
                    .put("kind", entry.kind)
                    .put("timestampMillis", entry.timestampMillis)
                    .put("pointsDelta", entry.pointsDelta)
                entry.rarity?.let { entryJson.put("rarity", it) }
                put(entryJson)
            }
        },
    )
    put("discreetMode", discreetMode)
    put("lastResetDay", lastResetDay)
    put("onboardingComplete", onboardingComplete)
    put("tutorialComplete", tutorialComplete)
    put("strictMode", strictMode)
    put("geminiApiKey", geminiApiKey)
    put("aiProvider", aiProvider)
    put("proofSubject", proofSubject)
    put("proofChecksEnabled", proofChecksEnabled)
    put("proofChancePercentPerHour", proofChancePercentPerHour)
    put("proofQuietStartHour", proofQuietStartHour)
    put("proofQuietEndHour", proofQuietEndHour)
    put("proofFailurePenaltyMinutes", proofFailurePenaltyMinutes)
    put(
        "proofHistory",
        JSONArray().apply {
            proofHistory.forEach { log ->
                put(
                    JSONObject()
                        .put("id", log.id)
                        .put("code", log.code)
                        .put("passed", log.passed)
                        .put("confidence", log.confidence)
                        .put("reason", log.reason)
                        .put("penaltyMinutes", log.penaltyMinutes)
                        .put("timestampMillis", log.timestampMillis),
                )
            }
        },
    )
    put("selectedCase", selectedCase.name)
    put("grokModel", grokModel)
    put("lastEmergencyAt", lastEmergencyAt)
    put("pendingExtensionMinutes", pendingExtensionMinutes)
    put("timeBudgetDay", timeBudgetDay)
    put("timeBudgetUsed", timeBudgetUsed)
    put("chatPointsBudgetDay", chatPointsBudgetDay)
    put("chatPointsBudgetUsed", chatPointsBudgetUsed)
    put("vaultGrantUntil", vaultGrantUntil)
    proofCheck?.let { put("proofCheck", JSONObject(it.toJsonString())) }
}.toString()

internal fun AppState.toMetaEntity(): AppMetaEntity =
    AppMetaEntity(
        "state",
        lockedUntilMillis,
        betaTokens,
        discreetMode,
        lastResetDay,
        onboardingComplete,
        tutorialComplete,
        strictMode,
        "",
        proofChecksEnabled,
        proofCheck?.toJsonString(),
        proofChancePercentPerHour.coerceIn(0, 100),
        proofQuietStartHour.coerceIn(0, 23),
        proofQuietEndHour.coerceIn(0, 23),
        proofFailurePenaltyMinutes,
        selectedCase.name,
        0L,
        null,
        null,
        2,
        0,
        chatPointsBudgetDay,
        chatPointsBudgetUsed,
        bridgeSettlementEpoch,
        bridgeTimerRevision = bridgeTimerRevision,
        bridgeTimerOwned = bridgeTimerOwned,
        bridgeTimerAdjustmentSeconds = bridgeTimerAdjustmentSeconds,
        bridgeTimerStartedAtMillis = bridgeTimerStartedAtMillis,
    )

internal fun DailyTask.toEntity(): MissionEntity =
    MissionEntity(
        id = id,
        title = title,
        rewardTokens = rewardTokens,
        completed = completed,
        rewardClaimedDay = rewardClaimedDay,
        validationStatus = validationStatus.name,
        difficulty = difficulty?.name,
        validationReason = validationReason,
        missionSource = missionSource.name,
        bridgeCategory = bridgeCategory,
        bridgeDetails = bridgeDetails,
        bridgeAcceptance = bridgeAcceptance,
        bridgeSchedule = bridgeSchedule,
        bridgeDueAt = bridgeDueAt,
        bridgeRevision = bridgeRevision,
        bridgeArchived = bridgeArchived,
    )

internal fun MissionEntity.toDailyTask(): DailyTask =
    DailyTask(
        id = id,
        title = title,
        rewardTokens = rewardTokens,
        completed = completed,
        rewardClaimedDay = rewardClaimedDay,
        validationStatus = runCatching { MissionValidationStatus.valueOf(validationStatus) }.getOrDefault(MissionValidationStatus.Draft),
        difficulty = difficulty?.let { runCatching { MissionDifficulty.valueOf(it) }.getOrNull() },
        validationReason = validationReason,
        missionSource = runCatching { MissionSource.valueOf(missionSource) }.getOrDefault(MissionSource.Custom),
        bridgeCategory = bridgeCategory,
        bridgeDetails = bridgeDetails,
        bridgeAcceptance = bridgeAcceptance,
        bridgeSchedule = bridgeSchedule,
        bridgeDueAt = bridgeDueAt,
        bridgeRevision = bridgeRevision,
        bridgeArchived = bridgeArchived,
    )

internal fun HistoryEntry.toEntity(): HistoryEntity =
    HistoryEntity(
        id = id,
        title = title,
        detail = detail,
        minutesDelta = minutesDelta,
        kind = kind,
        rarity = rarity,
        timestampMillis = timestampMillis,
        pointsDelta = pointsDelta,
    )

private fun HistoryEntity.toHistoryEntry(): HistoryEntry =
    HistoryEntry(
        id = id,
        title = title,
        detail = detail,
        minutesDelta = minutesDelta,
        kind = kind,
        rarity = rarity,
        timestampMillis = timestampMillis,
        pointsDelta = pointsDelta,
    )

private fun ProofLog.toEntity(): ProofLogEntity =
    ProofLogEntity(
        id = id,
        code = code,
        passed = passed,
        confidence = confidence,
        reason = reason,
        penaltyMinutes = penaltyMinutes,
        timestampMillis = timestampMillis,
    )

private fun ProofLogEntity.toProofLog(): ProofLog =
    ProofLog(
        id = id,
        code = code,
        passed = passed,
        confidence = confidence,
        reason = reason,
        penaltyMinutes = penaltyMinutes,
        timestampMillis = timestampMillis,
    )

private fun ProofCheck.toJsonString(): String =
    JSONObject()
        .put("code", code)
        .put("frozenRemainingMillis", frozenRemainingMillis)
        .put("startedAtMillis", startedAtMillis)
        .put("attempts", attempts)
        .put("lastMessage", lastMessage)
        .toString()

private fun proofCheckFromJson(json: String): ProofCheck? =
    runCatching {
        val proof = JSONObject(json)
        ProofCheck(
            code = proof.getString("code"),
            frozenRemainingMillis = proof.getLong("frozenRemainingMillis"),
            startedAtMillis = proof.getLong("startedAtMillis"),
            attempts = proof.optInt("attempts", 0),
            lastMessage = proof.optString("lastMessage").ifBlank { null },
        )
    }.getOrNull()

internal fun tokenTransactionsFromHistory(history: List<HistoryEntry>): List<TokenTransactionEntity> =
    history.mapNotNull { entry ->
        val earned = Regex("""earned (\d+) BetaTokens|得到 (\d+) Beta 点""").find(entry.detail)?.groupValues
            ?.drop(1)
            ?.firstNotNullOfOrNull { it.toIntOrNull() }
        val spent = Regex("""Cost: (\d+) BetaTokens|for (\d+) BetaTokens|花费 (\d+) Beta 点|花 (\d+) Beta 点""").find(entry.detail)?.groupValues
            ?.drop(1)
            ?.firstNotNullOfOrNull { it.toIntOrNull() }
        val delta = when {
            entry.pointsDelta != 0 -> entry.pointsDelta
            earned != null -> earned
            spent != null -> -spent
            else -> null
        } ?: return@mapNotNull null
        TokenTransactionEntity(
            id = entry.id,
            label = if (entry.kind == "bridge_points") "${entry.title} · ${entry.detail}" else entry.title,
            delta = delta,
            source = entry.kind,
            timestampMillis = entry.timestampMillis,
        )
    }.take(120)

private fun templateTask(title: String, difficulty: MissionDifficulty): DailyTask =
    DailyTask(
        title = title,
        rewardTokens = difficulty.tokens,
        validationStatus = MissionValidationStatus.Validated,
        difficulty = difficulty,
        validationReason = "初始任务。",
        missionSource = MissionSource.Template,
    )

private fun legacyDifficulty(rewardBoxes: Int): MissionDifficulty? =
    when (rewardBoxes) {
        1 -> MissionDifficulty.Easy
        2 -> MissionDifficulty.Medium
        3, 4 -> MissionDifficulty.Hard
        in 5..Int.MAX_VALUE -> MissionDifficulty.Hardcore
        else -> null
    }

private inline fun <T> JSONArray.mapObjects(block: (JSONObject) -> T): List<T> {
    val values = mutableListOf<T>()
    for (index in 0 until length()) values += block(getJSONObject(index))
    return values
}

private val Ink = Color(0xFF07080B)
private val Surface0 = Color(0xFF10121A)
private val Surface1 = Color(0xFF181C27)
private val Surface2 = Color(0xFF1F2435)
private val Surface3 = Color(0xFF252A3E)
private val Rim = Color(0x12FFFFFF)
private val Divider = Color(0x0DFFFFFF)
private val Muted = Color(0xFFB7BDC6)
private val Cyan = Color(0xFF78F5FF)
private val CyanDim = Color(0x3378F5FF)
private val CyanGlow = Color(0x6078F5FF)
private val CyanOnDark = Color(0xFFB8FEFF)
private val Gold = Color(0xFFFFC857)
private val GoldDim = Color(0x30FFC857)
private val Coral = Color(0xFFFF6B6B)
private val CoralDim = Color(0x25FF6B6B)
private val Mint = Color(0xFF68FFCE)
private val MintDim = Color(0x2568FFCE)
private val Violet = Color(0xFFC09AFF)
private val VioletDim = Color(0x25C09AFF)
private val Gold2 = Color(0xFFFFD700)
private val RarityMilSpec = Color(0xFF6DBAFF)
private val RarityRestricted = Color(0xFFC09AFF)
private val RarityClassified = Color(0xFFFFC857)
private val RarityCovert = Color(0xFFFF6B6B)
private val RarityGold = Color(0xFFFFD700)
// Phase 1 compat aliases — screens still reference these until later phases migrate
private val Panel = Surface1
private val PanelAlt = Surface2
private val Charcoal = Surface3
