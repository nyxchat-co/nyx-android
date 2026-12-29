package com.nyx.nyxchat.ui.platform

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.rememberPlatformContext

/** Opens the system page of this app's permissions; false when the device has none. */
fun openAppSettings(context: PlatformContext): Boolean = runCatching {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
}.isSuccess

/**
 * Opens the system list where the user lets Nyx run without battery limits, and the page of this
 * app's settings when the device has no such list; false when neither opens.
 *
 * The list needs no permission. `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` would ask in one tap,
 * but it needs a permission that Google Play allows only for a few kinds of app, so the user
 * picks Nyx from the list instead.
 */
fun openBatterySettings(context: PlatformContext): Boolean = runCatching {
    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
}.isSuccess ||
    openAppSettings(context)

/** Android 13 and later show their own confirmation of a copy. */
val systemConfirmsCopy: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/** Opens the system page that lets reminders fire at their exact time; false when this build has none. */
fun openExactAlarmSettings(context: PlatformContext): Boolean = try {
    context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null)))
    true
} catch (e: ActivityNotFoundException) {
    false
}

/** Shows the group call that is on, or first joins the one [join] names. */
fun showGroupCall(context: PlatformContext, join: GroupCallJoin? = null) {
    context.startActivity(if (join == null) GroupCallActivity.intent(context) else GroupCallActivity.join(context, join))
}

/** Offers [text] to whatever app the user picks; does nothing where no app takes text. */
fun shareText(context: PlatformContext, text: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
    try {
        context.startActivity(Intent.createChooser(send, null))
    } catch (e: ActivityNotFoundException) {
        // Nothing can take text
    }
}

fun isBackgroundRestricted(context: PlatformContext): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
    context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true

fun areNotificationsEnabled(context: PlatformContext): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

/** Whether the activity that hosts the screen is being recreated, as it is by a rotation. */
@Composable
fun rememberIsChangingConfigurations(): () -> Boolean {
    val activity = LocalActivity.current
    return { activity?.isChangingConfigurations == true }
}

/** Shows the call that is on. */
fun showCall(context: PlatformContext) {
    context.startActivity(CallActivity.intent(context))
}

/** Whether a screen reader that explores by touch is on; it follows the setting while this is in the composition. */
@Composable
fun rememberScreenReaderOn(): Boolean {
    val accessibility = rememberPlatformContext().getSystemService(AccessibilityManager::class.java)
    var screenReader by remember { mutableStateOf(accessibility.isTouchExplorationEnabled) }
    DisposableEffect(accessibility) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { screenReader = it }
        accessibility.addTouchExplorationStateChangeListener(listener)
        onDispose { accessibility.removeTouchExplorationStateChangeListener(listener) }
    }
    return screenReader
}
