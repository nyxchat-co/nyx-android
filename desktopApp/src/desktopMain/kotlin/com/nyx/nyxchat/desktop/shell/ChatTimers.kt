package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.domain.message.schedule.ScheduledSendCoordinator
import com.nyx.nyxchat.domain.reminder.ReminderCoordinator
import com.nyx.nyxchat.domain.reminder.Reminders
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts what the phone's alarms do for the chat while the app runs: the reminders of the notes and the scheduled sends. The
 * reminders that came due while the app was closed fire now, from the index, with no PIN, as after a restart of the phone; the
 * scheduled messages that came due are sent when the session opens.
 */
@Singleton
class ChatTimers @Inject constructor(
    private val reminders: Reminders,
    private val reminderCoordinator: ReminderCoordinator,
    private val scheduledSends: ScheduledSendCoordinator,
) {
    fun start() {
        try {
            reminders.rearm()
        } catch (e: Exception) {
            Logger.w(TAG, "Reminders not set again: ${e.javaClass.simpleName}")
        }
        reminderCoordinator.start()
        scheduledSends.start()
    }

    private companion object {
        const val TAG = "ChatTimers"
    }
}
