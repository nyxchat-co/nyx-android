package com.nyx.nyxchat.data.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.nyx.nyxchat.domain.security.PresenceAlarm
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [PresenceAlarm] over [AlarmManager]: `ELAPSED_REALTIME_WAKEUP`, `setAndAllowWhileIdle`, inexact.
 * The deadline's grain is hours, and `SCHEDULE_EXACT_ALARM` is user-revocable from API 33, so no
 * exact alarm is used. It goes to [PresenceReceiver] through an explicit, immutable `PendingIntent`.
 * It is best effort: the check at every process start is the guarantee. Nothing is logged.
 */
@Singleton
class AndroidPresenceAlarm
@Inject
constructor(
    @ApplicationContext private val context: Context,
) : PresenceAlarm {
    private val alarmManager: AlarmManager? get() = context.getSystemService(AlarmManager::class.java)

    private fun pendingIntent(flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, PresenceReceiver::class.java).setAction(PresenceReceiver.ACTION_ALARM),
        flags or PendingIntent.FLAG_IMMUTABLE,
    )

    override fun arm(triggerAtElapsedMs: Long) {
        val manager = alarmManager ?: return
        try {
            manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsedMs, pendingIntent(PendingIntent.FLAG_UPDATE_CURRENT)!!)
        } catch (e: SecurityException) {
            // The start-up check still runs; the alarm was only the early wake
        }
    }

    override fun cancel() {
        val manager = alarmManager ?: return
        pendingIntent(PendingIntent.FLAG_NO_CREATE)?.let { manager.cancel(it) }
    }

    private companion object {
        const val REQUEST_CODE = 0x9E5E
    }
}
