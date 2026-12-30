package com.nyx.nyxchat.data.call

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Who shows and sounds the ring of a one-to-one call (`docs/protocols/calls.md`, "On the device"): the call service, the call screen, or the
 * notification on its own where the platform refuses the service (a ring outside the foreground that no HIGH-priority wake brought). While
 * the screen shows, or has just been launched for a new ring and [CallRinger.mayWaitForScreen], the ring is posted quietly and [CallRinger]
 * rings instead; when the screen goes, the notification rings again, and the screen is never reopened from that path.
 *
 * Everything about a ring changes under this object's lock, the launch timeout included. Only the first raise of a ring starts its record,
 * and whatever comes without one is late and does nothing, so nothing is posted for a ring that has ended.
 */
@Singleton
class RingPresenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notifications: dagger.Lazy<CallNotifications>,
    private val ringer: CallRinger,
    private val hiddenRings: HiddenRings,
) {
    /** Which raises may open the call screen themselves: the first one of a ring while it sounds, and the one after a refused answer. */
    enum class ScreenOpening { NEVER, FIRST_RING, REFUSED_ANSWER }

    /** What a ring is of. */
    private sealed interface RingKey {
        data object Direct : RingKey

        data class Group(val callId: String) : RingKey
    }

    /** A ring from its first raise to [end], or to the first raise of the ring that replaces it. */
    private class Ring {
        var aloud = false

        /** Only the first raise turns the screen on. */
        var raised = false

        /** The notification on [CallNotifications.RING_ID] is the loud one, so it may still be sounding. */
        var loudPosted = false

        /** When the call screen was launched and has not shown yet, or 0. */
        var launchedAt = 0L

        /** The call service could not go foreground and left the ring to the notification. */
        var handedOver = false
    }

    private val rings = mutableMapOf<RingKey, Ring>()
    private val handler = Handler(Looper.getMainLooper())

    /** The service that could not hold the ring leaves Telecom to the call that goes on. */
    @get:Synchronized
    val handedOver: Boolean get() = rings[RingKey.Direct]?.handedOver == true

    /** The notification stays quiet while the screen shows or its launch is still pending. */
    @Synchronized
    fun screenOwnsRing(): Boolean = ringQuiet(ringer.screenVisible, rings[RingKey.Direct]?.launchedAt ?: 0L, SystemClock.elapsedRealtime())

    @Synchronized
    fun raise(aloud: Boolean, opening: ScreenOpening) {
        val ring = (if (opening == ScreenOpening.FIRST_RING) newRing() else rings[RingKey.Direct]) ?: return
        ring.aloud = aloud
        ringer.follow(aloud)
        val loud = notifications.get().isLoud(aloud)
        // Read before the wake below turns the screen on; a user who turned off full-screen calls keeps the notification
        val overLockScreen = loud && ringer.mayOpenOverLockScreen()
        // A muted chat or Do Not Disturb never lights the screen
        if (!ring.raised && loud) {
            ringer.wakeScreen()
            hiddenRings.began(CallRinger.Screen.DIRECT)
        }
        ring.raised = true
        val foreground = (loud || opening == ScreenOpening.REFUSED_ANSWER) && ringer.appInForeground()
        if (opensCallScreen(foreground, ringer.screenVisible, opening != ScreenOpening.NEVER, overLockScreen)) {
            launchScreen(ring, waits = ringer.mayWaitForScreen(foreground))
        }
        if (CallService.start(context) || ringer.screenVisible) cancelPosted(ring) else post(ring, aloud)
    }

    private fun newRing(): Ring {
        // A ring that takes over with no end between them: what the other posted runs out on the other's time
        context.cancelCallNotification(CallNotifications.RING_ID)
        return Ring().also { rings[RingKey.Direct] = it }
    }

    /** No service holds the ring, so the notification is all of it. */
    private fun post(ring: Ring, aloud: Boolean) {
        ring.aloud = aloud
        // Without the service the process may be frozen, so the notification sounds and not the app
        ringer.stopHosted(CallRinger.Screen.DIRECT)
        val onScreen = screenOwnsRing()
        val loud = notifications.get().isLoud(aloud) && !onScreen
        // A second post soon after a loud one stops its sound on Android 15 and later
        if (ring.loudPosted && loud) return
        // A sounding ring cannot be silenced in place, and the system opens a full-screen intent only for a new notification
        if (ring.loudPosted != loud) cancelPosted(ring)
        // No ring outlives the answerable window of its offer, whatever becomes of this process
        context.postCallNotification(CallNotifications.RING_ID, notifications.get().incoming(fullScreenAllowed = true, aloud = aloud, timeoutMs = CallConstants.ANSWERABLE_OFFER_AGE_MS, onScreen = onScreen))
        ring.loudPosted = loud
    }

    /** The call service was refused every foreground start. */
    @Synchronized
    fun handOver(aloud: Boolean) {
        val ring = rings[RingKey.Direct] ?: return
        post(ring, aloud)
        ring.handedOver = true
    }

    /** The call service is in the foreground; where the system would not sound the notification, the app [rungByApp] from there. */
    @Synchronized
    fun hosted(rungByApp: Boolean) {
        rings[RingKey.Direct]?.handedOver = false
        if (rungByApp) ringer.host(CallRinger.Screen.DIRECT) else unhosted()
    }

    @Synchronized
    fun unhosted() = ringer.stopHosted(CallRinger.Screen.DIRECT)

    @Synchronized
    fun screenVisible(visible: Boolean) {
        ringer.callScreen(visible)
        if (!visible) return
        hiddenRings.over(CallRinger.Screen.DIRECT)
        rings[RingKey.Direct]?.launchedAt = 0L
    }

    /** The ring is answered or over. */
    @Synchronized
    fun end() {
        rings.remove(RingKey.Direct)
        hiddenRings.over(CallRinger.Screen.DIRECT)
        ringer.stop(CallRinger.Screen.DIRECT)
        context.cancelCallNotification(CallNotifications.RING_ID)
    }

    /** Where the ring [waits] for it, the screen is opened quietly; if it has not shown within the timeout, the heads-up comes back. */
    private fun launchScreen(ring: Ring, waits: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (waits) ring.launchedAt = now
        try {
            context.startActivity(CallActivity.intent(context))
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Call screen not opened: ${e.javaClass.simpleName}")
            ring.launchedAt = 0L
            return
        }
        if (waits) handler.postDelayed({ launchTimedOut(ring, now) }, CallRinger.LAUNCH_TIMEOUT_MS)
    }

    @Synchronized
    private fun launchTimedOut(ring: Ring, launchedAt: Long) {
        // The ring ended, or its screen showed or was launched again
        if (rings[RingKey.Direct] !== ring || ring.launchedAt != launchedAt) return
        ring.launchedAt = 0L
        // As the ring is now: the chat may have turned out to be muted since the launch
        raise(ring.aloud, ScreenOpening.NEVER)
    }

    private fun cancelPosted(ring: Ring) {
        ring.loudPosted = false
        context.cancelCallNotification(CallNotifications.RING_ID)
    }

    private companion object {
        const val TAG = "RingPresenter"
    }
}
