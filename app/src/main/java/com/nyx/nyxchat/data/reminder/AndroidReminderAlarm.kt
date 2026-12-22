package com.nyx.nyxchat.data.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.nyx.nyxchat.domain.reminder.ReminderAlarm
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ReminderAlarm] over [AlarmManager]: `setExactAndAllowWhileIdle` while the app may set an exact
 * alarm (`SCHEDULE_EXACT_ALARM`, which the user grants from API 33 and may take back), otherwise a
 * window of [WINDOW_MS] from the time. One alarm per note, to [ReminderReceiver] through an explicit,
 * immutable `PendingIntent` whose data names the message by its opaque id.
 */
@Singleton
class AndroidReminderAlarm internal constructor(
    private val canScheduleExact: () -> Boolean,
    private val setExact: (messageId: String, at: Long) -> Unit,
    private val setWindow: (messageId: String, at: Long, lengthMs: Long) -> Unit,
    private val cancelAlarm: (messageId: String) -> Unit,
) : ReminderAlarm {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        canScheduleExact = { canScheduleExact(context) },
        setExact = { id, at -> alarmManager(context)?.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent(context, id, PendingIntent.FLAG_UPDATE_CURRENT)!!) },
        setWindow = { id, at, length -> alarmManager(context)?.setWindow(AlarmManager.RTC_WAKEUP, at, length, pendingIntent(context, id, PendingIntent.FLAG_UPDATE_CURRENT)!!) },
        // FLAG_NO_CREATE: nothing is armed when there is no such PendingIntent
        cancelAlarm = { id -> pendingIntent(context, id, PendingIntent.FLAG_NO_CREATE)?.let { alarmManager(context)?.cancel(it) } },
    )

    override fun canScheduleExact(): Boolean = canScheduleExact.invoke()

    override fun arm(messageId: String, at: Long) {
        if (canScheduleExact()) {
            try {
                setExact(messageId, at)
                return
            } catch (e: SecurityException) {
                Logger.w(TAG, "Exact alarm refused: ${e.javaClass.simpleName}")
            }
        }
        setWindow(messageId, at, WINDOW_MS)
    }

    override fun cancel(messageId: String) = cancelAlarm(messageId)

    internal companion object {
        const val TAG = "ReminderAlarm"
        val WINDOW_MS = TimeUnit.MINUTES.toMillis(10)

        private fun alarmManager(context: Context): AlarmManager? = context.getSystemService(AlarmManager::class.java)

        private fun canScheduleExact(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager(context)?.canScheduleExactAlarms() == true

        private fun pendingIntent(context: Context, messageId: String, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ReminderReceiver::class.java)
                .setAction(ReminderReceiver.ACTION)
                .setData(Uri.fromParts(ReminderReceiver.SCHEME, messageId, null)),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
