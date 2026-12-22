package com.nyx.nyxchat.ui.theme

import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

@Composable
fun ReadSystemConfiguration() {
    LocalConfiguration.current
}

fun systemIsDark(): Boolean = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
