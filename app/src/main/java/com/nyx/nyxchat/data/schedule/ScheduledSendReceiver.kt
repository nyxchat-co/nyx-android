package com.nyx.nyxchat.data.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The system's delivery of the scheduled-send alarm ([AndroidScheduledSendAlarm]): it starts or
 * unfreezes the process at the earliest scheduled time and runs [ScheduledSendWake]. Not exported;
 * only the alarm's own immutable `PendingIntent` reaches it, and it sends only what is due in a
 * session that is open, so a stray broadcast can do nothing a due message would not do anyway.
 * It holds the broadcast open ([goAsync]) while the pass runs, for a few seconds at most.
 */
class ScheduledSendReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun wake(): ScheduledSendWake
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val wake = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java).wake()
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                wake.onAlarm()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.nyx.nyxchat.action.SCHEDULED_SEND"
    }
}
