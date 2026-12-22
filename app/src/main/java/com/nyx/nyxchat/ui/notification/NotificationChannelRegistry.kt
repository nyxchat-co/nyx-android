package com.nyx.nyxchat.ui.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * The app's notification channels, one registry for message, call and transfer notifications
 * (`docs/protocols/push.md`, "What a woken app does"; `docs/protocols/calls.md`, "On the device" and `docs/protocols/attachments.md`, "On the device" post on it).
 *
 * [notificationVisibility] is what the lock screen may show of each notification posted on the
 * channel: every text posted on the first four channels is fixed, so they show it there; transfers
 * show nothing. The platform ignores a lock-screen visibility that an app sets on a channel (only
 * the user and the system change a channel's lock-screen setting), so the value lives on each
 * notification instead: every notification is built from [builder], never from a bare
 * `NotificationCompat.Builder`. Once a channel exists its importance and sound belong to the user,
 * so the values here are what a fresh install starts with.
 */
enum class NotificationChannelSpec(
    val id: String,
    val importance: Int,
    val notificationVisibility: Int,
    @StringRes val nameRes: Int,
) {
    /** Message wakes and what an open socket stores outside the foreground: chats, whistles, connections. */
    MESSAGES("messages", NotificationManager.IMPORTANCE_DEFAULT, NotificationCompat.VISIBILITY_PUBLIC, R.string.notification_channel_messages),

    /** The generic ring: full-screen, ringtone, insistent (`docs/protocols/calls.md`). */
    CALLS_INCOMING("calls_incoming", NotificationManager.IMPORTANCE_HIGH, NotificationCompat.VISIBILITY_PUBLIC, R.string.notification_channel_calls_incoming),

    /** The same ring with no sound and no vibration, for a muted chat or Do Not Disturb: it keeps the heads-up and the full-screen intent. */
    CALLS_INCOMING_SILENT("calls_incoming_silent", NotificationManager.IMPORTANCE_HIGH, NotificationCompat.VISIBILITY_PUBLIC, R.string.notification_channel_calls_incoming_silent),

    /** A call in progress (`docs/protocols/calls.md`). */
    CALLS_ONGOING("calls_ongoing", NotificationManager.IMPORTANCE_LOW, NotificationCompat.VISIBILITY_PUBLIC, R.string.notification_channel_calls_ongoing),

    /** The local missed-call notification; no push is involved (`docs/protocols/calls.md`, "State machine"). */
    CALLS_MISSED("calls_missed", NotificationManager.IMPORTANCE_DEFAULT, NotificationCompat.VISIBILITY_PUBLIC, R.string.notification_channel_calls_missed),

    /** Attachment transfers and preparation, foreground-service notifications included (`docs/protocols/attachments.md`, "On the device"). */
    TRANSFERS("transfers", NotificationManager.IMPORTANCE_LOW, NotificationCompat.VISIBILITY_SECRET, R.string.notification_channel_transfers),

    /** The notification of the stay-connected service, which keeps the wake stream open; its text is fixed. */
    WAKE_CONNECTION("wake_connection", NotificationManager.IMPORTANCE_LOW, NotificationCompat.VISIBILITY_SECRET, R.string.notification_channel_wake_connection),

    /** "Time to back up", posted by the periodic reminder; its text is fixed and carries no chat content. */
    BACKUP_REMINDER("backup_reminder", NotificationManager.IMPORTANCE_LOW, NotificationCompat.VISIBILITY_PRIVATE, R.string.notification_channel_backup_reminder),

    /** The presence check's reminder, under a generic name: "Unlock Nyx", with the app name alone on the lock screen. */
    PRESENCE_REMINDER("presence_reminder", NotificationManager.IMPORTANCE_DEFAULT, NotificationCompat.VISIBILITY_PRIVATE, R.string.notification_channel_presence),

    /** A note's reminder, with a sound: its text is fixed and carries nothing of the note. */
    REMINDERS("reminders", NotificationManager.IMPORTANCE_DEFAULT, NotificationCompat.VISIBILITY_PRIVATE, R.string.notification_channel_reminders),
    ;

    /**
     * The start of every notification posted on this channel: the channel, its [notificationVisibility]
     * and the accent of the palette the user chose ([NotificationAccent]).
     */
    fun builder(context: Context): NotificationCompat.Builder = NotificationCompat.Builder(context, id)
        .setVisibility(notificationVisibility)
        .setColor(NotificationAccent.color())
}

/**
 * Creates the channels of [NotificationChannelSpec] with their names in the language the user
 * picked in Nyx ([AppLanguageStrings]).
 *
 * The Application calls [register] at every process start, after it has applied the saved
 * language. Creating a channel that exists already changes only its name, so the names follow a
 * language change from the next start on, and the user's own choices for a channel stay as they
 * are. A platform call: it opens no key and contacts no server.
 */
class NotificationChannelRegistry
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val strings: AppLanguageStrings,
) {
    fun register() {
        try {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannels(NotificationChannelSpec.entries.map(::channel))
        } catch (e: RuntimeException) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Notification channels not registered: ${e.javaClass.simpleName}")
        }
    }

    private fun channel(spec: NotificationChannelSpec): NotificationChannel = NotificationChannel(spec.id, strings.getString(spec.nameRes), spec.importance).apply {
        when (spec) {
            NotificationChannelSpec.CALLS_INCOMING -> {
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
            }
            NotificationChannelSpec.CALLS_INCOMING_SILENT -> {
                setSound(null, null)
                enableVibration(false)
            }
            NotificationChannelSpec.CALLS_ONGOING, NotificationChannelSpec.TRANSFERS, NotificationChannelSpec.WAKE_CONNECTION -> {
                // Progress, not news: no sound and no launcher badge.
                setSound(null, null)
                setShowBadge(false)
            }
            NotificationChannelSpec.MESSAGES, NotificationChannelSpec.CALLS_MISSED, NotificationChannelSpec.BACKUP_REMINDER, NotificationChannelSpec.PRESENCE_REMINDER, NotificationChannelSpec.REMINDERS -> Unit
        }
    }

    private companion object {
        const val TAG = "NotificationChannels"
    }
}
