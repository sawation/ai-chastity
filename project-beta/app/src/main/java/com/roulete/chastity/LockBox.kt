package com.roulete.chastity

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class LockBoxDevice(val name: String, val address: String)

internal class LockBoxSession(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val manager = app.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? = manager?.adapter
    private var gatt: BluetoothGatt? = null
    private var scanning = false

    var phase by mutableStateOf("没有连接")
    var connected by mutableStateOf(false)
    var opened by mutableStateOf(false)
    var devices by mutableStateOf<List<LockBoxDevice>>(emptyList())
    var savedName by mutableStateOf(saved()?.first.orEmpty())

    fun saved(): Pair<String, String>? {
        val prefs = app.getSharedPreferences("roulete_store", Context.MODE_PRIVATE)
        val address = prefs.getString("lockbox_address", null) ?: return null
        val name = prefs.getString("lockbox_name", null) ?: "锁盒"
        return name to address
    }

    fun remember(device: LockBoxDevice) {
        app.getSharedPreferences("roulete_store", Context.MODE_PRIVATE).edit()
            .putString("lockbox_address", device.address)
            .putString("lockbox_name", device.name)
            .apply()
        savedName = device.name
    }

    @SuppressLint("MissingPermission")
    fun scan() {
        val radio = adapter
        if (radio == null || !radio.isEnabled) {
            phase = "请先打开手机蓝牙。"
            return
        }
        val scanner = radio.bluetoothLeScanner ?: run {
            phase = "这部手机不能搜索低功耗蓝牙。"
            return
        }
        devices = emptyList()
        opened = false
        phase = "正在搜索锁盒…"
        if (scanning) scanner.stopScan(scanCallback)
        scanning = true
        scanner.startScan(
            null,
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            scanCallback,
        )
        main.postDelayed({
            if (scanning) stopScan()
            if (!connected && phase == "正在搜索锁盒…") phase = if (devices.isEmpty()) "附近没有锁盒。" else "选择你的锁盒。"
        }, 8_000)
    }

    @SuppressLint("MissingPermission")
    fun connect(device: LockBoxDevice) {
        val radio = adapter
        if (radio == null || !radio.isEnabled) {
            phase = "请先打开手机蓝牙。"
            return
        }
        stopScan()
        closeGatt()
        remember(device)
        opened = false
        connected = false
        phase = "正在连接${device.name}…"
        val remote = radio.getRemoteDevice(device.address)
        gatt = remote.connectGatt(app, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun connectSaved() {
        val saved = saved() ?: run {
            phase = "还没有选过锁盒。"
            return
        }
        connect(LockBoxDevice(saved.first, saved.second))
    }

    @SuppressLint("MissingPermission")
    fun requestOpen() {
        if (!connected) {
            phase = "没有连接"
            return
        }
        opened = false
        phase = "锁盒已连接。这只锁盒的开锁指令还没配对，所以没有让它打开。把列表里的名字发我。"
    }

    fun markClosed() {
        opened = false
        phase = "没有连接"
        close()
    }

    @SuppressLint("MissingPermission")
    fun close() {
        stopScan()
        closeGatt()
        connected = false
        opened = false
        if (phase.startsWith("锁盒已连接") || phase.startsWith("正在连接")) phase = "没有连接"
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        val current = gatt
        gatt = null
        runCatching {
            current?.disconnect()
            current?.close()
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val name = result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                ?: device.name?.takeIf { it.isNotBlank() }
                ?: "未命名设备"
            main.post {
                if (devices.none { it.address == address }) {
                    devices = devices + LockBoxDevice(name, address)
                }
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connected = true
                    phase = "锁盒已连接"
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected = false
                    opened = false
                    phase = "没有连接"
                }
            }
        }
    }
}
