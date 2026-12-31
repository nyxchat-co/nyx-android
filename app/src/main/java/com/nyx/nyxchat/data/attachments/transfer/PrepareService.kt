package com.nyx.nyxchat.data.attachments.transfer

import android.app.InvalidForegroundServiceTypeException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Preparation on every API level (`docs/protocols/attachments.md`, "On the device"): a foreground service, so preparing an item the
 * user picked, re-encoding a photo, transcoding a video and encrypting either, survives the user
 * leaving the app. A transcode runs here and never in an upload job. Its type is `mediaProcessing`
 * on API 35+ and `dataSync` below; its notification is "Preparing attachment".
 *
 * The app starts it while visible, when the user sends; its intent carries nothing. Each start
 * runs one prepare pass over the transfer queue, after the one before it, and the service stops
 * itself once its last pass ends. A pass that ends wanting another try is run again, after
 * [RERUN_DELAY_MILLIS], until the runner has counted the stalls that fail the message
 * ([runPasses]); the service has no platform back-off to do it. A send that lands while a pass
 * prepares is taken by that pass ([TransferRunner.offerWork]) rather than starting the service
 * again. The app lock stops it ([TransferManager]). A stop that comes before a start was answered waits for that answer:
 * the platform ends the app that stops a service it was asked to start in the foreground and has not yet.
 *
 * Its fields are `dagger.Lazy`, so a start in a process with no session builds nothing that holds
 * a key: the job checks the session first and ends.
 */
@AndroidEntryPoint
class PrepareService : Service() {

    @Inject
    lateinit var transferJob: dagger.Lazy<TransferJob>

    @Inject
    lateinit var transferRunner: dagger.Lazy<TransferRunner>

    @Inject
    lateinit var transferManager: dagger.Lazy<TransferManager>

    @Inject
    lateinit var notifications: dagger.Lazy<TransferNotifications>

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The passes started and not ended, touched on the main thread only. */
    private var passes = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForegroundAsAnyDeclaredType()
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException: started outside the foreground. The type
            // and the platform's message only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Preparation refused a foreground start: ${e.javaClass.simpleName} (${e.message})")
            transferRunner.get().preparationNotStarted()
            // Nothing else asks again: the next connection or foregrounding must
            transferManager.get().rescheduleLater()
            startAnswered()
            if (passes == 0) stopSelf()
            return START_NOT_STICKY
        }
        if (startAnswered()) {
            stopSelf()
            return START_NOT_STICKY
        }
        passes++
        scope.launch {
            try {
                // The service has no platform back-off, so a pass that ends wanting another
                // try is run again here, as many times as the runner counts a stall before it fails the
                // message (RETRIES_SPENT): an unreadable pick does not show Preparing until the next
                // connections and foregroundings have counted the rest. A pass still wanting a try after
                // those is run again by the next connection, foregrounding or PIN.
                val outcome = runPreparePasses { transferJob.get().run(setOf(TransferPhase.PREPARE)) { } }
                if (outcome == TransferJobOutcome.RETRY) transferManager.get().rescheduleLater()
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    passes--
                    if (passes == 0) stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * After a swipe that killed the process, the next one gets this and no [onStartCommand]. It has no session to prepare
     * with, and the PIN schedules what is left ([TransferManager.rescheduleAfterPin]).
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (passes == 0) stopSelf()
    }

    /** A `mediaProcessing` or `dataSync` service that ran out of its daily time stops at once. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Logger.w(TAG, "Preparation ran out of foreground time")
        transferRunner.get().cancelRunning()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Goes foreground as [foregroundType], and as `dataSync` when the platform calls that type
     * invalid. The manifest declares both, yet a device on Android 17 refused `mediaProcessing`
     * with [android.app.InvalidForegroundServiceTypeException] ("Starting FGS with type none …
     * has been prohibited"), and the photo then stayed on "Preparing" for good; `dataSync` started. The refusal's message is the platform's own text about the types, with
     * nothing of the user's in it, so it is logged to say why.
     */
    private fun startForegroundAsAnyDeclaredType() {
        val preferred = foregroundType()
        try {
            ServiceCompat.startForeground(this, TransferNotifications.PREPARE_NOTIFICATION_ID, notifications.get().preparing(), preferred)
        } catch (e: IllegalStateException) {
            if (preferred == ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC || !isInvalidType(e)) throw e
            Logger.w(TAG, "mediaProcessing refused (${e.message}); starting as dataSync")
            ServiceCompat.startForeground(
                this,
                TransferNotifications.PREPARE_NOTIFICATION_ID,
                notifications.get().preparing(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }
    }

    private fun isInvalidType(e: IllegalStateException): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && e is InvalidForegroundServiceTypeException

    companion object {
        private const val TAG = "PrepareService"

        /** The type of the foreground start: `mediaProcessing` exists from API 35. */
        fun foregroundType(sdkInt: Int = Build.VERSION.SDK_INT): Int = if (sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }

        /** The intent that starts it: no extras, no data. */
        fun intent(context: Context): Intent = Intent(context, PrepareService::class.java)

        /**
         * Starts the preparation; false when the platform refused, because the app is not in the
         * foreground.
         */
        fun start(context: Context): Boolean = synchronized(this) {
            try {
                ContextCompat.startForegroundService(context, intent(context))
                unanswered++
                stopOwed = false
                true
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException, or a background start refused below API 31
                false
            }
        }

        fun stop(context: Context): Unit = synchronized(this) {
            if (unanswered > 0) stopOwed = true else context.stopService(intent(context))
        }

        /** Starts asked for that [onStartCommand] has not answered, and whether a stop waits for that. */
        private var unanswered = 0
        private var stopOwed = false

        /** A start went foreground or was refused: true when it was the last one and a stop waited for it. */
        internal fun startAnswered(): Boolean = synchronized(this) {
            unanswered = (unanswered - 1).coerceAtLeast(0)
            val stops = unanswered == 0 && stopOwed
            if (stops) stopOwed = false
            stops
        }
    }
}
