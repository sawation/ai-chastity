package com.roulete.chastity

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Muted = Color(0xFFB7BDC6)
private val Cyan = Color(0xFF78F5FF)
private val Coral = Color(0xFFFF6B6B)

@Composable
internal fun LockBoxPanel(extraMinutes: Int, onBeginLock: (Int) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val session = remember { LockBoxSession(context) }
    DisposableEffect(session) { onDispose { session.close() } }
    var hours by remember { mutableStateOf("1") }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) session.scan() else session.phase = "没有蓝牙权限。"
    }
    fun connectScan() {
        val needed = if (android.os.Build.VERSION.SDK_INT >= 31) {
            arrayOf(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = needed.any {
            context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing) permissions.launch(needed) else session.scan()
    }
    Text("没有锁定。先连接锁盒，打开，放入钥匙，关上，再开始。到点之后也是先连接，再打开取钥匙。", color = Color.White, fontWeight = FontWeight.Bold)
    Text(if (session.connected) "锁盒已连接" else "没有连接", color = if (session.connected) Cyan else Muted, fontWeight = FontWeight.Bold)
    Text(session.phase, color = Muted, fontSize = 13.sp)
    if (extraMinutes > 0) {
        Text("下一次会额外加上 ${extraMinutes / 60} 小时。", color = Coral, fontSize = 13.sp)
    }
    if (session.savedName.isNotBlank()) {
        OutlinedButton(onClick = { session.connectSaved() }, modifier = Modifier.fillMaxWidth()) {
            Text("连接上次的锁盒：${session.savedName}")
        }
    }
    OutlinedButton(onClick = { connectScan() }, modifier = Modifier.fillMaxWidth()) { Text("搜索锁盒") }
    session.devices.forEach { device ->
        TextButton(onClick = { session.connect(device) }, modifier = Modifier.fillMaxWidth()) {
            Text(device.name)
        }
    }
    Button(onClick = { session.requestOpen() }, enabled = session.connected, modifier = Modifier.fillMaxWidth()) {
        Text("打开锁盒")
    }
    OutlinedTextField(
        value = hours,
        onValueChange = { value -> hours = value.filter { it.isDigit() }.take(3) },
        label = { Text("小时") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        onClick = {
            onBeginLock((hours.toIntOrNull() ?: 1).coerceAtLeast(1))
            session.markClosed()
        },
        enabled = session.opened && hours.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("锁盒已关上，开始锁定") }
}
