package com.roulete.chastity.bridge

import android.content.Context
import android.content.pm.PackageManager
import com.roulete.chastity.BuildConfig

internal enum class BridgeSoftwareStatus(val label: String) {
    Available("纯软件构建 · 设备控制能力已从安装包移除"),
    OtherBuild("当前安装包未启用 Bridge 纯软件写入"),
    Bound("此安装保留设备绑定 · Bridge 纯软件写入已关闭"),
    CapabilityMismatch("无法确认安装包能力 · Bridge 纯软件写入已关闭"),
}

internal object BridgeSoftwareRuntime {
    private val prohibitedPermissions = setOf(
        "android.permission.BLUETOOTH",
        "android.permission.BLUETOOTH_ADMIN",
        "android.permission.BLUETOOTH_CONNECT",
        "android.permission.BLUETOOTH_SCAN",
        "android.permission.BLUETOOTH_ADVERTISE",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.NFC",
        "android.permission.UWB_RANGING",
    )
    private val prohibitedFeatures = setOf("android.hardware.bluetooth", "android.hardware.bluetooth_le",
        "android.hardware.nfc", "android.hardware.usb.host", "android.hardware.uwb")

    internal fun evaluate(
        softwareBuild: Boolean, paired: Boolean, permissions: Set<String>, features: Set<String>,
    ): BridgeSoftwareStatus = when {
        !softwareBuild -> BridgeSoftwareStatus.OtherBuild
        paired -> BridgeSoftwareStatus.Bound
        permissions.any { it in prohibitedPermissions } || features.any { it in prohibitedFeatures } ->
            BridgeSoftwareStatus.CapabilityMismatch
        else -> BridgeSoftwareStatus.Available
    }

    @Suppress("DEPRECATION")
    fun status(context: Context): BridgeSoftwareStatus {
        if (!BuildConfig.BRIDGE_SOFTWARE_RUNTIME) return BridgeSoftwareStatus.OtherBuild
        return runCatching {
            val metadata = context.packageManager.getPackageInfo(
                context.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_CONFIGURATIONS,
            )
            val paired = context.getSharedPreferences("roulete_store", Context.MODE_PRIVATE)
                .getString("lockbox_address", null)?.isNotBlank() == true
            evaluate(true, paired, metadata.requestedPermissions.orEmpty().toSet(),
                metadata.reqFeatures.orEmpty().mapNotNull { it.name }.toSet())
        }.getOrDefault(BridgeSoftwareStatus.CapabilityMismatch)
    }
}
