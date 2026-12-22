package com.nyx.nyxchat.data.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [AppLockAlarm] over [AlarmManager].
 *
 * The alarm is `ELAPSED_REALTIME_WAKEUP`, the clock the lock deadline is measured on, and
 * `setAndAllowWhileIdle`, which fires in Doze too. It is deliberately inexact: the exact variants
 * need the `SCHEDULE_EXACT_ALARM` permission from API 31, and a lock a few minutes late in Doze
 * is still earlier than the frozen process would lock without it. While the device is awake the
 * in-process timer and the deadline checks on every entry point lock on time; the alarm covers
 * the process they cannot run in. It goes to [AppLockAlarmReceiver] through an explicit,
 * immutable `PendingIntent`, so no other app can fire or read it.
 */
@Singleton
class AndroidAppLockAlarm
@Inject
constructor(
    @ApplicationContext private val context: Context,
) : AppLockAlarm {
    private companion object {
        const val REQUEST_CODE = 0x10C4
        val logger = Logger.taggedLogger<AndroidAppLockAlarm>()
    }

    private val alarmManager: AlarmManager? get() = context.getSystemService(AlarmManager::class.java)

    private fun pendingIntent(flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, AppLockAlarmReceiver::class.java).setAction(AppLockAlarmReceiver.ACTION),
        flags or PendingIntent.FLAG_IMMUTABLE,
    )

    override fun arm(triggerAtElapsedMs: Long) {
        val manager = alarmManager ?: return
        try {
            manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsedMs, pendingIntent(PendingIntent.FLAG_UPDATE_CURRENT)!!)
        } catch (e: SecurityException) {
            // The in-process timer and the entry-point checks still lock; the type only.
            logger.w("Lock alarm refused: ${e.javaClass.simpleName}")
        }
    }

    override fun cancel() {
        val manager = alarmManager ?: return
        // FLAG_NO_CREATE: nothing is armed when there is no such PendingIntent
        pendingIntent(PendingIntent.FLAG_NO_CREATE)?.let { manager.cancel(it) }
    }
}
