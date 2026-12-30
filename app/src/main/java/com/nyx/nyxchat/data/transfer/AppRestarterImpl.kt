package com.nyx.nyxchat.data.transfer

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.domain.transfer.AppRestarter
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Ends this process, so nothing of the erased session (open database, cached preferences, keys)
 * lives on, and opens the app on a fresh task when the user is looking at it. From the background
 * (the presence alarm, a push-woken start) it starts no activity: a screen that appears by itself
 * after an erase is a trace of it, and the next time the user opens the app it starts on Welcome.
 */
class AppRestarterImpl internal constructor(
    private val context: Context,
    private val isForeground: () -> Boolean,
    private val endProcess: () -> Unit,
) : AppRestarter {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context,
        { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
        { Process.killProcess(Process.myPid()) },
    )

    override fun restart() {
        if (isForeground()) {
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            if (launch != null) context.startActivity(launch)
        }
        // Last, so a ring that ran out while the data was erased leaves no notice behind
        context.getSystemService(NotificationManager::class.java)?.cancelAll()
        endProcess()
    }
}
