package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The foreground service that hosts a call (`docs/protocols/calls.md`, "On the device"). It starts as `phoneCall` for a ring
 * and is started again at Answer, Accept or an outgoing call, from `CallActivity` in the
 * foreground, so that its `microphone` type is granted while-in-use. Both calls reach
 * [onStartCommand], which reads the state and sets the type: the state decides, the intent only
 * wakes the service. It holds no keys and builds no database; it reads [CallRuntime] through a
 * [dagger.Lazy] and everything else it needs is the ring and its notification builder.
 */
@AndroidEntryPoint
class CallService : Service() {

    @Inject
    lateinit var runtime: dagger.Lazy<CallRuntime>

    @Inject
    lateinit var notifications: CallNotifications

    @Inject
    lateinit var ringer: CallRinger

    @Inject
    lateinit var groupRings: dagger.Lazy<GroupCallRingNotifier>

    @Inject
    lateinit var telecom: TelecomCallAdapter

    @Inject
    lateinit var engagement: CallEngagement

    @Inject
    lateinit var surface: CallSurface

    private var scope: CoroutineScope? = null
    private var proximity: PowerManager.WakeLock? = null

    /** The id the service's notification was last posted under; a new kind of notification takes a new id, and the old one is cancelled. */
    private var shownId: Int? = null

    /** The platform refused a foreground start and the surface holds the ring: Telecom is left to the call that goes on. */
    private var ringHandedToSurface = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = runtime.get().state.value
        if (!hosting(state)) {
            // Started with nothing to host: still owed a foreground notification, which rings nobody
            enterForeground(state)
            // Not over a start that is already on its way, which looks at the state itself
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!enterForeground(state)) return START_NOT_STICKY
        if (scope == null) {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { observe(it) }
        }
        return START_NOT_STICKY
    }

    /**
     * A window swiped away ends no ring and no call. A process killed by that swipe leaves it to the next one: the system then
     * makes a new service under the old one's notification and calls this in place of [onStartCommand].
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!hosting(runtime.get().state.value)) leave()
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        holdProximity(false)
        ringer.stopHosted(CallRinger.Screen.DIRECT)
        if (!ringHandedToSurface) telecom.end()
        super.onDestroy()
    }

    private fun observe(scope: CoroutineScope) {
        scope.launch {
            combine(runtime.get().state, runtime.get().controls) { state, controls -> Triple(state.phase, state.call?.cameraEnabled, controls.route) }
                .distinctUntilChanged()
                .collect { updateProximity() }
        }
        scope.launch {
            // A group call and its ring end without a change of the 1:1 state: the service follows them too
            merge(engagement.isCallEngaged, groupRings.get().hosted).collect { if (!hosting(runtime.get().state.value)) leave() }
        }
        scope.launch {
            runtime.get().state.map { it.signature() }.distinctUntilChanged().collect {
                val state = runtime.get().state.value
                if (!hosting(state)) {
                    leave()
                } else if (enterForeground(state)) {
                    telecom.follow(state)
                }
            }
        }
    }

    private fun leave() {
        ringer.stopHosted(CallRinger.Screen.DIRECT)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // The screen goes dark against the ear while the audio is on the earpiece and no video shows (`docs/protocols/calls.md`, "On the device")
    private fun updateProximity() {
        val runtime = runtime.get()
        val state = runtime.state.value
        val earpiece = runtime.controls.value.route == CallRoute.EARPIECE
        holdProximity(state.phase.isEngaged && earpiece && state.call?.cameraEnabled != true && state.call?.remoteMedia != CallMedia.VIDEO)
    }

    private fun holdProximity(on: Boolean) {
        val power = getSystemService(PowerManager::class.java)
        if (!on) {
            proximity?.takeIf { it.isHeld }?.release()
            return
        }
        if (!power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
        val lock = proximity ?: power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "nyx:call-proximity").also { proximity = it }
        if (!lock.isHeld) lock.acquire(PROXIMITY_MAX_MS)
    }

    private fun hosting(state: CallState): Boolean = hasCall(state) || engagement.groupEngaged || groupRings.get().hosted.value != null

    private fun hasCall(state: CallState): Boolean = state.phase != CallPhase.IDLE && state.phase != CallPhase.ENDED

    /** False when the platform refused every foreground start: the service has stopped itself, and a ring is the surface's. */
    private fun enterForeground(state: CallState): Boolean {
        // A sounding ring cannot be silenced in place, and an answered ring must not stay beside the ongoing call: each kind has its own id,
        // and the service switches to the new one before the old one is cancelled, as a stop and a new start would meet the background rules again
        val onScreen = ringer.screenOwnsRing()
        val loud = state.ringsHere && notifications.isLoud(state.ringsWithSound)
        val rungByApp = loud && ringer.ringsItself()
        val groupRing = if (hasCall(state) || engagement.groupEngaged) null else groupRings.get().hostedNotification()
        val id = when {
            groupRing != null -> CallNotifications.GROUP_RING_FOREGROUND_ID
            !state.ringsHere -> CallNotifications.FOREGROUND_ID
            onScreen -> CallNotifications.SCREEN_RING_FOREGROUND_ID
            loud -> CallNotifications.LOUD_RING_FOREGROUND_ID
            else -> CallNotifications.QUIET_RING_FOREGROUND_ID
        }
        // Android 15 and later mute a second post soon after a loud one, and stop the sound of the first with it; a service in the
        // foreground owes none for another start
        if (loud && id == shownId) {
            groupRings.get().hostStarted(besideCall = true, engaged = false)
            return true
        }
        val notification = when {
            groupRing != null -> groupRing
            state.ringsHere -> notifications.incoming(fullScreenAllowed(), aloud = state.ringsWithSound, onScreen = onScreen, rungByApp = rungByApp)
            else -> notifications.ongoing(group = !hasCall(state))
        }
        val microphone = (state.phase.isEngaged || engagement.groupEngaged) && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val phoneCall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL else 0
        val withMicrophone = if (microphone && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) phoneCall or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else phoneCall
        // The platform refused the microphone type (the app is not in a state that may hold it): the call goes on as `phoneCall` alone
        if (tryStartForeground(id, notification, withMicrophone) || (withMicrophone != phoneCall && tryStartForeground(id, notification, phoneCall))) {
            shownId?.takeIf { it != id }?.let(::cancelNotification)
            shownId = id
            if (rungByApp) ringer.host(CallRinger.Screen.DIRECT) else ringer.stopHosted(CallRinger.Screen.DIRECT)
            groupRings.get().hostStarted(besideCall = groupRing == null, engaged = state.phase.isEngaged || engagement.groupEngaged)
            return true
        }
        shownId?.let(::cancelNotification)
        shownId = null
        // No foreground at all: a ring still has to reach the user, as the notification alone, under the surface's own bookkeeping
        if (state.ringsHere) {
            surface.postRingWithoutService(state.ringsWithSound)
            ringHandedToSurface = true
        }
        groupRings.get().hostRefused()
        satisfyForegroundStart(notifications.ongoing(group = !hasCall(state)))
        stopSelf()
        return false
    }

    /** A service started with `startForegroundService` that stops without ever going foreground is a crash on some platforms. */
    private fun satisfyForegroundStart(notification: Notification) {
        try {
            startForeground(CallNotifications.FOREGROUND_ID, notification)
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Call service could not go foreground even briefly: ${e.javaClass.simpleName}")
        }
    }

    private fun cancelNotification(id: Int) {
        try {
            getSystemService(NotificationManager::class.java)?.cancel(id)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "Call notification not cancelled: ${e.javaClass.simpleName}")
        }
    }

    private fun tryStartForeground(id: Int, notification: Notification, type: Int): Boolean = try {
        ServiceCompat.startForeground(this, id, notification, type)
        true
    } catch (e: RuntimeException) {
        // Started outside the foreground, or a type the platform refuses: the type only
        Logger.w(TAG, "Call service refused a foreground start: ${e.javaClass.simpleName}")
        false
    }

    private fun fullScreenAllowed(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    private fun CallState.signature(): Triple<CallPhase, Boolean, Boolean> = Triple(phase, call?.direction == CallDirection.OUTGOING, pinRequested)

    companion object {
        private const val TAG = "CallService"
        private const val PROXIMITY_MAX_MS = 4L * 60 * 60 * 1000

        /** Starts or re-starts the service. False when the platform refuses a background start. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, CallService::class.java))
            true
        } catch (e: IllegalStateException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }
}
