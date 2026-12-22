package com.nyx.nyxchat.ui.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

/** [ClockFaultStrip] with the button to the system date and time settings. */
@Composable
fun ClockFaultBannerHost(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    ClockFaultStrip(onOpenSettings = { openDateSettings(context) }, modifier = modifier)
}

/**
 * Opens the system date and time settings. A phone with no such screen is left where it is.
 *
 * @return whether a settings screen was started
 */
internal fun openDateSettings(context: Context): Boolean = try {
    val intent = Intent(Settings.ACTION_DATE_SETTINGS)
    // A context that is not an Activity cannot start one into the current task
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
    true
} catch (e: ActivityNotFoundException) {
    false
}
