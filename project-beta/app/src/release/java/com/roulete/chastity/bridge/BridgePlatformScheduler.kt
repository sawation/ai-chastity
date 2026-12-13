package com.roulete.chastity.bridge

import android.content.Context
import java.util.UUID

// The simulator is reachable only in debug builds.
@Suppress("UNUSED_PARAMETER")
internal object BridgePlatformScheduler {
    fun status(context: Context): String? = null
    suspend fun reconcile(context: Context, job: () -> BridgeScheduledJob?) = Unit
}

@Suppress("UNUSED_PARAMETER")
internal object BridgeLiveSession {
    fun isOffline(lease: UUID?) = false
    fun isStopping() = false
    fun isRunning(lease: UUID?) = false
    fun canNotify(context: Context) = false
    fun start(context: Context, lease: UUID) = Unit
    fun stop(context: Context) = Unit
}
