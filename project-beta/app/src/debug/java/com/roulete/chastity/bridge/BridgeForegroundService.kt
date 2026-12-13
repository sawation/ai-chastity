package com.roulete.chastity.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private const val SyncChannel = "bridge_simulator_sync"
private const val NotificationId = 12311
private const val Start = "bridge.start"
private const val Stop = "bridge.stop"
private const val Once = "bridge.once"
private const val Lease = "bridge.lease"
private val liveSession = AtomicReference<UUID?>(null)
private val offline = AtomicReference<UUID?>(null)
private val running = AtomicReference<UUID?>(null)
private val serviceOwner = AtomicReference<UUID?>(null)

internal object BridgeLiveSession {
    fun isOffline(lease: UUID?) = isRunning(lease) && offline.get() == lease
    fun isStopping() = serviceOwner.get() != null && liveSession.get() == null
    fun isRunning(lease: UUID?) = lease != null && liveSession.get() == lease && running.get() == lease

    fun canNotify(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(SyncChannel)
        return channel?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun start(context: Context, lease: UUID) {
        check(canNotify(context))
        check(serviceOwner.compareAndSet(null, lease))
        liveSession.set(lease)
        try {
            context.startForegroundService(Intent(context, BridgeForegroundService::class.java).setAction(Start)
                .putExtra(Lease, lease.toString()))
        } catch (failure: Exception) {
            liveSession.compareAndSet(lease, null)
            serviceOwner.compareAndSet(lease, null)
            throw failure
        }
    }

    fun stop(context: Context) {
        val lease = serviceOwner.get() ?: return
        liveSession.compareAndSet(lease, null)
        if (!context.stopService(Intent(context, BridgeForegroundService::class.java))) {
            serviceOwner.compareAndSet(lease, null)
        }
    }
}

/** Explicit debug-only global sync session. The platform must never restart it. */
internal class BridgeForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var session: UUID? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val lease = intent?.getStringExtra(Lease)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (intent?.action == Start && lease != null && serviceOwner.get() == lease && session == null) session = lease
        if (lease == null || liveSession.get() != lease) {
            if (session == null || session == lease) stopSelf(startId)
            return START_NOT_STICKY
        }
        val owner = checkNotNull(lease)
        when (intent?.action) {
            Stop -> finish(owner)
            Once -> if (session == owner) wake.trySend(Unit)
            Start -> if (!started && session == owner) {
                started = true
                try {
                    val manager = getSystemService(NotificationManager::class.java)
                    manager.createNotificationChannel(NotificationChannel(SyncChannel, "Bridge 全局同步", NotificationManager.IMPORTANCE_LOW))
                    check(BridgeLiveSession.canNotify(this))
                    ServiceCompat.startForeground(this, NotificationId, notification(owner, "正在连接…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    running.set(owner)
                    scope.launch { runLoop(owner) }
                } catch (_: Exception) {
                    finish(owner)
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runLoop(lease: UUID) {
        val directory = bridgeDirectory(this)
        try {
            AndroidBridgeSql(directory).use { sql ->
                val ledger = BridgeLedger(sql)
                bridgeSyncLock.withLock { ledger.initialize() }
                val allowed = {
                    BridgeLiveSession.isRunning(lease) && BridgeLiveSession.canNotify(this) &&
                        runCatching { ledger.background().lease == lease && ledger.settings().mode.usesService }.getOrDefault(false)
                }
                val meter = BridgeTrafficMeter()
                val engine = BridgeEngine(ledger, LocalBridgeVault(File(directory, "pairing.encrypted")),
                    BridgeApi(meter = meter, foreground = allowed), allowed, serial = bridgeSyncLock, meter = meter, business = AndroidBridgeBusiness(applicationContext))
                val settings = ledger.settings()
                var activeAt = SystemClock.elapsedRealtime()
                val timing = BridgeLiveTiming()
                var failures = 0
                var previousVersion = ledger.state().version
                var lastBusiness = ledger.runStatus().lastActivity
                ledger.cadence(settings.seconds.toLong())
                var displayed: String? = null
                while (scope.isActive && allowed()) {
                    val online = isOnline()
                    if (online) offline.compareAndSet(lease, null) else offline.set(lease)
                    val now = SystemClock.elapsedRealtime()
                    val coolingDown = ledger.retryAt()?.isAfter(Instant.now()) == true
                    if (timing.ready(online, now, coolingDown)) {
                        val requested = timing.begin(now)
                        val result = engine.syncInBackground(lease)
                        if (result == BridgeBackgroundResult.Stopped) break
                        failures = if (result == BridgeBackgroundResult.Retry) (failures + 1).coerceAtMost(5) else 0
                        val version = ledger.state().version
                        val finished = SystemClock.elapsedRealtime()
                        val activity = ledger.runStatus().lastActivity
                        if (version != previousVersion || requested || activity != lastBusiness) activeAt = finished
                        lastBusiness = activity
                        previousVersion = version
                        val battery = getSystemService(BatteryManager::class.java)
                            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
                        val powerSaver = getSystemService(PowerManager::class.java).isPowerSaveMode
                        val actual = settings.delaySeconds((finished - activeAt) / 1000, battery, powerSaver, failures)
                        ledger.cadence(actual)
                        timing.due = finished + actual * 1000
                    }
                    val background = ledger.background()
                    val connection = if (!online) "离线，等待重连" else background.lastIssue?.label ?: "联网"
                    val run = ledger.runStatus()
                    val line = "${settings.mode.label} · $connection · ${run.seconds} 秒 · ${run.businessStatus} · 最近 ${background.lastAttempt ?: "尚未同步"}"
                    if (displayed != line && allowed()) {
                        getSystemService(NotificationManager::class.java).notify(NotificationId, notification(lease, line))
                        displayed = line
                    }
                    val wait = timing.waitMillis(online, SystemClock.elapsedRealtime(), coolingDown)
                    if (withTimeoutOrNull(wait) { wake.receive() } != null) timing.requestOnce()
                }
                ledger.disableBackground(lease)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            runCatching { AndroidBridgeSql(directory).use { db ->
                BridgeLedger(db).apply { initialize(); finished(Instant.now(), BridgeIssue.Storage); disableBackground(lease) }
            } }
        } finally {
            finish(lease)
        }
    }

    private fun isOnline(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun notification(lease: UUID, text: String): Notification {
        fun action(request: Int, value: String) = PendingIntent.getService(this, request,
            Intent(this, BridgeForegroundService::class.java).setAction(value)
                .setData(Uri.parse("projectbeta-bridge://session/$lease/$value")).putExtra(Lease, lease.toString()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, SyncChannel)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("ProjectBeta Bridge · 全局同步")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, "同步一次", action(1, Once))
            .addAction(0, "停止", action(2, Stop))
            .build()
    }

    private fun finish(lease: UUID) {
        liveSession.compareAndSet(lease, null)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        session?.let(::finish) ?: stopSelf()
    }

    override fun onDestroy() {
        session?.let {
            liveSession.compareAndSet(it, null)
            offline.compareAndSet(it, null)
            running.compareAndSet(it, null)
            serviceOwner.compareAndSet(it, null)
        }
        scope.cancel()
        wake.close()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
