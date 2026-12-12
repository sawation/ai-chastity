package com.roulete.chastity

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.roulete.chastity.bridge.BridgeSoftwareRuntime

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun LockBoxPanel(extraMinutes: Int, onBeginLock: (Int) -> Unit) {
    Text(BridgeSoftwareRuntime.status(LocalContext.current).label)
}
