package com.nyx.nyxchat.domain.reminder

import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import javax.inject.Inject

/** Sets or replaces the reminder of a note. False when a one-time reminder is not ahead or the message is not a note. */
class SetReminderUseCase @Inject constructor(
    private val repository: ReminderRepository,
    private val clock: ScheduleClock,
) {
    suspend operator fun invoke(messageId: String, reminder: Reminder): Boolean {
        if (!ReminderRules.isAcceptable(reminder, clock.now())) return false
        return repository.set(messageId, reminder)
    }
}

class RemoveReminderUseCase @Inject constructor(
    private val repository: ReminderRepository,
) {
    suspend operator fun invoke(messageId: String) = repository.clear(messageId)
}
