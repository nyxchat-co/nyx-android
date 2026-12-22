package com.nyx.nyxchat.ui.notification

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.security.PresenceReminder
import com.nyx.nyxchat.ui.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The presence check's reminder: one fixed notification, replaced at each stage, that says only
 * to unlock Nyx. It names no deadline and no erase, and the lock screen shows the app name alone.
 * A tap opens the app on its lock screen. Nothing is logged.
 */
@Singleton
class PresenceReminderNotifier
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val strings: AppLanguageStrings,
) : PresenceReminder {
    override fun post() {
        try {
            if (!canPost()) return
            val publicVersion = NotificationChannelSpec.PRESENCE_REMINDER.builder(context)
                .setSmallIcon(R.drawable.logo)
                .setContentTitle(strings.getString(R.string.app_name))
                .build()
            val notification = NotificationChannelSpec.PRESENCE_REMINDER.builder(context)
                .setSmallIcon(R.drawable.logo)
                .setContentTitle(strings.getString(R.string.presence_notification_title))
                .setContentText(strings.getString(R.string.presence_notification_text))
                .setPublicVersion(publicVersion)
                .setContentIntent(tapIntent())
                .setAutoCancel(true)
                .setAllowSystemGeneratedContextualActions(false)
                .build()
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Permission revoked: the reminder is a courtesy
        } catch (e: RuntimeException) {
            // The same
        }
    }

    override fun cancel() {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        } catch (e: RuntimeException) {
            // Nothing to cancel that matters
        }
    }

    /** Explicit and immutable: the launcher activity, which never acts on the intent's extras. */
    private fun tapIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_CODE,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun canPost(): Boolean {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val manager = NotificationManagerCompat.from(context)
        val channelOff = manager.getNotificationChannel(NotificationChannelSpec.PRESENCE_REMINDER.id)?.importance == NotificationManager.IMPORTANCE_NONE
        return permitted && manager.areNotificationsEnabled() && !channelOff
    }

    private companion object {
        /** Clear of the ids of the message, call, transfer and backup notifications. */
        const val NOTIFICATION_ID = 4_002
        const val REQUEST_CODE = 3_002
    }
}
