package com.roulete.chastity.bridge

import java.time.Instant
import java.util.UUID
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

internal const val BridgeSandboxOrigin = "https://projectbeta-auth-sandbox.shortdune10.chatgpt.site"
internal const val BridgeMaxPoints = 1_000_000
internal const val BridgeInitialPoints = 100

internal enum class BridgeIssue(val label: String) {
    ExpiredOperation("操作时间不在有效期内，请检查手机时间或重新发起。"),
    Authorization("站点授权或设备授权不可用。请使用新的测试配对码修复。"),
    Conflict("本机和站点版本或回执冲突。本机模拟点数保留。"),
    Temporary("连接暂时不可用，未送达回执仍在本机。"),
    RateLimited("站点限流。已暂停发送，等待站点允许重试。"),
    Protocol("站点返回了不符合阶段一协议的结果。"),
    Origin("请输入经过确认的 HTTPS 测试站源地址。"),
    OriginPinned("已有配对或待补发记录，需要先在原测试站处理。"),
    Storage("本机模拟仓库无法打开，请退出测试页后重试。"),
    CredentialStore("本机安全储存不可用。模拟点数和回执仍保留。"),
    Foreground("测试页离开前台，同步已暂停。"),
    StateConsent("状态读取回执待发送。请单独授权共享对应状态。"),
    TaskConsent("任务读取回执待发送。请单独授权共享普通任务。"),
    Disabled("请先在 Bridge 页面开启测试站连接。"),
    BackgroundDisabled("后台授权已关闭，本次同步停止。"),
    Interrupted("本次同步已取消，已写入的回执保留。"),
    Schedule("系统无法安排后台模拟同步。请重试或使用手动同步。"),
    Expired("设备授权已到期。请使用新的测试配对码。"),
    Provisioning("无法解读设备专用密封文件，或本机不支持指定的加密参数。请检查新请求或改用本人手动输入。"),
    InvalidPairing("请检查站点令牌和一次性配对码。"),
}

internal class BridgeException(val issue: BridgeIssue, val retryAt: Instant? = null) : IllegalStateException(issue.label)

@ConsistentCopyVisibility
internal data class BridgeOrigin private constructor(val value: String, private val url: HttpUrl) {
    fun endpoint(vararg segments: String): HttpUrl = url.newBuilder().addPathSegments("bridge/v1").apply {
        segments.forEach(::addPathSegment)
    }.build()

    fun owns(candidate: HttpUrl): Boolean =
        candidate.scheme == "https" && candidate.host == url.host && candidate.port == url.port &&
            candidate.username.isEmpty() && candidate.password.isEmpty() && candidate.encodedPath.startsWith("/bridge/v1/")

    companion object {
        private val shape = Regex("https://[A-Za-z0-9.-]+(?::[0-9]{1,5})?/?")
        fun parse(raw: String): BridgeOrigin {
            val text = raw.trim()
            if (!shape.matches(text)) throw BridgeException(BridgeIssue.Origin)
            val parsed = try { text.toHttpUrl() } catch (_: IllegalArgumentException) { throw BridgeException(BridgeIssue.Origin) }
            val supplied = text.removePrefix("https://").removeSuffix("/")
            val canonical = parsed.toString().removeSuffix("/")
            // Reject alternate host spellings that OkHttp would silently reinterpret.
            if (!canonical.removePrefix("https://").equals(supplied, ignoreCase = true) &&
                !canonical.removePrefix("https://").equals(supplied.removeSuffix(":443"), ignoreCase = true)
            ) throw BridgeException(BridgeIssue.Origin)
            return BridgeOrigin(canonical, parsed)
        }
    }
}

private val bridgeTokenPattern = Regex("[A-Za-z0-9._~+/-]+={0,4}")
internal fun bridgeTokenValid(value: String) = value.length in 8..4096 && bridgeTokenPattern.matches(value)
internal fun bridgeCodeValid(value: String) = value.matches(Regex("[A-Za-z0-9_-]{4,128}"))

/** Holds the two unrelated authorizations. Never use a generated toString or export these values. */
internal class BridgePairing(
    val origin: BridgeOrigin, val siteToken: String, val deviceToken: String, val expires: Instant,
) {
    init {
        require(bridgeTokenValid(siteToken) && bridgeTokenValid(deviceToken))
    }

    override fun toString() = "BridgePairing(redacted)"
}

internal data class BridgeDeviceGrant(val device: UUID, val expires: Instant, private val token: String) {
    init { require(bridgeTokenValid(token)) }
    fun credentials(origin: BridgeOrigin, siteToken: String) = BridgePairing(origin, siteToken, token, expires)
    override fun toString() = "BridgeDeviceGrant(redacted)"
}

internal data class BridgeDeviceState(val id: UUID, val points: Int, val version: Long, val origin: BridgeOrigin?) {
    init { require(points in 0..BridgeMaxPoints && version >= 0) }
    fun upload() = JSONObject().put("state_version", version).put("points", points)
}

internal data class BridgeRemoteState(val device: UUID, val points: Int, val version: Long, val updated: Instant, val online: Boolean) {
    init { require(points in 0..BridgeMaxPoints && version >= 0) }
}

internal data class BridgeOperation(
    val id: UUID, val key: String, val type: String, val delta: Int, val expected: Long, val created: Instant, val expires: Instant,
) {
    init {
        require(key.matches(Regex("[A-Za-z0-9._:/-]{1,128}")))
        require(type.matches(Regex("[A-Za-z0-9_]{1,48}")) && expected >= 0 && expires > created)
    }
}

internal enum class BridgeReceiptStatus(val wire: String, val label: String) {
    Applied("applied", "已应用"), Rejected("rejected", "本机拒绝"), Expired("expired", "已过期"), Failed("failed", "失败");
    companion object {
        fun from(wire: String) = entries.single { it.wire == wire }
    }
}

internal enum class BridgeReason(val wire: String) {
    Unsupported("unsupported_type"), Delta("delta_out_of_range"), Version("state_version_mismatch"),
    Range("points_out_of_range"), Expired("operation_expired"), Clock("invalid_clock"), Limit("state_version_exhausted");
    companion object { fun from(wire: String) = entries.single { it.wire == wire } }
}

internal data class BridgeReceipt(
    val operation: UUID, val status: BridgeReceiptStatus, val before: Int, val after: Int, val version: Long, val reason: BridgeReason? = null,
) {
    init { require(before in 0..BridgeMaxPoints && after in 0..BridgeMaxPoints && version >= 0) }

    fun json() = JSONObject().put("operation_id", operation.toString()).put("status", status.wire)
        .put("before_points", before).put("after_points", after).put("state_version", version).put("reason", reason?.wire)

    fun matches(ack: BridgeAck) = operation == ack.operation && status == ack.status && version == ack.version && after == ack.points
}

internal data class BridgeAck(val operation: UUID, val status: BridgeReceiptStatus, val version: Long, val points: Int) {
    init { require(version >= 0 && points in 0..BridgeMaxPoints) }
}

internal data class BridgeOperationStatus(val id: UUID, val status: String, val delta: Int, val expectedVersion: Long)
internal data class BridgeLocalRecord(val receipt: BridgeReceipt, val pending: Boolean, val expires: Instant)
