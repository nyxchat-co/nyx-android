package com.nyx.nyxchat.ui.call

import android.app.Activity
import android.os.Build
import android.view.WindowManager

/** Whether the window shows over the lock screen and turns the screen on, as a ring does. */
internal fun Activity.showOverLockScreen(show: Boolean = true) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        setShowWhenLocked(show)
        setTurnScreenOn(show)
    } else {
        @Suppress("DEPRECATION")
        val flags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        window.setFlags(if (show) flags else 0, flags)
    }
}
