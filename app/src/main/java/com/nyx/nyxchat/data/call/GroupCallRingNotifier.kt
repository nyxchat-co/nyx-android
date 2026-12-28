package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The ring of a group call that started (`docs/protocols/group-calls.md`, "Announcing"), in the shape of a 1:1 ring: the same
 * notification, the same channel and, by the same rule ([opensCallScreen]), its own screen ([GroupCallActivity]). Generic text only. It stops
 * on Join and on Decline, turns into one missed call when nobody answered, and goes by itself once the start is
 * [GroupCallRules.RING_MAX_AGE_MS] old. While that screen shows, or has just been launched and [CallRinger.mayWaitForScreen], [CallRinger]
 * rings in the notification's place. Where [CallRinger.ringsItself], the call service holds the ring ([hosted]) and [CallRinger] rings
 * from there until the screen shows; the notification sounds only if the service may not start.
 */
@Singleton
class GroupCallRingNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notifications: CallNotifications,
    private val ringer: CallRinger,
    private val hiddenRings: HiddenRings,
    private val directCalls: dagger.Lazy<CallController>,
) : GroupCallRinger {
    private val rings = MutableStateFlow(emptySet<String>())

    override val ringing: StateFlow<Set<String>> = rings.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())

    /** When each ring runs out, by the phone's clock. */
    private val endsAt = ConcurrentHashMap<String, Long>()

    /** The rings whose notification is up. */
    private val posted = mutableSetOf<String>()

    /** The ring that sounds at its own screen. */
    private var onScreen: String? = null

    private val held = MutableStateFlow<String?>(null)

    /** The ring the call service holds the foreground for. */
    val hosted: StateFlow<String?> = held.asStateFlow()

    override fun ring(call: GroupCall) {
        val end = call.receivedAtMs + GroupCallRules.RING_MAX_AGE_MS
        // The notification is what sounds, so without it there is no ring to light the screen for
        if (end <= System.currentTimeMillis() || !NotificationManagerCompat.from(context).areNotificationsEnabled() || !notifications.isLoud(aloud = true)) return
        // The 1:1 screen may still be closing, when its generic ring became this one
        val foreground = ringer.appInForeground(withCallScreen = true)
        val opensScreen = opensCallScreen(
            foreground = foreground,
            holdsScreen = directCalls.get().state.value.ringsHere,
            newRing = rings.value.isEmpty(),
            overLockScreen = ringer.mayOpenOverLockScreen(),
        )
        endsAt[call.callId] = end
        rings.update { it + call.callId }
        ringer.wakeScreen()
        if (onScreen == null) hiddenRings.began(CallRinger.Screen.GROUP)
        val screen = GroupCallActivity.ring(context, call.callId)
        when {
            !opensScreen -> sound(call.callId)
            !ringer.mayWaitForScreen(foreground) -> {
                // Before the screen, which takes the notification back once it shows
                sound(call.callId)
                openScreen(screen)
            }
            openScreen(screen) -> handler.postDelayed({ if (onScreen != call.callId) sound(call.callId) }, CallRinger.LAUNCH_TIMEOUT_MS)
            else -> sound(call.callId)
        }
    }

    /** Has the notification of [callId] ring, for as long as the ring has left. */
    @Synchronized
    private fun sound(callId: String) {
        val left = leftOf(callId)
        if (left <= 0 || held.value == callId || callId in posted || !notifications.isLoud(aloud = true)) return
        val itself = ringer.ringsItself()
        if (itself && held.value == null) {
            held.value = callId
            if (!CallService.start(context)) hostRefused()
        } else {
            postRing(callId, left, rungByApp = itself)
        }
    }

    private fun postRing(callId: String, left: Long, rungByApp: Boolean) {
        posted += callId
        post(RING, callId, notifications.incomingGroup(callId, left, rungByApp))
    }

    private fun cancelRing(callId: String) {
        posted -= callId
        cancel(RING, callId)
    }

    private fun leftOf(callId: String): Long = (endsAt[callId] ?: 0) - System.currentTimeMillis()

    /** The notification of the ring that is [hosted], for the service. */
    fun hostedNotification(): Notification? = held.value?.let { notifications.incomingGroup(it, leftOf(it).coerceAtLeast(1), rungByApp = true) }

    /**
     * The service is in the foreground and holds the ring that is [hosted]: under its notification, or, where that is a 1:1 call's
     * ([besideCall]), with one of its own. An [engaged] call is not rung over.
     */
    @Synchronized
    fun hostStarted(besideCall: Boolean, engaged: Boolean) {
        val callId = held.value ?: return
        if (!besideCall) {
            cancelRing(callId)
        } else if (callId !in posted) {
            postRing(callId, leftOf(callId), rungByApp = true)
        }
        if (engaged) ringer.stopHosted(CallRinger.Screen.GROUP) else ringer.host(CallRinger.Screen.GROUP)
    }

    /** The service may not start, and the notification rings instead. */
    @Synchronized
    fun hostRefused() {
        val callId = held.value ?: return
        letGo(callId)
        postRing(callId, leftOf(callId), rungByApp = false)
    }

    /** The service is not to hold the ring of [callId] any more; one that sounds at its screen goes on there. */
    private fun letGo(callId: String) {
        if (!held.compareAndSet(callId, null)) return
        if (onScreen == null) ringer.stop(CallRinger.Screen.GROUP)
    }

    @Synchronized
    override fun screenShows(callId: String, visible: Boolean) {
        if (callId !in rings.value) return
        if (visible) {
            onScreen?.takeIf { it != callId }?.let(::sound)
            onScreen = callId
            hiddenRings.over(CallRinger.Screen.GROUP)
            cancelRing(callId)
            ringer.play(CallRinger.Screen.GROUP)
            letGo(callId)
        } else {
            // First, so a ring that the service takes up again does not stop in between
            sound(callId)
            silence(callId)
        }
    }

    private fun silence(callId: String) {
        if (onScreen != callId) return
        onScreen = null
        if (held.value == null) ringer.stop(CallRinger.Screen.GROUP)
    }

    /** The platform refuses the window without a word once the person left the app, so the way in is posted first; the window takes it back. */
    override fun answered(callId: String, confirmed: Boolean) {
        post(ANSWERED, callId, notifications.answeredGroup(callId, ANSWERED_KEPT_MS))
        // The window of the generic ring shows the same picture, so nothing is to move between the two
        openScreen(GroupCallActivity.join(context, GroupCallJoin(callId, GroupCallOrigin.RING, confirmed = confirmed)).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    override fun ended(callId: String) = cancel(ANSWERED, callId)

    @Synchronized
    override fun stop(callId: String) {
        endsAt -= callId
        rings.update { it - callId }
        if (rings.value.isEmpty()) hiddenRings.over(CallRinger.Screen.GROUP)
        silence(callId)
        letGo(callId)
        cancelRing(callId)
        // Another that rang beside it has only a silent notification where the app rings itself
        rings.value.firstOrNull()?.takeIf { held.value == null && onScreen == null && ringer.ringsItself() }?.let {
            cancelRing(it)
            sound(it)
        }
        listOf(MISSED, ANSWERED).forEach { cancel(it, callId) }
    }

    /** Under a tag of its own: the ring's timeout would take down whatever replaced it. */
    override fun missed(callId: String) {
        stop(callId)
        post(MISSED, callId, notifications.missed(group = true))
    }

    private fun openScreen(screen: Intent): Boolean = try {
        context.startActivity(screen)
        true
    } catch (e: RuntimeException) {
        Logger.w(TAG, "Group call screen not opened: ${e.javaClass.simpleName}")
        false
    }

    private fun cancel(tag: String, callId: String) = NotificationManagerCompat.from(context).cancel(tag, callId.hashCode())

    private fun post(tag: String, callId: String, notification: Notification) {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (permitted) NotificationManagerCompat.from(context).notify(tag, callId.hashCode(), notification)
    }

    private companion object {
        const val TAG = "GroupCallRing"
        const val RING = "gcall-ring"
        const val MISSED = "gcall-missed"
        const val ANSWERED = "gcall-answered"

        /** How long an answer nobody came back to leaves its way in; the chat's strip joins after it. */
        const val ANSWERED_KEPT_MS = 5 * 60_000L
    }
}
