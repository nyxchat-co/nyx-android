package com.nyx.nyxchat.ui.notification

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.reminder.ReminderNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The notification of a note's reminder: "Reminder", "Note to self", and nothing of the note. A hidden Note to self has no alarm ([com.nyx.nyxchat.domain.reminder.Reminders.sync]), so none posts for it. The
 * lock screen shows the app name alone. A muted chat, or Do Not Disturb, makes it silent but still
 * shown. A tap goes to the note ([NotificationIntents.forNote]).
 */
@Singleton
class SystemReminderNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val strings: AppLanguageStrings,
    private val intents: NotificationIntents,
) : ReminderNotifier {

    override fun post(messageId: String, silent: Boolean) {
        try {
            if (!canPost()) return
            val publicVersion = NotificationChannelSpec.REMINDERS.builder(context)
                .setSmallIcon(R.drawable.logo)
                .setContentTitle(strings.getString(R.string.app_name))
                .build()
            val notification = NotificationChannelSpec.REMINDERS.builder(context)
                .setSmallIcon(R.drawable.logo)
                .setContentTitle(strings.getString(R.string.reminder_notification_title))
                .setContentText(strings.getString(R.string.note_to_self_title))
                .setPublicVersion(publicVersion)
                .setContentIntent(intents.forNote(messageId))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAllowSystemGeneratedContextualActions(false)
                .setSilent(silent || !doNotDisturbOff())
                .build()
            NotificationManagerCompat.from(context).notify(messageId, NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Permission revoked since the check
        }
    }

    override fun cancelAll() {
        try {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.activeNotifications.filter { it.id == NOTIFICATION_ID }.forEach { manager.cancel(it.tag, it.id) }
        } catch (e: RuntimeException) {
            // Nothing to clear if the system will not say what is posted
        }
    }

    private fun doNotDisturbOff(): Boolean = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL

    private fun canPost(): Boolean {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val manager = NotificationManagerCompat.from(context)
        val channelOff = manager.getNotificationChannel(NotificationChannelSpec.REMINDERS.id)?.importance == NotificationManager.IMPORTANCE_NONE
        return permitted && manager.areNotificationsEnabled() && !channelOff
    }

    private companion object {
        /** Clear of the ids of the message, call, transfer, backup and presence notifications. */
        const val NOTIFICATION_ID = 4_003
    }
}
