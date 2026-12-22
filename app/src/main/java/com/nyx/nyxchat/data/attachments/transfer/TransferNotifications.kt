package com.nyx.nyxchat.data.attachments.transfer

import android.app.Notification
import android.content.Context
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * The notifications of the transfer jobs (`docs/protocols/attachments.md`, "On the device"), on the
 * `transfers` channel and built from its builder ([NotificationChannelSpec.TRANSFERS]), which sets
 * `VISIBILITY_SECRET` on each one: the lock screen shows nothing of them.
 *
 * Each says one of three fixed texts, in the language the user picked ([AppLanguageStrings]), with an
 * indeterminate progress bar: never a filename, a media kind, a thumbnail or a conversation.
 * Building one opens no key.
 */
class TransferNotifications @Inject constructor(
    @ApplicationContext private val context: Context,
    private val strings: AppLanguageStrings,
) {
    /** [PrepareService], and the API 26–33 worker while it prepares: "Preparing attachment". */
    fun preparing(): Notification = build(R.string.notification_transfer_preparing)

    /** The upload job and the worker uploading: "Sending attachment". */
    fun sending(): Notification = build(R.string.notification_transfer_sending)

    /** The download job and the worker downloading: "Downloading attachment". */
    fun downloading(): Notification = build(R.string.notification_transfer_downloading)

    /** The notification of [phase]. */
    fun of(phase: TransferPhase): Notification = when (phase) {
        TransferPhase.PREPARE -> preparing()
        TransferPhase.UPLOAD -> sending()
        TransferPhase.DOWNLOAD -> downloading()
    }

    private fun build(@StringRes text: Int): Notification = NotificationChannelSpec.TRANSFERS.builder(context)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle(strings.getString(text))
        .setProgress(0, 0, true)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .build()

    companion object {
        /** The foreground notification of [PrepareService]. */
        const val PREPARE_NOTIFICATION_ID = 2_001

        /** The notification of the upload job and of the worker, whatever it is doing. */
        const val TRANSFER_NOTIFICATION_ID = 2_002

        /** The notification of the download job. */
        const val DOWNLOAD_NOTIFICATION_ID = 2_003
    }
}
