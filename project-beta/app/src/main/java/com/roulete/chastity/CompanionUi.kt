package com.roulete.chastity

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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

private val Page = Color(0xFF07080B)
private val CardInk = Color(0xFF16181D)
private val Quiet = Color(0xFFB7BDC6)
private val Accent = Color(0xFF78F5FF)

@Composable
internal fun CompanionChatScreen(
    state: AppState,
    busy: Boolean,
    status: String?,
    onSend: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("琉璃子", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black)
        Text("她记得锁定时间、任务和 Beta 点。加减时间和布置任务，要等软件核对后才会生效。", color = Quiet, fontSize = 13.sp)
        LazyColumn(state = listState, modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.messages, key = { "${it.at}-${it.role}-${it.text.hashCode()}" }) { line ->
                val mine = line.role == "user"
                Card(colors = CardDefaults.cardColors(containerColor = if (mine) Color(0xFF12343A) else CardInk)) {
                    Text(
                        when (line.role) {
                            "assistant" -> "琉璃子：${line.text}"
                            "event" -> line.text
                            else -> "我：${line.text}"
                        },
                        color = if (line.role == "event") Accent else Color.White,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
        status?.let { Text(it, color = Quiet, fontSize = 12.sp) }
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("跟她说") },
            minLines = 2,
        )
        Button(
            onClick = {
                val text = draft.trim()
                if (text.isNotBlank()) {
                    draft = ""
                    onSend(text)
                }
            },
            enabled = !busy && draft.isNotBlank() && state.canAskAi(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "她在看…" else "发送") }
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
        Text("登录会打开浏览器。批准后手机会自己收回授权，不需要电脑开着。", color = Quiet, fontSize = 12.sp)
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
