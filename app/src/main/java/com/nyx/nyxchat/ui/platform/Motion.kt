package com.nyx.nyxchat.ui.platform

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.nyx.nyxchat.utils.rememberPlatformContext

/** The system's animator duration scale; 0 means the user turned animations off. */
@Composable
fun rememberAnimatorDurationScale(): Float {
    val resolver = rememberPlatformContext().contentResolver
    return remember(resolver) { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
}
