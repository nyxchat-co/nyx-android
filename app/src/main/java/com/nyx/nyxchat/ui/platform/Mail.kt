package com.nyx.nyxchat.ui.platform

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri

/** Opens a `mailto:` link in the phone's mail app; false when there is none. */
@Composable
fun rememberMailOpener(): (String) -> Boolean {
    val context = LocalContext.current
    return remember(context) {
        { link ->
            try {
                context.startActivity(Intent(Intent.ACTION_SENDTO, link.toUri()))
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }
}
