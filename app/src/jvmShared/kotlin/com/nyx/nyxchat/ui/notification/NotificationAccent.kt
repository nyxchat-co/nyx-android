package com.nyx.nyxchat.ui.notification

import androidx.annotation.ColorInt
import androidx.compose.ui.graphics.toArgb
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.theme.nyxColorsFor

/**
 * The accent colour of a notification (the tint of its small icon and app name), in the palette the
 * user chose. A notification is built outside any activity, where no theme is in force, so the
 * Application hands the choice here when the process starts and again at each change.
 */
object NotificationAccent {
    @Volatile
    private var mode = ThemeMode.DEFAULT

    fun set(mode: ThemeMode) {
        this.mode = mode
    }

    @ColorInt
    fun color(): Int = nyxColorsFor(mode).accent.toArgb()
}
