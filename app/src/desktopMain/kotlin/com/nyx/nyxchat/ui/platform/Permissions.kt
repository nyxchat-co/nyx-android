package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.nyx.nyxchat.utils.PlatformContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val onMac = System.getProperty("os.name").startsWith("Mac")

/** What the system says about [permission]; null where it has no say: only macOS guards the microphone and the camera, and the rest of the systems report a capture that fails. */
private fun accessOf(permission: AppPermission): MediaAccess? = when {
    !onMac -> null
    permission == AppPermission.Microphone -> MacCaptureAccess.status(microphone = true)
    permission == AppPermission.Camera -> MacCaptureAccess.status(microphone = false)
    else -> null
}

fun hasPermission(context: PlatformContext, permission: AppPermission): Boolean = accessOf(permission).let { it == null || it == MediaAccess.GRANTED }

/**
 * Asks the system for each permission: macOS shows its own question for one it has not asked yet, and a refusal opens
 * [MediaPermissionModal], which leads to the page of System Settings where it is lifted.
 */
@Composable
fun rememberPermissionRequest(onResult: (PermissionOutcome) -> Unit): (List<AppPermission>) -> Unit {
    val latest = rememberUpdatedState(onResult)
    val scope = rememberCoroutineScope()
    var refused by remember { mutableStateOf<AppPermission?>(null) }
    refused?.let { MediaPermissionModal(it, onDismiss = { refused = null }) }
    return { permissions ->
        scope.launch {
            val granted = withContext(Dispatchers.IO) { permissions.associateWith { permission -> granted(permission) } }
            refused = granted.entries.firstOrNull { !it.value }?.key
            latest.value(PermissionOutcome(granted, canAskAgain = true))
        }
    }
}

private suspend fun granted(permission: AppPermission): Boolean = when (accessOf(permission)) {
    null, MediaAccess.GRANTED -> true
    MediaAccess.NOT_DETERMINED -> MacCaptureAccess.request(microphone = permission == AppPermission.Microphone)
    MediaAccess.DENIED -> false
}
