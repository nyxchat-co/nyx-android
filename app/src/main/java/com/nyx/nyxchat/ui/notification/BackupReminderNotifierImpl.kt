package com.nyx.nyxchat.ui.notification

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.backup.BackupReminderNotifier
import com.nyx.nyxchat.domain.backup.ReminderDecision
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The backup reminder as a local notification on its own channel. The text is fixed: how many days
 * since the last backup, or that there is none. A tap goes through [BackupReminderActivity] and opens Create backup after the PIN.
 */
@Singleton
class BackupReminderNotifierImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val strings: AppLanguageStrings,
) : BackupReminderNotifier {

    override fun show(decision: ReminderDecision): Boolean {
        val text = when (decision) {
            ReminderDecision.Nothing -> return false
            ReminderDecision.NeverBackedUp -> strings.getString(R.string.backup_reminder_never)
            is ReminderDecision.DaysSinceBackup -> strings.getQuantityString(R.plurals.backup_reminder_days_ago, decision.days)
        }
        try {
            if (!canPost()) return false
            val notification = NotificationChannelSpec.BACKUP_REMINDER.builder(context)
                .setSmallIcon(R.drawable.logo)
                .setContentTitle(strings.getString(R.string.backup_reminder_title))
                .setContentText(text)
                .setContentIntent(tapIntent())
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAllowSystemGeneratedContextualActions(false)
                .build()
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            return true
        } catch (e: SecurityException) {
            Logger.w(TAG, "Backup reminder not posted: permission revoked")
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Backup reminder not posted: ${e.javaClass.simpleName}")
        }
        return false
    }

    /** Explicit and immutable, to the trampoline that is not exported, never to `MainActivity`. */
    private fun tapIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_CODE,
        Intent(context, BackupReminderActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun canPost(): Boolean {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val manager = NotificationManagerCompat.from(context)
        val channelOff = manager.getNotificationChannel(NotificationChannelSpec.BACKUP_REMINDER.id)?.importance == NotificationManager.IMPORTANCE_NONE
        return permitted && manager.areNotificationsEnabled() && !channelOff
    }

    private companion object {
        const val TAG = "BackupReminder"

        /** Clear of the ids of the message, call and transfer notifications. */
        const val NOTIFICATION_ID = 4_001

        const val REQUEST_CODE = 3_001
    }
}
