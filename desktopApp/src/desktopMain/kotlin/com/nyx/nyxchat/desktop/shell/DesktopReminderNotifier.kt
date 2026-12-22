package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.ports.DesktopLanguageRepository
import com.nyx.nyxchat.domain.reminder.ReminderNotifier
import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ReminderNotifier] over a [NotificationSink]: "Reminder: Note to self" and nothing of the note. A silent reminder, which is one
 * of a muted chat, and any reminder while Do Not Disturb is on, posts nothing: the sink cannot show a notification without sound,
 * and neither a mute nor Do Not Disturb gives way.
 */
@Singleton
class DesktopReminderNotifier internal constructor(
    private val sink: NotificationSink,
    private val doNotDisturb: DoNotDisturb,
    private val languages: DesktopLanguageRepository,
) : ReminderNotifier {
    @Inject
    constructor(sink: NotificationSink, languages: DesktopLanguageRepository) : this(sink, systemDoNotDisturb(System.getProperty("os.name")), languages)

    override fun post(messageId: String, silent: Boolean) {
        try {
            if (silent || doNotDisturb.active()) return
            val locale = languages.locale.value
            sink.show(NOTIFICATION_ID, AndroidResources.string(R.string.reminder_notification_title, locale) + ": " + AndroidResources.string(R.string.note_to_self_title, locale))
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Reminder not posted: ${e.javaClass.simpleName}")
        }
    }

    override fun cancelAll() = sink.cancel(NOTIFICATION_ID)

    private companion object {
        const val TAG = "ReminderNotifier"

        /** The id the phone's reminder notification has, clear of the incoming kinds. */
        const val NOTIFICATION_ID = 4_003
    }
}
