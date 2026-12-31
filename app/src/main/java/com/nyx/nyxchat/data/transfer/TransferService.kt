package com.nyx.nyxchat.data.transfer

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Keeps the process alive while a device-to-device transfer runs, on the old phone and on the new
 * one (foreground service type `dataSync`). It holds no transfer logic and no key: the screen that
 * runs the [TransferServer] or [TransferClient] starts it while visible and stops it when the
 * session ends. Its intent carries only which [Kind] it is, which picks the notification text.
 *
 * The notification is ongoing and silent, on the transfers channel (secret on the lock screen), and
 * says one fixed text: never an address, a code or a name. The platform's `dataSync` time limit
 * (API 35+) stops the service through [onTimeout]; the session then fails on its own socket.
 */
@AndroidEntryPoint
class TransferService : Service() {

    @Inject
    lateinit var strings: AppLanguageStrings

    /** What the service runs for. The history of a linked device comes by itself, so its text names neither messages nor another device. */
    enum class Kind(val text: Int) {
        SENDING(R.string.notification_transfer_device_sending),
        RECEIVING(R.string.notification_transfer_device_receiving),
        LINKED(R.string.wake_connection_notification_title),
    }

    /** A session of this process asked for the service. */
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        started = true
        val kind = intent?.getStringExtra(EXTRA_KIND)?.let(Kind::valueOf) ?: Kind.SENDING
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(kind), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: IllegalStateException) {
            // Started outside the foreground (ForegroundServiceStartNotAllowedException): the type only.
            Logger.w(TAG, "Transfer refused a foreground start: ${e.javaClass.simpleName}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** After a swipe that killed the process, the next one gets this and no [onStartCommand]: its session went with the old one. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!started) stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Logger.w(TAG, "Transfer ran out of foreground time")
        stopSelf()
    }

    private fun notification(kind: Kind): Notification = NotificationChannelSpec.TRANSFERS.builder(this)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle(strings.getString(kind.text))
        .setProgress(0, 0, true)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setForegroundServiceBehavior(if (kind == Kind.LINKED) NotificationCompat.FOREGROUND_SERVICE_DEFERRED else NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .build()

    companion object {
        private const val TAG = "TransferService"
        private const val EXTRA_KIND = "kind"
        const val NOTIFICATION_ID = 2_004

        fun intent(context: Context, kind: Kind): Intent = Intent(context, TransferService::class.java).putExtra(EXTRA_KIND, kind.name)

        /** Starts the service; false when the platform refused because the app is not in the foreground. */
        fun start(context: Context, kind: Kind): Boolean = try {
            ContextCompat.startForegroundService(context, intent(context, kind))
            true
        } catch (e: IllegalStateException) {
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TransferService::class.java))
        }
    }
}
