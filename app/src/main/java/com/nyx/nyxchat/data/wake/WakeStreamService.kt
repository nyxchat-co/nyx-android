package com.nyx.nyxchat.data.wake

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The "stay connected" service (on at the Maximum privacy level only) (foreground service type `specialUse`): it keeps the wake
 * stream open while the app is closed, so a hit in the wake log is noticed within seconds. It holds
 * the persistent notification on its own channel, with one fixed text, and runs [WakeLogFollower],
 * which opens no database, Navia or key: what it injects is a root of `PrePinInjectionGraphTest`.
 * Not exported; its intent carries nothing.
 */
@AndroidEntryPoint
class WakeStreamService : Service() {

    @Inject
    lateinit var follower: WakeLogFollower

    @Inject
    lateinit var strings: AppLanguageStrings

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var stream: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        } catch (e: IllegalStateException) {
            // Started outside the foreground (ForegroundServiceStartNotAllowedException): the type only.
            Logger.w(TAG, "Wake stream refused a foreground start: ${e.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }
        followStream()
        return START_STICKY
    }

    /** After a swipe that killed the process, the next one gets this and no [onStartCommand], and is already in the foreground. */
    override fun onTaskRemoved(rootIntent: Intent?) = followStream()

    private fun followStream() {
        if (stream?.isActive == true) return
        stream = scope.launch {
            // follow() returns at once while the open app's own follower runs; the service takes over when that ends
            while (isActive) {
                follower.follow()
                delay(FOLLOW_RETAKE_MS)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification = NotificationChannelSpec.WAKE_CONNECTION.builder(this)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle(strings.getString(R.string.wake_connection_notification_title))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .build()

    companion object {
        private const val TAG = "WakeStreamService"
        const val NOTIFICATION_ID = 5_001
        private const val FOLLOW_RETAKE_MS = 30_000L

        /** Starts the service; false when the platform refused because the app is not in the foreground. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, WakeStreamService::class.java))
            true
        } catch (e: IllegalStateException) {
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeStreamService::class.java))
        }
    }
}
