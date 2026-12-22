package com.nyx.nyxchat.data.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nyx.nyxchat.domain.security.PresenceCheck
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The system's wake-up for the presence check: its own alarm ([AndroidPresenceAlarm]), the end of
 * a boot, the replacement of the app by an update and a change of the clock or the zone. Alarms do not survive a reboot (and may not
 * survive an update), and the deadline must, so the boot and the update start the process, whose
 * start-up check arms the alarm again. Not exported; the check acts only on the clocks, so a stray
 * broadcast can do nothing a process start does not. Holds the broadcast open until the check is done.
 */
class PresenceReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun presenceCheck(): PresenceCheck
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val check = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java).presenceCheck()
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            try {
                check.onTick()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_ALARM = "com.nyx.nyxchat.action.PRESENCE_ALARM"

        /**
         * A set clock and a changed zone are on the list on purpose: the first look after a clock fix
         * re-anchors the wall clock inside the boot, so a later reboot counts the gap from the corrected
         * time and not across the jump.
         */
        internal val ACTIONS = setOf(
            ACTION_ALARM,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
