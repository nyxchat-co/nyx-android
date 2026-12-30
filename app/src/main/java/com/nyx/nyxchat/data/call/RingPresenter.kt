package com.nyx.nyxchat.data.call

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Who shows and sounds a ring, of a one-to-one call or of a group call that started (`docs/protocols/calls.md`, "On the device"): the call
 * service, the ring's screen, or the notification on its own where the platform refuses the service (a ring outside the foreground that no
 * HIGH-priority wake brought). While the screen shows, or has just been launched for a new ring and [CallRinger.mayWaitForScreen], no loud
 * notification is up and the app rings instead; when the screen goes, the notification rings again, and the screen is never reopened from
 * that path. A group ring takes the service only where the app rings itself ([CallRinger.ringsItself]).
 *
 * Everything about a ring changes under this object's lock, the launch timeouts included. Only the first raise of a ring starts its record,
 * and whatever comes without one is late and does nothing, so nothing is posted for a ring that has ended.
 */
@Singleton
class RingPresenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notifications: dagger.Lazy<CallNotifications>,
    private val ringer: CallRinger,
    private val hiddenRings: HiddenRings,
    private val engagement: CallEngagement,
) {
    /** A one-to-one ring from its first raise to its end, or to the first raise of the ring that replaces it. */
    private class DirectRing {
        /** Null while the ring of a push has no call yet. */
        var callId: CallId? = null

        /** As the chat has it; what a group call or Do Not Disturb leave of it is asked where it sounds. */
        var aloud = false

        /** The loud notification is up, on [CallNotifications.RING_ID]. */
        var posted = false

        /** When the call screen was launched and has not shown yet, or 0. */
        var launchedAt = 0L

        /** The call service could not go foreground and left the ring to the notification. */
        var handedOver = false
    }

    /** A group ring: when it runs out, by the phone's clock, and whether a notification of its own is up. */
    private class GroupRing(var endsAt: Long = 0, var posted: Boolean = false)

    private var direct: DirectRing? = null
    private val groupRings = mutableMapOf<String, GroupRing>()
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var screenShown = false

    /** The group ring that sounds at its own screen. */
    private var groupOnScreen: String? = null

    /** The app rings from the call service, which holds the foreground: no process that is frozen or gone rings on. */
    private var serviceRings = false
    private var serviceRingsGroup = false

    /** A call is on, as the call service last had it: no ring sounds beside it. */
    private var engaged = false

    private val groups = MutableStateFlow(emptySet<String>())
    val ringingGroups: StateFlow<Set<String>> = groups.asStateFlow()

    private val held = MutableStateFlow<String?>(null)

    /** The group ring the call service is to hold the foreground for. */
    val heldGroup: StateFlow<String?> = held.asStateFlow()

    /** The service that could not hold the ring leaves Telecom to the call that goes on. */
    @get:Synchronized
    val handedOver: Boolean get() = direct?.handedOver == true

    /** The notification stays quiet while the screen shows or its launch is still pending. */
    @Synchronized
    fun screenOwnsRing(): Boolean = ringQuiet(screenShown, direct?.launchedAt ?: 0L, SystemClock.elapsedRealtime())

    /** The one-to-one ring as the state has it now; [callId] is null while the ring of a push has no call yet. */
    @Synchronized
    fun follow(callId: CallId?, aloud: Boolean) {
        // A push ring and the call read for it are one ring. A call that is gone, or another one, is a new ring, also where no end was seen between
        val known = direct?.takeIf { it.callId == null || it.callId == callId }
        val ring = known ?: newRing()
        ring.callId = callId
        present(ring, aloud, newRing = known == null, refusedAnswer = false)
    }

    /** The ring that is up, raised again; only after a refused answer may it open the call screen. */
    @Synchronized
    fun raise(aloud: Boolean, refusedAnswer: Boolean = false) {
        present(direct ?: return, aloud, newRing = false, refusedAnswer)
    }

    private fun newRing(): DirectRing {
        // A ring that takes over with no end between them: what the other posted runs out on the other's time
        context.cancelCallNotification(CallNotifications.RING_ID)
        return DirectRing().also { direct = it }
    }

    private fun present(ring: DirectRing, wanted: Boolean, newRing: Boolean, refusedAnswer: Boolean) {
        // Nothing sounds over a group call that is on
        val aloud = wanted && !engagement.groupEngaged
        ring.aloud = wanted
        if (!aloud) serviceRings = false
        sound()
        val loud = notifications.get().isLoud(aloud)
        // Read before the wake below turns the screen on; a user who turned off full-screen calls keeps the notification
        val overLockScreen = loud && ringer.mayOpenOverLockScreen()
        // A muted chat or Do Not Disturb never lights the screen
        if (newRing && loud) {
            ringer.wakeScreen()
            hiddenRings.began(HiddenRings.Screen.DIRECT) { screenShown }
        }
        val foreground = (loud || refusedAnswer) && ringer.appInForeground()
        if (opensCallScreen(foreground, screenShown, newRing || refusedAnswer, overLockScreen)) {
            val now = SystemClock.elapsedRealtime()
            // Where the ring waits for it, the screen is opened quietly; if it has not shown in time, the heads-up comes back
            val waiting = launch(CallActivity.intent(context), ringer.mayWaitForScreen(foreground)) {
                // Unless the ring ended, or its screen showed or was launched again
                if (direct === ring && ring.launchedAt == now) {
                    ring.launchedAt = 0L
                    // As the ring is now: the chat may have turned out to be muted since the launch
                    raise(ring.aloud)
                }
            }
            ring.launchedAt = if (waiting) now else 0L
        }
        if (CallService.start(context) || screenShown) cancelPosted(ring) else post(ring, wanted)
    }

    /** No service holds the ring, so the notification is all of it. */
    private fun post(ring: DirectRing, aloud: Boolean) {
        ring.aloud = aloud
        // Without the service the process may be frozen, so the notification sounds and not the app
        serviceRings = false
        sound()
        if (engagement.groupEngaged) return cancelPosted(ring)
        val onScreen = screenOwnsRing()
        val loud = notifications.get().isLoud(aloud) && !onScreen
        // A second post soon after a loud one stops its sound on Android 15 and later
        if (ring.posted && loud) return
        // A sounding ring cannot be silenced in place, and the system opens a full-screen intent only for a new notification
        if (ring.posted != loud) cancelPosted(ring)
        // No ring outlives the answerable window of its offer, whatever becomes of this process
        context.postCallNotification(CallNotifications.RING_ID, notifications.get().incoming(fullScreenAllowed = true, aloud = aloud, timeoutMs = CallConstants.ANSWERABLE_OFFER_AGE_MS, onScreen = onScreen))
        ring.posted = loud
    }

    /**
     * The call service is in the foreground, with [notice] as its notification; where the system would not sound that, the app [rungByApp]
     * from there. A held group ring is under the service's notification, or, where that is another's, has one of its own.
     */
    @Synchronized
    internal fun hosted(rungByApp: Boolean, notice: ServiceNotice) {
        val ring = direct
        ring?.handedOver = false
        serviceRings = rungByApp
        engage(notice == ServiceNotice.CALL)
        if (engaged) ring?.let(::cancelPosted)
        held.value?.let { callId ->
            if (notice == ServiceNotice.GROUP_RING) {
                cancelGroup(callId)
            } else if (groupRings[callId]?.posted == false) {
                postGroup(callId, rungByApp = true)
            }
            serviceRingsGroup = true
        }
        sound()
    }

    /** The service goes, unless something is still [toHost]: asked here, under the lock every ring changes under. */
    @Synchronized
    fun release(toHost: () -> Boolean = { false }): Boolean {
        if (toHost()) return false
        serviceRings = false
        engage(false)
        sound()
        return true
    }

    /**
     * A call that is on is not rung over. A group ring with a notification of its own is posted anew, as it may sound now: an update
     * neither silences one nor makes one sound.
     */
    private fun engage(on: Boolean) {
        if (engaged == on) return
        engaged = on
        // Do Not Disturb since it was posted: it stays as quiet as it is
        if (!on && !notifications.get().isLoud(aloud = true)) return
        groupRings.filter { (callId, ring) -> ring.posted && leftOf(callId) > 0 }.keys.forEach {
            cancelGroup(it)
            postGroup(it, rungByApp = ringer.ringsItself())
        }
    }

    @Synchronized
    fun screenVisible(visible: Boolean) {
        screenShown = visible
        if (!visible) return
        hiddenRings.over(HiddenRings.Screen.DIRECT)
        direct?.launchedAt = 0L
    }

    /** The one-to-one ring is answered or over. */
    @Synchronized
    fun end() {
        direct = null
        serviceRings = false
        hiddenRings.over(HiddenRings.Screen.DIRECT)
        sound()
        context.cancelCallNotification(CallNotifications.RING_ID)
    }

    /** A group call that may sound started; its ring runs out at [endsAt]. It opens no screen where a one-to-one ring [holdsScreen]. */
    @Synchronized
    fun ringGroup(callId: String, endsAt: Long, holdsScreen: Boolean) {
        // The 1:1 screen may still be closing, when its generic ring became this one
        val foreground = ringer.appInForeground(withCallScreen = true)
        val opens = opensCallScreen(foreground, holdsScreen, newRing = groups.value.isEmpty(), overLockScreen = ringer.mayOpenOverLockScreen())
        groupRings.getOrPut(callId) { GroupRing() }.endsAt = endsAt
        groups.value += callId
        ringer.wakeScreen()
        if (groupOnScreen == null) hiddenRings.began(HiddenRings.Screen.GROUP) { screenShown }
        val waits = opens && ringer.mayWaitForScreen(foreground)
        // Before the screen, which takes the notification back once it shows
        if (!waits) soundGroup(callId)
        if (!opens) return
        val waiting = launch(GroupCallActivity.ring(context, callId), waits) { if (groupOnScreen != callId) soundGroup(callId) }
        if (waits && !waiting) soundGroup(callId)
    }

    @Synchronized
    fun groupScreen(callId: String, visible: Boolean) {
        if (callId !in groupRings) return
        if (visible) {
            groupOnScreen?.takeIf { it != callId }?.let(::soundGroup)
            groupOnScreen = callId
            hiddenRings.over(HiddenRings.Screen.GROUP)
            cancelGroup(callId)
            letGo(callId)
            sound()
        } else {
            // First, so a ring that the service takes up again does not stop in between
            soundGroup(callId)
            leaveScreen(callId)
        }
    }

    @Synchronized
    fun endGroup(callId: String) {
        groupRings.remove(callId)
        groups.value -= callId
        if (groups.value.isEmpty()) hiddenRings.over(HiddenRings.Screen.GROUP)
        leaveScreen(callId)
        letGo(callId)
        cancelGroup(callId)
        // Another that rang beside it has only a silent notification where the app rings itself
        groups.value.firstOrNull()?.takeIf { held.value == null && groupOnScreen == null && ringer.ringsItself() }?.let {
            cancelGroup(it)
            soundGroup(it)
        }
    }

    @Synchronized
    fun groupNotification(callId: String): Notification = notifications.get().incomingGroup(callId, leftOf(callId).coerceAtLeast(1), rungByApp = true)

    /** The call service was refused every foreground start: each ring it was to hold is left to its notification. */
    @Synchronized
    fun hostRefused(directAloud: Boolean? = null) {
        val ring = direct
        if (directAloud != null && ring != null) {
            post(ring, directAloud)
            ring.handedOver = true
        }
        val callId = held.value ?: return
        letGo(callId)
        postGroup(callId, rungByApp = false)
    }

    /** Has the group ring of [callId] sound, for as long as it has left. */
    private fun soundGroup(callId: String) {
        val ring = groupRings[callId] ?: return
        if (leftOf(callId) <= 0 || held.value == callId || ring.posted || !notifications.get().isLoud(aloud = true)) return
        val itself = ringer.ringsItself()
        if (itself && held.value == null) {
            held.value = callId
            if (!CallService.start(context)) hostRefused()
        } else {
            postGroup(callId, rungByApp = itself)
        }
    }

    private fun postGroup(callId: String, rungByApp: Boolean) {
        groupRings[callId]?.posted = true
        context.postGroupNotification(GROUP_RING_TAG, callId, notifications.get().incomingGroup(callId, leftOf(callId), rungByApp || engaged))
    }

    private fun cancelGroup(callId: String) {
        groupRings[callId]?.posted = false
        context.cancelGroupNotification(GROUP_RING_TAG, callId)
    }

    private fun leftOf(callId: String): Long = (groupRings[callId]?.endsAt ?: 0) - System.currentTimeMillis()

    /** The service is not to hold the group ring of [callId] any more; one that sounds at its screen goes on there. */
    private fun letGo(callId: String) {
        if (!held.compareAndSet(callId, null)) return
        serviceRingsGroup = false
        sound()
    }

    private fun leaveScreen(callId: String) {
        if (groupOnScreen != callId) return
        groupOnScreen = null
        // The ring the service holds takes over from the screen's with no gap
        if (held.value != null) serviceRingsGroup = true
        sound()
    }

    /** The app's own ringtone plays while any ring wants it, so one screen can close while the other already shows. */
    private fun sound() = ringer.ring(
        serviceRings || (serviceRingsGroup && !engaged) || groupOnScreen != null || (screenShown && !engagement.groupEngaged && direct?.aloud == true),
    )

    /** Opens [screen]; where the ring [waits] for it, [late] runs under the lock once it has had its time. False where nothing waits. */
    private fun launch(screen: Intent, waits: Boolean, late: () -> Unit): Boolean {
        if (!context.openCallScreen(screen) || !waits) return false
        handler.postDelayed({ synchronized(this) { late() } }, CallRinger.LAUNCH_TIMEOUT_MS)
        return true
    }

    private fun cancelPosted(ring: DirectRing) {
        ring.posted = false
        context.cancelCallNotification(CallNotifications.RING_ID)
    }

    private companion object {
        const val GROUP_RING_TAG = "gcall-ring"
    }
}

/** What the call service's notification is. */
internal enum class ServiceNotice {
    CALL,
    RING,
    GROUP_RING,

    /** Nothing to host: a start still owes its notification, which rings nobody and quiets nothing. */
    NONE,
}

/** While a call is [engaged] the service's notification is that call's: a second ring neither shows nor sounds there. */
internal fun noticeFor(ringsHere: Boolean, groupHeld: Boolean, engaged: Boolean): ServiceNotice = when {
    engaged -> ServiceNotice.CALL
    ringsHere -> ServiceNotice.RING
    groupHeld -> ServiceNotice.GROUP_RING
    else -> ServiceNotice.NONE
}

/** False when the platform refused the window. */
internal fun Context.openCallScreen(screen: Intent): Boolean = try {
    startActivity(screen)
    true
} catch (e: RuntimeException) {
    Logger.w("RingPresenter", "Call screen not opened: ${e.javaClass.simpleName}")
    false
}
