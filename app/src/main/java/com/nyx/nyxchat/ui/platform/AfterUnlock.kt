package com.nyx.nyxchat.ui.platform

import android.app.Activity
import android.app.KeyguardManager

/** Runs [unlocked] at once on an unlocked phone; on a locked one the person is asked to unlock it first, and [refused] runs if they do not. */
internal fun Activity.afterUnlock(refused: () -> Unit = {}, unlocked: () -> Unit) {
    val keyguard = getSystemService(KeyguardManager::class.java)
    if (keyguard?.isKeyguardLocked != true) return unlocked()
    keyguard.requestDismissKeyguard(
        this,
        object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = unlocked()

            override fun onDismissCancelled() = refused()

            // Also sent when there is no keyguard to dismiss, so for one that went between the look and the request
            override fun onDismissError() = if (keyguard.isKeyguardLocked) refused() else unlocked()
        },
    )
}
