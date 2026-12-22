package com.nyx.nyxchat.data.wake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Starts the stay-connected service after a restart or an update of the app at the Maximum privacy
 * level, and schedules the wake job again. It reads the level, which needs no PIN, and nothing else:
 * no database, no Navia, no key. Not exported; only the system's own broadcasts reach it.
 */
@AndroidEntryPoint
class WakeBootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var maxAnonymity: MaxAnonymityMode

    @Inject
    lateinit var scheduler: WakeLogScheduler

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (startsStream(maxAnonymity)) WakeStreamService.start(context)
        scheduler.sync()
    }

    internal companion object {
        /** Until a level is chosen [MaxAnonymityMode.isOn] reads true, and the stream would have no level to run at. */
        fun startsStream(mode: MaxAnonymityMode): Boolean = mode.isLevelChosen && mode.isOn()
    }
}
