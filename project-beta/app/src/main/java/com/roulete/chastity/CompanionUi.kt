package com.roulete.chastity

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val Page = Color(0xFF07080B)
private val CardInk = Color(0xFF16181D)
private val Quiet = Color(0xFFB7BDC6)
private val Accent = Color(0xFF78F5FF)

@Composable
internal fun CompanionChatScreen(
    messages: List<ChatLine>,
    busy: Boolean,
    status: String?,
    sendAvailable: Boolean,
    attachmentsAllowed: Boolean,
    feedbackEnabled: Boolean,
    historyOnly: Boolean = false,
    latestSpokenReplyId: String?,
    toolbar: @Composable () -> Unit,
    onReplyVersions: (ChatLine) -> Unit,
    onReplyPrompt: (ChatLine) -> Unit,
    onArchiveFeedback: ((ChatLine) -> Unit)?,
    onSend: (String, List<Bitmap>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf("") }
    var speakBack by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var voiceNote by remember { mutableStateOf<String?>(null) }
    var confirmPhotoSend by remember { mutableStateOf(false) }
    val photos = remember { mutableStateListOf<Bitmap>() }
    val listState = rememberLazyListState()
    val feedbackStore = remember(context, feedbackEnabled) {
        if (feedbackEnabled) ExpressionFeedbackStore(context.applicationContext) else null
    }
    val expressionTurns = remember(messages) { messages.indices.map { expressionTurnAt(messages, it) } }
    val feedbackIds = remember(expressionTurns, feedbackStore) {
        feedbackStore?.observeRatedIds(expressionTurns.mapNotNull { it?.messageId })
    }
    val ratedIds = if (feedbackIds == null) emptySet() else feedbackIds.collectAsState(initial = emptyList()).value
    var feedbackMessageId by remember { mutableStateOf<String?>(null) }
    val feedbackIndex = feedbackMessageId?.let { id -> expressionTurns.indexOfFirst { it?.messageId == id } } ?: -1
    expressionTurns.getOrNull(feedbackIndex)?.takeIf { feedbackStore != null }?.let { turn ->
        ExpressionFeedbackDialog(
            turn = turn,
            previousTurn = expressionTurns.getOrNull(feedbackIndex - 2),
            store = checkNotNull(feedbackStore),
            onClose = { feedbackMessageId = null },
        )
    }
    var spokenId by remember { mutableStateOf(messages.lastOrNull { it.role == "assistant" }?.id) }
    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        } else {
            null
        }
    }
    var ttsReady by remember { mutableStateOf(false) }
    val speaker = remember {
        lateinit var engine: TextToSpeech
        engine = TextToSpeech(context) { ready ->
            if (ready == TextToSpeech.SUCCESS) {
                ttsReady = engine.setLanguage(Locale.SIMPLIFIED_CHINESE) >= TextToSpeech.LANG_AVAILABLE
                val voices = runCatching { engine.voices.orEmpty() }.getOrDefault(emptySet())
                val voice = voices.firstOrNull { candidate ->
                    candidate.locale.language == "zh" && candidate.name.contains("female", ignoreCase = true)
                } ?: voices.firstOrNull { it.locale.language == "zh" }
                if (voice != null) runCatching { engine.voice = voice }
            }
        }
        engine
    }
    DisposableEffect(recognizer, speaker) {
        onDispose {
            recognizer?.destroy()
            speaker.stop()
            speaker.shutdown()
        }
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            listening = startChatSpeech(recognizer, { voiceNote = it }, {
                listening = false
                draft = if (draft.isBlank()) it else "${draft.trim()} $it"
                voiceNote = null
            }, {
                listening = false
                voiceNote = it
            })
        } else {
            voiceNote = "没有麦克风权限。"
        }
    }
    val galleryAvailable = remember(context) {
        Intent(Intent.ACTION_GET_CONTENT).setType("image/*").resolveActivity(context.packageManager) != null
    }
    val cameraAvailable = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) &&
            Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(context.packageManager) != null
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val selected = uris.take((4 - photos.size).coerceAtLeast(0))
        scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                selected.mapNotNull { uri ->
                    runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
                }
            }
            addChatPhotos(photos, decoded)
            if (photos.size >= 4) voiceNote = "一次最多四张。"
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) addChatPhotos(photos, listOf(bitmap))
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) camera.launch(null) else voiceNote = "没有相机权限。"
    }
    LaunchedEffect(messages.lastOrNull()?.id) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }
    LaunchedEffect(latestSpokenReplyId, speakBack) {
        val last = messages.lastOrNull() ?: return@LaunchedEffect
        if (!speakBack || last.role != "assistant" || last.id != latestSpokenReplyId || last.id == spokenId) return@LaunchedEffect
        spokenId = last.id
        speaker.speak(last.chosenReply().text, TextToSpeech.QUEUE_FLUSH, null, "ruriko")
    }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        toolbar()
        LazyColumn(state = listState, modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(messages, key = { _, line -> line.id }) { index, line ->
                val mine = line.role == "user"
                Card(colors = CardDefaults.cardColors(containerColor = if (mine) Color(0xFF12343A) else CardInk)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        line.imagePath?.let { path ->
                            val bitmap = remember(path) {
                                localChatAttachment(context.filesDir, path)?.let { BitmapFactory.decodeFile(it.path) }
                            }
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "聊天附件",
                                    modifier = Modifier.fillMaxWidth().height(220.dp),
                                    contentScale = ContentScale.Fit,
                                )
                            } else Text("本机附件不可用", color = Quiet, fontSize = 12.sp)
                        }
                        Text(
                            when (line.role) {
                                "assistant" -> line.chosenReply().text
                                "event" -> line.text
                                else -> line.text
                            },
                            color = if (line.role == "event") Accent else Color.White,
                        )
                        if (line.role == "assistant") {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(enabled = !busy, onClick = { onReplyPrompt(line) }) { Text("提示词") }
                                if (!historyOnly && expressionTurns[index] != null) {
                                    TextButton(enabled = !busy, onClick = { onReplyVersions(line) }) { Text("版本") }
                                    if (feedbackStore != null) {
                                        TextButton(enabled = !busy, onClick = { feedbackMessageId = expressionTurns[index]?.messageId }) {
                                            Text(if (expressionTurns[index]?.messageId in ratedIds) "编辑评价" else "评价")
                                        }
                                    } else if (onArchiveFeedback != null) {
                                        TextButton(enabled = !busy, onClick = { onArchiveFeedback(line) }) { Text("评价") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        status?.let { Text(it, color = Quiet, fontSize = 12.sp) }
        if (historyOnly) return@Column
        voiceNote?.let { Text(it, color = Quiet, fontSize = 12.sp) }
        if (photos.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                photos.forEachIndexed { index, bitmap ->
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "待发送的第 ${index + 1} 张",
                        modifier = Modifier.size(72.dp),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            TextButton(onClick = { photos.clear() }) { Text("清掉照片") }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
            if (attachmentsAllowed && galleryAvailable) TextButton(onClick = { gallery.launch("image/*") }, enabled = !busy) { Text("相册") }
            if (attachmentsAllowed && cameraAvailable) TextButton(
                onClick = {
                    if (context.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        camera.launch(null)
                    } else {
                        cameraPermission.launch(android.Manifest.permission.CAMERA)
                    }
                },
                enabled = !busy,
            ) { Text("拍照") }
            if (recognizer != null) TextButton(
                onClick = {
                    if (listening) {
                        recognizer?.stopListening()
                        listening = false
                        return@TextButton
                    }
                    if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        listening = startChatSpeech(recognizer, { voiceNote = it }, {
                            listening = false
                            draft = if (draft.isBlank()) it else "${draft.trim()} $it"
                            voiceNote = null
                        }, {
                            listening = false
                            voiceNote = it
                        })
                    } else {
                        microphone.launch(android.Manifest.permission.RECORD_AUDIO)
                    }
                },
                enabled = !busy,
            ) { Text(if (listening) "停止" else "说话") }
            if (ttsReady) FilterChip(selected = speakBack, onClick = {
                speakBack = !speakBack
                if (!speakBack) speaker.stop()
            }, label = { Text("她出声") })
        }
        fun submit() {
            val text = draft.trim()
            if (!sendAvailable || busy || (text.isBlank() && photos.isEmpty())) return
            val sending = photos.toList()
            draft = ""
            photos.clear()
            recognizer?.stopListening()
            listening = false
            onSend(text, sending)
        }
        if (confirmPhotoSend) {
            AlertDialog(
                onDismissRequest = { confirmPhotoSend = false },
                title = { Text("发送所选普通图片？") },
                text = { Text("本次会将所选图片和文字发给当前 ChatGPT 模型。请只发送普通图片。") },
                confirmButton = {
                    TextButton(onClick = { confirmPhotoSend = false; submit() }) { Text("确认发送") }
                },
                dismissButton = { TextButton(onClick = { confirmPhotoSend = false }) { Text("取消") } },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.length <= DialogueV2InputLimit) draft = it },
                modifier = Modifier.weight(1f),
                label = { Text(if (listening) "正在听…" else "消息") },
                maxLines = 4,
            )
            Button(
                onClick = { if (photos.isNotEmpty()) confirmPhotoSend = true else submit() },
                enabled = !busy && sendAvailable && (draft.isNotBlank() || photos.isNotEmpty()),
            ) { Text(if (busy) "发送中" else "发送") }
        }
    }
}

private fun addChatPhotos(target: MutableList<Bitmap>, incoming: List<Bitmap>) {
    incoming.forEach { bitmap ->
        if (target.size >= 4) return
        target.add(bitmap)
    }
}

private fun startChatSpeech(
    recognizer: SpeechRecognizer?,
    onPartial: (String) -> Unit,
    onDone: (String) -> Unit,
    onError: (String) -> Unit,
): Boolean {
    if (recognizer == null) {
        onError("这部手机没有语音识别。")
        return false
    }
    recognizer.setRecognitionListener(object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onError(error: Int) {
            onError(
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有听到。"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "没有麦克风权限。"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别连不上。"
                    else -> "语音没有完成。"
                },
            )
        }
        override fun onResults(results: Bundle?) {
            val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (heard.isBlank()) onError("没有听到。") else onDone(heard)
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val heard = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (heard.isNotBlank()) onPartial(heard)
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    })
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
    }
    return runCatching {
        recognizer.startListening(intent)
        true
    }.getOrElse {
        onError("语音没有开始。")
        false
    }
}

@Composable
internal fun VaultScreen(grantUntil: Long, onGrantUsed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(VaultStore.list(context)) }
    var thumbs by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    var viewing by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
            if (bitmap == null) {
                status = "这张图没有读出来。"
                return@launch
            }
            withContext(Dispatchers.IO) { VaultStore.import(context, bitmap) }
            items = VaultStore.list(context)
            status = "已经放进收藏。列表里只显示模糊图。"
        }
    }
    LaunchedEffect(items) {
        thumbs = withContext(Dispatchers.IO) {
            items.associate { it.id to (VaultStore.thumbnail(context, it.id) ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }
    }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("收藏", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black)
        Text(
            if (grantUntil > System.currentTimeMillis()) "她给了一次观看资格。点开一张原图后，资格就用掉。" else "原图加密留在这部手机上。没有她给的资格时，只能看到模糊图。",
            color = Quiet,
            fontSize = 13.sp,
        )
        OutlinedButton(onClick = { picker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) { Text("导入图片") }
        status?.let { Text(it, color = Quiet, fontSize = 12.sp) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items, key = { it.id }) { item ->
                Card(colors = CardDefaults.cardColors(containerColor = CardInk), onClick = {
                    if (grantUntil <= System.currentTimeMillis()) {
                        status = "现在只能看模糊图。让她在聊天里给一次观看资格。"
                        return@Card
                    }
                    scope.launch {
                        val original = withContext(Dispatchers.IO) { VaultStore.original(context, item.id) }
                        viewing = original
                        if (original != null) onGrantUsed()
                    }
                }) {
                    thumbs[item.id]?.let { bitmap ->
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "模糊收藏",
                            modifier = Modifier.fillMaxWidth().height(180.dp),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
        }
    }
    viewing?.let { bitmap ->
        Dialog(onDismissRequest = { viewing = null }) {
            Image(bitmap = bitmap.asImageBitmap(), contentDescription = "收藏原图", modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun ChatGptLoginPanel(
    linked: Boolean,
    model: String,
    effort: String,
    onLinked: (Boolean) -> Unit,
    onSelection: (String, String) -> Unit,
    onConfirmed: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(if (linked) "已登录 ChatGPT。" else "还没有登录。") }
    var busy by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<ChatModelChoice>>(emptyList()) }
    var confirmed by remember { mutableStateOf(ChatGptSubscription.confirmed(context)) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(status, color = Quiet, fontSize = 13.sp)
        Text("在浏览器批准授权后，按返回键回到 Project Beta。", color = Quiet, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                busy = true
                status = "正在打开 ChatGPT 登录页。"
                scope.launch {
                    val result = runCatching { withContext(Dispatchers.IO) { ChatGptSubscription.signIn(context) } }
                    busy = false
                    result.onSuccess {
                        onLinked(true)
                        status = "已登录。接下来选择模型和思考强度。"
                    }.onFailure { status = it.message ?: "登录没有完成。" }
                }
            }) { Text(if (linked) "重新登录" else "登录 ChatGPT") }
            if (linked) {
                OutlinedButton(onClick = {
                    ChatGptSubscription.logout(context)
                    choices = emptyList()
                    onLinked(false)
                    onSelection("", "")
                    status = "已退出 ChatGPT。"
                }) { Text("退出") }
            }
        }
        if (linked) {
            FilterChip(
                selected = confirmed,
                onClick = {
                    confirmed = !confirmed
                    ChatGptSubscription.confirm(context, confirmed)
                    onConfirmed(confirmed)
                },
                label = { Text(if (confirmed) "已确认使用订阅额度" else "确认使用订阅额度") },
            )
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val result = runCatching { withContext(Dispatchers.IO) { ChatGptSubscription.models(context) } }
                    busy = false
                    result.onSuccess {
                        choices = it
                        status = if (it.isEmpty()) "这个账号没有返回可选模型。" else "选一个模型，再选思考强度。"
                    }.onFailure { status = it.message ?: "没有读到模型。" }
                }
            }) { Text("读取可用模型") }
            choices.forEach { choice ->
                FilterChip(
                    selected = model == choice.id,
                    onClick = {
                        val nextEffort = choice.efforts.firstOrNull().orEmpty()
                        scope.launch {
                            val result = runCatching { withContext(Dispatchers.IO) { ChatGptSubscription.select(context, choice.id, nextEffort) } }
                            result.onSuccess { onSelection(choice.id, nextEffort) }
                                .onFailure { status = it.message ?: "没有切换成功。" }
                        }
                    },
                    label = { Text(choice.label) },
                )
                if (model == choice.id && choice.efforts.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        choice.efforts.forEach { level ->
                            FilterChip(
                                selected = effort == level,
                                onClick = {
                                    scope.launch {
                                        val result = runCatching { withContext(Dispatchers.IO) { ChatGptSubscription.select(context, choice.id, level) } }
                                        result.onSuccess { onSelection(choice.id, level) }
                                            .onFailure { status = it.message ?: "没有切换成功。" }
                                    }
                                },
                                label = { Text(level) },
                            )
                        }
                    }
                }
            }
        }
    }
}
