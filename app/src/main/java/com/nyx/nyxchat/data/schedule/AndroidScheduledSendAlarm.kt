package com.nyx.nyxchat.data.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.nyx.nyxchat.domain.message.schedule.ScheduledSendAlarm
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ScheduledSendAlarm] over [AlarmManager], with WorkManager behind it.
 *
 * **Exact.** `RTC_WAKEUP` at the time of the earliest scheduled message, `setExactAndAllowWhileIdle`,
 * which fires in Doze too, to [ScheduledSendReceiver] through an explicit, immutable `PendingIntent`
 * that carries nothing: no message, chat or id. Below API 31 the app may set it; from API 31 it
 * needs `SCHEDULE_EXACT_ALARM`, which Android grants a new install on API 31 and 32 and the user
 * grants from API 33 (`USE_EXACT_ALARM` is for alarm clocks and calendars, which a messenger is
 * not, so it is not declared).
 *
 * **Fallback.** Without that permission the nearest WorkManager can do: a unique one-time job with
 * the time left as its initial delay ([ScheduledSendWorker]), which the platform runs a while after
 * the time at the latest, in Doze at its next window. Nothing but the delay is stored in its plain
 * database: no id, no text, no input data.
 *
 * Either way only the earliest time is kept. A refusal of the exact alarm (the permission taken
 * back since the check) falls back to the job. The send itself needs the app unlocked
 * ([com.nyx.nyxchat.domain.message.schedule.SendDueScheduledMessagesUseCase]); a wake that finds it
 * locked does nothing, and the next unlock sends.
 */
@Singleton
class AndroidScheduledSendAlarm internal constructor(
    private val canScheduleExact: () -> Boolean,
    private val setExact: (Long) -> Unit,
    private val cancelExact: () -> Unit,
    private val enqueueJob: (delayMs: Long) -> Unit,
    private val cancelJob: () -> Unit,
    private val now: () -> Long,
) : ScheduledSendAlarm {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        canScheduleExact = { canScheduleExact(context) },
        setExact = { at -> setExact(context, at) },
        cancelExact = { cancelExact(context) },
        enqueueJob = { delayMs ->
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<ScheduledSendWorker>().setInitialDelay(delayMs, TimeUnit.MILLISECONDS).build(),
            )
        },
        cancelJob = { WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME) },
        now = System::currentTimeMillis,
    )

    override fun arm(atEpochMs: Long) {
        if (canScheduleExact()) {
            try {
                setExact(atEpochMs)
                cancelJobQuietly()
                return
            } catch (e: SecurityException) {
                // The permission was taken back since the check: the job below still sends
                Logger.w(TAG, "Exact alarm refused: ${e.javaClass.simpleName}")
            }
        }
        cancelExact()
        try {
            enqueueJob((atEpochMs - now()).coerceAtLeast(0))
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Send job not scheduled: ${e.javaClass.simpleName}")
        }
    }

    override fun cancel() {
        cancelExact()
        cancelJobQuietly()
    }

    override fun cancelExactAlarm() = cancelExact()

    private fun cancelJobQuietly() {
        try {
            cancelJob()
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Send job not cancelled: ${e.javaClass.simpleName}")
        }
    }

    internal companion object {
        const val TAG = "ScheduledSendAlarm"

        /** The one unique work name of the fallback job. */
        const val WORK_NAME = "scheduled_send"
        private const val REQUEST_CODE = 0x5C3D

        private fun alarmManager(context: Context): AlarmManager? = context.getSystemService(AlarmManager::class.java)

        private fun pendingIntent(context: Context, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, ScheduledSendReceiver::class.java).setAction(ScheduledSendReceiver.ACTION),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun canScheduleExact(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
            return alarmManager(context)?.canScheduleExactAlarms() == true
        }

        private fun setExact(context: Context, atEpochMs: Long) {
            val manager = alarmManager(context) ?: throw SecurityException("No alarm service")
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMs, pendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT)!!)
        }

        private fun cancelExact(context: Context) {
            val manager = alarmManager(context) ?: return
            // FLAG_NO_CREATE: nothing is armed when there is no such PendingIntent
            pendingIntent(context, PendingIntent.FLAG_NO_CREATE)?.let { manager.cancel(it) }
        }
    }
}
