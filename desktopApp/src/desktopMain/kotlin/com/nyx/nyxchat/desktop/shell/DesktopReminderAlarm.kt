package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import com.nyx.nyxchat.domain.reminder.ReminderAlarm
import com.nyx.nyxchat.domain.reminder.Reminders
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ReminderAlarm] over [BackgroundWork]: one job per note, at its time, while the app runs. A time that has passed fires at once,
 * which is what the phone's alarm does after a restart; [Reminders.rearm] sets every job again when the app starts. The time is
 * always exact, so the explainer for exact reminders never shows.
 */
@Singleton
class DesktopReminderAlarm internal constructor(
    private val work: BackgroundWork,
    private val now: () -> Long,
    private val fire: (messageId: String) -> Unit,
) : ReminderAlarm {
    @Inject
    constructor(work: BackgroundWork, clock: ScheduleClock, reminders: dagger.Lazy<Reminders>) : this(work, clock::now, { reminders.get().onAlarm(it) })

    override fun canScheduleExact(): Boolean = true

    override fun arm(messageId: String, at: Long) {
        work.runOnce(jobOf(messageId), maxOf(0L, at - now())) {
            try {
                fire(messageId)
            } catch (e: Exception) {
                Logger.w(TAG, "A reminder did not fire: ${e.javaClass.simpleName}")
            }
            WorkOutcome.DONE
        }
    }

    override fun cancel(messageId: String) = work.cancel(jobOf(messageId))

    private fun jobOf(messageId: String) = "reminder-$messageId"

    private companion object {
        const val TAG = "ReminderAlarm"
    }
}
