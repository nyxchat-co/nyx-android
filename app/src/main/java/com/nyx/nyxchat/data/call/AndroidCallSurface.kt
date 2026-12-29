package com.nyx.nyxchat.data.call

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import com.nyx.nyxchat.domain.notification.PushRingNotices
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The OS side of the call effects (`docs/protocols/calls.md`, "On the device"). The service is the ring: it posts the
 * generic `CallStyle` notification with its full-screen intent. When the platform refuses a
 * foreground start (a ring outside the foreground that no HIGH-priority wake brought), the same
 * notification is posted on its own, under [CallNotifications.RING_ID], and [clearRing] takes it
 * back once the call is answered or over. While the call screen shows, or has just been launched
 * for a new ring and [CallRinger.mayWaitForScreen], the ring is re-posted quietly and [CallRinger] rings
 * instead; when the screen goes, the notification rings again, and the screen is never reopened from that path.
 *
 * The socket manager and the notification builder are [dagger.Lazy], so a ring wake without keys
 * builds neither.
 */
@Singleton
class AndroidCallSurface @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notifications: dagger.Lazy<CallNotifications>,
    private val socket: dagger.Lazy<WebSocketManager>,
    private val ringer: CallRinger,
    private val engagement: CallEngagement,
    private val lockScreenOffer: LockScreenCallsPrompt,
    private val hiddenRings: HiddenRings,
    private val notices: PushRingNotices,
) : CallSurface {
    private val handler = Handler(Looper.getMainLooper())

    /** A ring has been raised since the last [clearRing]: only its first raise turns the screen on. */
    private var ringRaised = false

    /** The ring posted on [CallNotifications.RING_ID] is the loud one, so it may still be sounding. */
    private var ringLoud = false

    /** The last missed call was posted over one that still stood: the two share [CallNotifications.MISSED_ID]. */
    @Volatile
    private var missedBefore = false

    /** The platform refused the last [hostCall]: the call has no service until a call screen is visible. */
    @Volatile
    private var callRefused = false

    /** The same for the last [hostGroupCall], which a 1:1 [clearRing] does not touch. */
    @Volatile
    private var groupRefused = false

    override fun hostCall() {
        callRefused = !startHost()
    }

    override fun hostGroupCall() {
        groupRefused = !startHost()
    }

    private fun startHost(): Boolean {
        val started = CallService.start(context)
        if (!started) Logger.w(TAG, "Call service not started: the platform refused a background start")
        return started
    }

    override fun retryHost() {
        if (callRefused) hostCall()
        if (groupRefused && engagement.groupEngaged) hostGroupCall() else groupRefused = false
    }

    override fun raiseRing(aloud: Boolean) = raise(aloud, ScreenOpening.NEVER)

    override fun raiseNewRing(aloud: Boolean) = raise(aloud, ScreenOpening.REFUSED_ANSWER)

    override fun raiseFirstRing(aloud: Boolean) = raise(aloud, ScreenOpening.FIRST_RING)

    /** Which raises may open the call screen themselves: the first one of a ring while it sounds, and the one after a refused answer. */
    private enum class ScreenOpening { NEVER, FIRST_RING, REFUSED_ANSWER }

    private fun raise(aloud: Boolean, opening: ScreenOpening) {
        ringer.follow(aloud)
        val loud = notifications.get().isLoud(aloud)
        // Read before the wake below turns the screen on; a user who turned off full-screen calls keeps the notification
        val overLockScreen = loud && ringer.mayOpenOverLockScreen()
        // A muted chat or Do Not Disturb never lights the screen
        if (!ringRaised && loud) {
            ringer.wakeScreen()
            hiddenRings.began(CallRinger.Screen.DIRECT)
        }
        ringRaised = true
        val foreground = (loud || opening == ScreenOpening.REFUSED_ANSWER) && ringer.appInForeground()
        if (opensCallScreen(foreground, ringer.screenVisible, opening != ScreenOpening.NEVER, overLockScreen)) launchScreen(aloud, waits = ringer.mayWaitForScreen(foreground))
        if (CallService.start(context) || ringer.screenVisible) {
            cancelRing()
        } else {
            postRingWithoutService(aloud)
        }
    }

    override fun postRingWithoutService(aloud: Boolean) {
        // Without the service the process may be frozen, so the notification sounds and not the app
        ringer.stopHosted(CallRinger.Screen.DIRECT)
        // No ring outlives the answerable window of its offer, whatever becomes of this process
        val onScreen = ringer.screenOwnsRing()
        val loud = notifications.get().isLoud(aloud) && !onScreen
        // A second post soon after a loud one stops its sound on Android 15 and later
        if (ringLoud && loud) return
        // A sounding ring cannot be silenced in place, and the system opens a full-screen intent only for a new notification
        if (ringLoud != loud) cancelRing()
        notify(CallNotifications.RING_ID, notifications.get().incoming(fullScreenAllowed = true, aloud = aloud, timeoutMs = CallConstants.ANSWERABLE_OFFER_AGE_MS, onScreen = onScreen))
        ringLoud = loud
    }

    /** Where the ring [waits] for it, the screen is opened quietly; if it has not shown within the timeout, the heads-up comes back. */
    private fun launchScreen(aloud: Boolean, waits: Boolean) {
        if (waits) ringer.launchedAt = SystemClock.elapsedRealtime()
        try {
            context.startActivity(CallActivity.intent(context))
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Call screen not opened: ${e.javaClass.simpleName}")
            ringer.launchedAt = 0L
            return
        }
        if (!waits) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (ringer.launchedAt != 0L && !ringer.screenVisible) {
                ringer.launchedAt = 0L
                raise(aloud, ScreenOpening.NEVER)
            }
        }, CallRinger.LAUNCH_TIMEOUT_MS)
    }

    override fun clearRing() {
        ringRaised = false
        hiddenRings.over(CallRinger.Screen.DIRECT)
        callRefused = false
        handler.removeCallbacksAndMessages(null)
        ringer.launchedAt = 0L
        ringer.stop(CallRinger.Screen.DIRECT)
        cancelRing()
    }

    override fun setScreenVisible(visible: Boolean) {
        ringer.screenVisible = visible
        // A visible activity is an exemption from the background start rules: the service the background refused starts now
        if (visible) retryHost()
        if (visible) {
            hiddenRings.over(CallRinger.Screen.DIRECT)
            ringer.launchedAt = 0L
            handler.removeCallbacksAndMessages(null)
        }
    }

    private fun cancelRing() {
        ringLoud = false
        cancel(CallNotifications.RING_ID)
    }

    override fun postMissedCall() {
        missedBefore = context.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty().any { it.id == CallNotifications.MISSED_ID }
        notify(CallNotifications.MISSED_ID, notifications.get().missed())
        lockScreenOffer.onMissedCall()
    }

    override fun clearMissedCall() = cancel(CallNotifications.MISSED_ID)

    override fun takeBackMissedCall() {
        if (!missedBefore) clearMissedCall()
    }

    override fun pushRingStarted() = notices.pushRingStarted()

    override fun pushRingOver(opened: Boolean) = notices.pushRingOver(opened)

    /** From the foreground only: `FETCHING` dials with the session the PIN just opened. */
    override fun fetchCallLane() {
        socket.get().connectForRing()
    }

    @SuppressLint("MissingPermission")
    private fun notify(id: Int, notification: android.app.Notification) {
        try {
            context.getSystemService(NotificationManager::class.java)?.notify(id, notification)
        } catch (e: SecurityException) {
            Logger.w(TAG, "Call notification refused: ${e.javaClass.simpleName}")
        }
    }

    private fun cancel(id: Int) {
        try {
            context.getSystemService(NotificationManager::class.java)?.cancel(id)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Call notification not cleared: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "CallSurface"
    }
}
