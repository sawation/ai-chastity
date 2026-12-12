package com.roulete.chastity.bridge

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val WorkName = "project-beta-bridge-simulator-sync"
private const val LeaseKey = "lease"

internal object BridgePlatformScheduler {
    private val workLock = Mutex()

    suspend fun reconcile(context: Context, lease: () -> UUID?) = workLock.withLock {
        val manager = WorkManager.getInstance(context)
        val current = lease()
        if (current == null) {
            manager.cancelUniqueWork(WorkName).await()
        } else {
            val request = PeriodicWorkRequestBuilder<BridgeSimulatorWorker>(15, TimeUnit.MINUTES)
                .setInitialDelay(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInputData(workDataOf(LeaseKey to current.toString()))
                .build()
            manager.enqueueUniquePeriodicWork(WorkName, ExistingPeriodicWorkPolicy.UPDATE, request).await()
        }
    }
}

/** WorkManager instantiates this in the same process as the debug settings UI. */
class BridgeSimulatorWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val lease = inputData.getString(LeaseKey)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: return@withContext Result.failure()
        val directory = bridgeDirectory(applicationContext)
        try {
            AndroidBridgeSql(directory).use { sql ->
                val ledger = BridgeLedger(sql)
                bridgeSyncLock.withLock { ledger.initialize() }
                val permitted = { !isStopped && runCatching { ledger.background().lease == lease }.getOrDefault(false) }
                val engine = BridgeEngine(ledger, LocalBridgeVault(File(directory, "pairing.encrypted")),
                    BridgeApi(foreground = permitted), permitted, serial = bridgeSyncLock)
                when (engine.syncInBackground(lease)) {
                    BridgeBackgroundResult.Completed -> Result.success()
                    BridgeBackgroundResult.Retry -> Result.retry()
                    BridgeBackgroundResult.Stopped -> {
                        // Read consent again under the scheduling lock. A newer grant may already exist.
                        BridgePlatformScheduler.reconcile(applicationContext, engine::backgroundLease)
                        Result.success()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
