package com.nyx.nyxchat.ui.platform

import android.Manifest
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.utils.PlatformContext

private fun AppPermission.manifestName(): String = when (this) {
    AppPermission.Microphone -> Manifest.permission.RECORD_AUDIO
    AppPermission.Camera -> Manifest.permission.CAMERA
    AppPermission.Notifications -> Manifest.permission.POST_NOTIFICATIONS
}

fun hasPermission(context: PlatformContext, permission: AppPermission): Boolean = ContextCompat.checkSelfPermission(context, permission.manifestName()) == PackageManager.PERMISSION_GRANTED

/** What a result of the system's dialog says, by [AppPermission]; the result alone is enough, so a recreated activity still delivers it whole. */
internal fun grantedPermissions(results: Map<String, Boolean>): Map<AppPermission, Boolean> = AppPermission.entries.mapNotNull { permission -> results[permission.manifestName()]?.let { permission to it } }.toMap()

/** Whether the system still shows its dialog for every permission the result refused; a granted one says nothing about a refused one. */
internal fun canAskAgain(results: Map<String, Boolean>, showsRationale: (String) -> Boolean): Boolean = results.filterValues { !it }.keys.all(showsRationale)

/**
 * Asks for the permissions it is called with; the notification permission is only asked for where the system has one.
 * The system's question cannot show over the keyguard, where a call window can, so the device is asked to unlock first;
 * a person who does not unlock it refused.
 */
@Composable
fun rememberPermissionRequest(onResult: (PermissionOutcome) -> Unit): (List<AppPermission>) -> Unit {
    val activity = LocalActivity.current
    val latest = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val canAskAgain = activity?.let { host -> canAskAgain(results) { ActivityCompat.shouldShowRequestPermissionRationale(host, it) } } ?: true
        onResult(PermissionOutcome(grantedPermissions(results), canAskAgain))
    }
    return remember(launcher) {
        { permissions ->
            val names = permissions.filter { it != AppPermission.Notifications || Build.VERSION.SDK_INT >= 33 }.map { it.manifestName() }.toTypedArray()
            val keyguard = activity?.getSystemService(KeyguardManager::class.java)
            if (activity != null && keyguard?.isKeyguardLocked == true && !permissions.all { hasPermission(activity, it) }) {
                val refuse = { latest.value(PermissionOutcome(permissions.associateWith { hasPermission(activity, it) }, canAskAgain = true)) }
                keyguard.requestDismissKeyguard(
                    activity,
                    object : KeyguardManager.KeyguardDismissCallback() {
                        override fun onDismissSucceeded() = launcher.launch(names)
                        override fun onDismissCancelled() = refuse()
                        override fun onDismissError() = refuse()
                    },
                )
            } else {
                launcher.launch(names)
            }
        }
    }
}
