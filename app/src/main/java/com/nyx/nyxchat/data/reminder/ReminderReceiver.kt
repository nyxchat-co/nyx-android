package com.nyx.nyxchat.data.reminder

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nyx.nyxchat.domain.reminder.Reminders
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The system's delivery of a reminder's alarm, and of the events that clear the alarms: a boot, an
 * update, a change of the clock or zone, and the grant of exact alarms. Not exported; only the
 * alarm's own immutable `PendingIntent` and the system's broadcasts reach it, and neither needs the
 * PIN: the index it reads holds ids and times only.
 */
class ReminderReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun reminders(): Reminders
    }

    override fun onReceive(context: Context, intent: Intent) {
        val reminders = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java).reminders()
        // The index is sealed under a Keystore key and written with an fsync: off the main thread
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                dispatch(reminders, intent)
            } finally {
                pending.finish()
            }
        }
    }

    internal companion object {
        const val ACTION = "com.nyx.nyxchat.action.NOTE_REMINDER"
        const val SCHEME = "nyx-reminder"
        private const val TAG = "ReminderReceiver"

        /** Acts on [intent]. A failure of the index (a full disk, a Keystore error) is logged by class name and never crashes the process. */
        fun dispatch(reminders: Reminders, intent: Intent) {
            try {
                when (intent.action) {
                    ACTION -> intent.data?.takeIf { it.scheme == SCHEME }?.schemeSpecificPart?.let(reminders::onAlarm)
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
                    -> reminders.rearm()
                }
            } catch (e: Exception) {
                Logger.w(TAG, "A reminder event failed: ${e.javaClass.simpleName}")
            }
        }
    }
}
