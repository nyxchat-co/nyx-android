package com.nyx.nyxchat.data.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nyx.nyxchat.domain.security.AppLockAlarmHandler
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The system's delivery of the app lock alarm ([AndroidAppLockAlarm]): it starts or unfreezes the
 * process at the lock deadline and runs [AppLockAlarmHandler]. Not exported; only the alarm's own
 * immutable `PendingIntent` reaches it, and it acts only when the deadline really passed, so a
 * stray broadcast could do nothing a deadline check does not.
 *
 * It runs the lock on the main thread, where the session's teardown runs, and holds the broadcast
 * open ([goAsync]) until the session is closed.
 */
class AppLockAlarmReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun handler(): AppLockAlarmHandler
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val handler = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java).handler()
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            try {
                handler.onAlarm()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.nyx.nyxchat.action.APP_LOCK_ALARM"
    }
}
