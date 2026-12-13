package com.roulete.chastity.bridge

import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal interface BridgePeer {
    suspend fun pair(origin: BridgeOrigin, siteToken: String, device: UUID, code: String): BridgeDeviceGrant
    suspend fun state(auth: BridgePairing): BridgeRemoteState?
    suspend fun publish(auth: BridgePairing, state: BridgeDeviceState): BridgeRemoteState
    suspend fun claim(auth: BridgePairing): BridgeOperation?
    suspend fun receipt(auth: BridgePairing, receipt: BridgeReceipt): BridgeAck
    suspend fun operation(auth: BridgePairing, id: UUID): BridgeOperationStatus
    suspend fun rotate(auth: BridgePairing): BridgeDeviceGrant
    suspend fun revoke(auth: BridgePairing)
}

internal interface BridgeSandboxDraftPeer {
    suspend fun claimSandboxDraft(auth: BridgePairing, device: UUID, revisions: Boolean, softwareCompletion: Boolean = false, pointsAdjustment: Boolean = false, timerAdjustment: Boolean = false, taskRead: Boolean = false, taskWrites: Set<BridgeOrdinaryTaskAction> = emptySet(), walletRead: Boolean = false, timerRead: Boolean = false, draftActions: List<String>? = null, held: List<String>? = null): BridgeDraftRequest?
    suspend fun acknowledgeSandboxDraft(auth: BridgePairing, receipt: BridgeDraftReceipt)
}

private class BridgeAuthorityException : IOException()

internal class BridgeApi(
    client: OkHttpClient = OkHttpClient(),
    private val meter: BridgeTrafficMeter? = null,
    private val now: () -> Instant = Instant::now,
    private val foreground: () -> Boolean,
) : BridgePeer, BridgeSandboxDraftPeer {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .cookieJar(CookieJar.NO_COOKIES).cache(null).callTimeout(12, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            if (!foreground()) throw IOException("Bridge not foreground")
            val request = chain.request()
            val pinned = request.tag(BridgeOrigin::class.java)
            val defaultPort = request.url.port == 443
            val authority = request.url.host + if (defaultPort) "" else ":${request.url.port}"
            if (pinned?.owns(request.url) != true || request.header("Host") != authority ||
                request.header("Authorization") != null || request.header("Cookie") != null) {
                throw BridgeAuthorityException()
            }
            chain.proceed(request)
        }.build()

    override suspend fun pair(origin: BridgeOrigin, siteToken: String, device: UUID, code: String): BridgeDeviceGrant {
        if (!bridgeTokenValid(siteToken) || !bridgeCodeValid(code)) throw BridgeException(BridgeIssue.InvalidPairing)
        val input = JSONObject().put("device_id", device.toString()).put("code", code)
        return required(origin, siteToken, null, listOf("pair"), "POST", input, setOf(201)).grant()
    }

    override suspend fun state(auth: BridgePairing): BridgeRemoteState? =
        send(auth.origin, auth.siteToken, auth.deviceToken, listOf("state"), "GET", null, setOf(200), absent = true)?.state()

    override suspend fun publish(auth: BridgePairing, state: BridgeDeviceState): BridgeRemoteState =
        requireNotNull(send(auth.origin, auth.siteToken, auth.deviceToken, listOf("state"), "PUT", state.upload(), setOf(200, 201))).state()

    override suspend fun claim(auth: BridgePairing): BridgeOperation? {
        val response = device(auth, "claim")
        return parse {
            when (val item = response.get("operation")) {
                JSONObject.NULL -> null
                is JSONObject -> item.operation()
                else -> error("invalid operation envelope")
            }
        }
    }

    override suspend fun receipt(auth: BridgePairing, receipt: BridgeReceipt): BridgeAck = parse(
        device(auth, "receipt", receipt.json()),
    ) { BridgeAck(uuid("operation_id"), BridgeReceiptStatus.from(string("status")), long("state_version"), int("points")) }

    override suspend fun operation(auth: BridgePairing, id: UUID): BridgeOperationStatus {
        val response = required(auth.origin, auth.siteToken, auth.deviceToken, listOf("operations", id.toString()), "GET", null, setOf(200))
        return parse(response) {
            val identifier = uuid("operation_id")
            val status = string("status")
            val expected = long("expected_state_version")
            check(identifier == id && expected >= 0 && status in setOf("pending", "queued", "processing", "applied", "rejected", "expired", "failed", "cancelled"))
            BridgeOperationStatus(identifier, status, int("delta"), expected)
        }
    }

    override suspend fun rotate(auth: BridgePairing): BridgeDeviceGrant = device(auth, "rotate", success = setOf(200, 201)).grant()

    override suspend fun revoke(auth: BridgePairing) {
        val response = device(auth, "revoke")
        parse { check(response.get("revoked") == true) }
    }

    override suspend fun claimSandboxDraft(auth: BridgePairing, device: UUID, revisions: Boolean, softwareCompletion: Boolean, pointsAdjustment: Boolean, timerAdjustment: Boolean, taskRead: Boolean, taskWrites: Set<BridgeOrdinaryTaskAction>, walletRead: Boolean, timerRead: Boolean, draftActions: List<String>?, held: List<String>?): BridgeDraftRequest? {
        val input = JSONObject().apply {
            held?.let { put("held_operation_ids", org.json.JSONArray(it)) }
            draftActions?.let { put("draft_actions", org.json.JSONArray(it)) }
            if (revisions) put("revision_protocol", 1)
            if (softwareCompletion) {
                put("software_completion", 1)
                put("software_batch", 1)
                if (held != null) put("completion_protocol", 2)
            }
            if (pointsAdjustment) put("software_points", 1)
            if (timerAdjustment) put("software_timer", 1)
            if (taskRead) put("software_task_read", 1)
            if (taskWrites.any { it.editsContent }) put("software_life", 1)
            taskWrites.filterNot { it.readsText }.forEach { put("software_task_${it.wire}", 1) }
            if (walletRead) put("software_wallet_read", 1)
            if (timerRead) put("software_timer_read", 1)
        }
        val response = sandboxDraft(auth, "claim", input)
        return parse {
            when (val operation = response.get("operation")) {
                JSONObject.NULL -> null
                is JSONObject -> operation.decodeSandboxDraft(device, revisions, softwareCompletion, pointsAdjustment, timerAdjustment, taskRead, taskWrites, walletRead, timerRead)
                    .also { check(held == null || !it.softwareCompletion || operation.has("recovered_claim")) }
                    .let { if (held == null) it.copy(wire = null) else it }
                else -> error("invalid draft envelope")
            }
        }
    }

    override suspend fun acknowledgeSandboxDraft(auth: BridgePairing, receipt: BridgeDraftReceipt) {
        val status = receipt.outcome ?: "applied"
        val input = JSONObject().put("operation_id", receipt.operationId)
            .put("idempotency_key", receipt.idempotencyKey).put("status", status)
            .put("recorded_at", Instant.ofEpochMilli(receipt.recordedAt).toString())
        receipt.reason?.let { input.put("reason", it) }
        receipt.taskRevision?.let { input.put("task_revision", it) }
        receipt.earnedPoints?.let { input.put("earned_points", it) }
        receipt.pointsDelta?.let { input.put("points_delta", it) }
        receipt.balanceVersion?.let { input.put("balance_version", it) }
        receipt.timerVersion?.let { input.put("timer_version", it) }
        receipt.timerBeforeEndMillis?.let { input.put("before_end_millis", it) }
        receipt.timerAfterEndMillis?.let { input.put("after_end_millis", it) }
        receipt.timerBeforeRemainingSeconds?.let { input.put("before_remaining_seconds", it) }
        receipt.timerAfterRemainingSeconds?.let { input.put("after_remaining_seconds", it) }
        receipt.taskReportJson?.let {
            val report = JSONObject(it)
            val field = when {
                report.has("batch") -> "batch_report"
                receipt.earnedPoints != null || report.has("task_ref") -> "completion_report"
                else -> "task_report"
            }
            input.put(field, report)
        }
        receipt.stateReportJson?.let { input.put("state_report", JSONObject(it)) }
        val response = sandboxDraft(auth, "receipt", input)
        parse(response) { check(string("operation_id") == receipt.operationId && string("status") == status) }
    }

    private suspend fun sandboxDraft(auth: BridgePairing, action: String, body: JSONObject): JSONObject {
        if (auth.origin.value != BridgeSandboxOrigin) throw BridgeException(BridgeIssue.OriginPinned)
        return required(auth.origin, auth.siteToken, auth.deviceToken, listOf("task-drafts", action), "POST", body, setOf(200))
    }

    private suspend fun device(auth: BridgePairing, path: String, body: JSONObject = JSONObject(), success: Set<Int> = setOf(200)) =
        required(auth.origin, auth.siteToken, auth.deviceToken, listOf(path), "POST", body, success)

    private suspend fun required(origin: BridgeOrigin, site: String, token: String?, segments: List<String>, method: String,
        body: JSONObject?, success: Set<Int>) = requireNotNull(send(origin, site, token, segments, method, body, success))

    private suspend fun send(
        origin: BridgeOrigin, site: String, token: String?, segments: List<String>, method: String, body: JSONObject?,
        success: Set<Int>, absent: Boolean = false,
    ): JSONObject? = suspendCancellableCoroutine { next ->
        if (!foreground()) {
            next.resumeWithException(BridgeException(BridgeIssue.Foreground))
            return@suspendCancellableCoroutine
        }
        val target = origin.endpoint(*segments.toTypedArray())
        check(origin.owns(target) && bridgeTokenValid(site) && (token == null || bridgeTokenValid(token)))
        val request = Request.Builder().url(target).tag(BridgeOrigin::class.java, origin).header("Accept", "application/json")
            .header("OAI-Sites-Authorization", "Bearer $site").apply {
                token?.let { header("X-ProjectBeta-Device", it) }
            }.method(method, body?.toString()?.toRequestBody("application/json".toMediaType())).build()
        val call = http.newCall(request)
        meter?.countCall(request.body?.contentLength()?.coerceAtLeast(0L) ?: 0)
        next.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (next.isActive) next.resumeWithException(BridgeException(
                    when {
                        e is BridgeAuthorityException -> BridgeIssue.Origin
                        !foreground() -> BridgeIssue.Foreground
                        else -> BridgeIssue.Temporary
                    },
                ))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { result ->
                    try {
                        val code = result.code
                        if (!foreground()) throw BridgeException(BridgeIssue.Foreground)
                        if (!origin.owns(result.request.url) || code in 300..399) throw BridgeException(BridgeIssue.Origin)
                        val decoded = when {
                            code in success -> {
                                val source = result.body?.source() ?: throw BridgeException(BridgeIssue.Protocol)
                                if (source.request(65_537)) throw BridgeException(BridgeIssue.Protocol)
                                val payload = source.readByteArray()
                                meter?.countResponse(payload.size.toLong())
                                parse { JSONObject(payload.toString(Charsets.UTF_8)) }
                            }
                            code == 404 && absent -> null
                            code == 401 || code == 403 -> throw BridgeException(BridgeIssue.Authorization)
                            code == 409 -> throw BridgeException(BridgeIssue.Conflict)
                            code == 429 -> throw BridgeException(BridgeIssue.RateLimited, bridgeRetryAfter(result.header("Retry-After"), now()))
                            code == 408 || code in 500..599 -> throw BridgeException(BridgeIssue.Temporary)
                            segments.singleOrNull() == "pair" && code in setOf(400, 404, 410, 422) -> throw BridgeException(BridgeIssue.InvalidPairing)
                            else -> throw BridgeException(BridgeIssue.Protocol)
                        }
                        if (next.isActive) next.resume(decoded)
                    } catch (failure: BridgeException) {
                        if (next.isActive) next.resumeWithException(failure)
                    } catch (_: IOException) {
                        if (next.isActive) next.resumeWithException(BridgeException(BridgeIssue.Temporary))
                    }
                }
            }
        })
    }
}

private fun JSONObject.grant() = parse(this) {
    val scopes = getJSONArray("scopes")
    check(scopes.length() == 1 && scopes.get(0) == "sync")
    BridgeDeviceGrant(uuid("device_id"), time("expires_at"), string("device_token"))
}

private fun JSONObject.state() = parse(this) {
    check(int("protocol") == 1)
    BridgeRemoteState(uuid("device_id"), int("points"), long("state_version"), time("updated_at"), get("online") as Boolean)
}

private fun JSONObject.operation() = parse(this) {
    check(get("status") == "processing")
    BridgeOperation(uuid("operation_id"), string("idempotency_key"), string("type"), int("delta"),
        long("expected_state_version"), time("created_at"), time("expires_at"))
}

private inline fun <T> parse(block: () -> T): T = try { block() } catch (_: Exception) { throw BridgeException(BridgeIssue.Protocol) }
private inline fun <T> parse(json: JSONObject, block: JSONObject.() -> T): T = parse { json.block() }
private fun JSONObject.string(key: String) = get(key) as String
private fun JSONObject.uuid(key: String) = UUID.fromString(string(key)).also { check(it.toString() == string(key)) }
private fun JSONObject.time(key: String) = string(key).let { check(it.endsWith("Z")); Instant.parse(it) }
private fun JSONObject.long(key: String): Long = when (val n = get(key)) {
    is Long -> n
    is Int -> n.toLong()
    else -> error("non integral")
}
private fun JSONObject.int(key: String): Int = long(key).also { check(it in Int.MIN_VALUE..Int.MAX_VALUE) }.toInt()

internal fun JSONObject.decodeSandboxDraft(device: UUID, revisions: Boolean, softwareCompletion: Boolean, pointsAdjustment: Boolean, timerAdjustment: Boolean, taskRead: Boolean, taskWrites: Set<BridgeOrdinaryTaskAction>, walletRead: Boolean, timerRead: Boolean): BridgeDraftRequest {
    val type = string("type")
    val completion = type == "complete_ordinary_task"
    val points = type == "adjust_points"
    val timer = type == "adjust_timer"
    val management = if (type == "manage_ordinary_task") BridgeOrdinaryTaskAction.entries.single { it.wire == string("task_action") } else null
    check(management == null || if (management.readsText) taskRead else management in taskWrites)
    val state = if (type == "read_software_state") BridgeSoftwareStateKind.entries.single { it.wire == string("state_kind") } else null
    check(state == null || if (state == BridgeSoftwareStateKind.Timer) timerRead else walletRead)
    val action = if (type == "create_task_draft" || completion || points || timer || management != null || state != null) null else BridgeDraftAction.entries.single { it.wire == type }
    check((action == null || revisions) && (!completion || softwareCompletion) && (!points || pointsAdjustment) && (!timer || timerAdjustment) && get("status") == "processing")
    val metadataOnly = completion || points || timer || management != null || state != null || action == BridgeDraftAction.Archive
    val common = setOf("namespace", "operation_id", "idempotency_key", "type", "status", "created_at", "expires_at")
    val fields = if (metadataOnly) emptySet() else setOf("title", "details", "category", "schedule", "due_at")
    val targetFields = if (action == null) emptySet() else setOf("target_operation_id", "expected_revision")
    val pointFields = if (points) setOf("delta", "expected_balance_version", "reason") else emptySet()
    val timerFields = if (timer) setOf("delta_seconds", "expected_timer_version", "expected_end_millis") else emptySet()
    val taskFields = buildSet {
        if (completion && has("recovered_claim")) {
            check(get("recovered_claim") is Boolean)
            add("recovered_claim")
        }
        if (completion && has("targets")) add("targets")
        if (completion && (has("task_ref") || has("expected_task_revision"))) {
            add("task_ref")
            add("expected_task_revision")
        }
        if (state != null) add("state_kind")
        if (state == BridgeSoftwareStateKind.PointTransactions && has("before_operation_id")) add("before_operation_id")
        if (management != null) {
            add("task_action")
            if (management.targetsExisting) add("task_ref")
            if (management.targetsExisting && !management.readsText) add("expected_task_revision")
            if (management.editsContent) {
                addAll(setOf("title", "details", "category", "schedule", "due_at"))
                if (has("acceptance")) add("acceptance")
            }
            if ((management.editsContent || management == BridgeOrdinaryTaskAction.Review) && has("difficulty")) add("difficulty")
            if (management == BridgeOrdinaryTaskAction.ListTasks) {
                if (has("completed_filter")) add("completed_filter")
                if (has("schedule_filter")) add("schedule_filter")
                if (has("after_task_ref")) add("after_task_ref")
            }
        }
    }
    check(keys().asSequence().toSet() == common + fields + targetFields + pointFields + timerFields + taskFields)
    val draft = if (metadataOnly) BridgeSandboxDraft(device, "", "", "", null)
        else BridgeSandboxDraft(device, string("category"), string("details"), string("schedule"),
            if (isNull("due_at")) null else time("due_at"))
    val change = action?.let { BridgeDraftChange(it, uuid("target_operation_id"), int("expected_revision")) }
    val title = if (metadataOnly) "" else string("title")
    val pointsChange = if (points) BridgeSoftwarePointsChange(int("delta"), long("expected_balance_version"), string("reason")) else null
    val timerChange = if (timer) BridgeSoftwareTimerChange(int("delta_seconds"), long("expected_timer_version"), long("expected_end_millis")) else null
    val taskManagement = management?.let {
        BridgeSoftwareTaskChange(it, if (it.targetsExisting) string("task_ref") else null,
            if (it.targetsExisting && !it.readsText) int("expected_task_revision") else null,
            if (it.editsContent) BridgeSoftwareTaskContent(string("title"), string("details"), string("category"), string("schedule"),
                if (isNull("due_at")) null else time("due_at"),
                if (has("acceptance")) string("acceptance") else null) else null,
            if (has("completed_filter")) get("completed_filter") as Boolean else null,
            if (has("schedule_filter")) string("schedule_filter") else null,
            if (has("after_task_ref")) string("after_task_ref") else null,
            if (has("difficulty")) com.roulete.chastity.MissionDifficulty.valueOf(string("difficulty")) else null)
    }
    return BridgeDraftRequest(string("namespace"), uuid("operation_id"), uuid("idempotency_key"),
        title, time("created_at"), time("expires_at"), draft, change, softwareCompletion = completion, wire = toString(),
        recoveredClaim = completion && optBoolean("recovered_claim", false),
        pointsChange = pointsChange, timerChange = timerChange, taskManagement = taskManagement, stateRead = state,
        batch = if (has("targets")) getJSONArray("targets").let { targets ->
            check(targets.length() in 1..8)
            List(targets.length()) { index ->
                val item = targets.getJSONObject(index)
                check(item.keys().asSequence().toSet() == setOf("task_ref", "expected_task_revision"))
                BridgeTaskCompletionTarget(item.string("task_ref"), item.int("expected_task_revision"))
            }
        } else emptyList(),
        completionTarget = if (completion && has("task_ref"))
            BridgeTaskCompletionTarget(string("task_ref"), int("expected_task_revision")) else null,
        pointReceiptCursor = if (has("before_operation_id")) uuid("before_operation_id") else null).also { check(it.validPayload()) }
}
