package com.roulete.chastity.bridge

import android.content.Context
import java.util.UUID

internal object BridgePlatformScheduler {
    // The simulator is reachable only in debug builds.
    @Suppress("UNUSED_PARAMETER")
    suspend fun reconcile(context: Context, lease: () -> UUID?) = Unit
}
