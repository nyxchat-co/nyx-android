package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.data.schedule.ScheduledSendWake
import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import com.nyx.nyxchat.domain.message.schedule.ScheduledSendAlarm
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ScheduledSendAlarm] over [BackgroundWork]: one job at the earliest scheduled time, which runs a pass of [ScheduledSendWake] while
 * the app runs. A time that has passed runs it at once. What came due while the app was closed is sent by the coordinator when the
 * session opens, as on the phone after a restart; with the session locked a pass does nothing.
 */
@Singleton
class DesktopScheduledSendAlarm internal constructor(
    private val work: BackgroundWork,
    private val now: () -> Long,
    private val pass: suspend () -> Boolean,
) : ScheduledSendAlarm {
    @Inject
    constructor(work: BackgroundWork, clock: ScheduleClock, wake: dagger.Lazy<ScheduledSendWake>) : this(work, clock::now, { wake.get().run() })

    override fun arm(atEpochMs: Long) {
        work.runOnce(JOB, maxOf(0L, atEpochMs - now())) { if (pass()) WorkOutcome.DONE else WorkOutcome.RETRY }
    }

    override fun cancel() = work.cancel(JOB)

    override fun cancelExactAlarm() = work.cancel(JOB)

    private companion object {
        const val JOB = "scheduled-send"
    }
}
