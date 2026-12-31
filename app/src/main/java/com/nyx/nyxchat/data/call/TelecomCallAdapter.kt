package com.nyx.nyxchat.data.call

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.telecom.DisconnectCause
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The Telecom side of a call (`docs/protocols/calls.md`, "On the device"), self-managed over core-telecom 1.0.1. The display
 * name is always "Nyx" and the address a constant opaque URI, so no lock screen, car, watch or
 * Bluetooth head unit sees a contact. The app registers no `CALL_BACK` filter, so no system call
 * log is written.
 *
 * Audio routes only through [endpoints], [current] and [requestRoute]; the app never calls
 * `AudioManager.setCommunicationDevice` or `startBluetoothSco`. A Telecom failure never ends the
 * call: the app logs the type and goes on without a system call.
 *
 * The call is registered as one that cannot be held: Telecom ends it for a cellular call the person answers, as the iPhone does.
 * Telecom never tells the person of a held call, and one the other side of the cellular call hung up on stays held.
 *
 * core-telecom 1.0.1 has no way to refuse a system answer (`onAnswer` returns nothing); an answer
 * from a car or a headset while no PIN has been entered is handed to the state machine, which
 * declines to take it, and the ring screen is raised again so the user reaches the PIN.
 */
@Singleton
class TelecomCallAdapter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val runtime: dagger.Lazy<CallRuntime>,
    private val surface: dagger.Lazy<CallSurface>,
) : CallSystem {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    @Volatile
    private var control: CallControlScope? = null
    private var registered = false
    private var followedCallId: String? = null

    /** The user took the incoming call; the system call is answered as soon as Telecom has published its control. */
    private var answerWanted = false
    private var answered = false

    private val mutableEndpoints = MutableStateFlow<List<CallEndpointCompat>>(emptyList())
    private val mutableCurrent = MutableStateFlow<CallEndpointCompat?>(null)
    private val mutableMuted = MutableStateFlow(false)

    /**
     * The loudspeaker endpoint while the audio manager holds a group call there because Telecom kept it on the earpiece (ColorOS
     * ignores both the preferred starting endpoint and the endpoint request); the call shows it as its route meanwhile.
     */
    private val forcedSpeaker = MutableStateFlow<CallEndpointCompat?>(null)

    val endpoints: StateFlow<List<CallEndpointCompat>> = mutableEndpoints.asStateFlow()
    val current: StateFlow<CallEndpointCompat?> = mutableCurrent.asStateFlow()
    override val systemMuted: StateFlow<Boolean> = mutableMuted.asStateFlow()

    override val audio: Flow<CallAudio> = combine(endpoints, current, forcedSpeaker) { all, now, forced ->
        CallAudio(all.mapNotNull { routeOf(it.type) }.toSet(), routeOf((forced ?: now)?.type))
    }

    /** Registers the call with Telecom once, and ends it when the call is over. */
    fun follow(state: CallState) {
        if (state.phase == CallPhase.IDLE || state.phase == CallPhase.ENDED) {
            // A group call is followed by its own state, not by this one
            if (groupHooks == null) end()
            return
        }
        val call = state.call
        if (call == null) {
            // A push-woken ring with no offer yet is an incoming call named "Nyx" all the same
            if (followedCallId == null) {
                answerWanted = false
                answered = false
                followedCallId = PENDING_RING
                begin(incoming = true, video = false)
            }
            return
        }
        // The offer that the pending ring was waiting for: the same system call goes on
        if (followedCallId == PENDING_RING) followedCallId = call.callId.value
        if (followedCallId == call.callId.value) {
            // The user took an incoming call: the system call becomes active
            if (call.direction == CallDirection.INCOMING && state.phase.isEngaged && !answerWanted) {
                answerWanted = true
                answerWhenReady(if (call.localMedia == CallMedia.VIDEO) CallAttributesCompat.CALL_TYPE_VIDEO_CALL else CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
            }
            return
        }
        // The call this one takes the place of leaves Telecom first: beside a call that cannot be held no other becomes active
        if (followedCallId != null) end()
        answerWanted = false
        answered = false
        followedCallId = call.callId.value
        begin(incoming = call.direction == CallDirection.INCOMING, video = call.requestedMedia == CallMedia.VIDEO)
    }

    private var answerType = CallAttributesCompat.CALL_TYPE_AUDIO_CALL

    /** Answers the system call now, or the moment [begin] publishes its control scope: the answer is never lost to the race. */
    private fun answerWhenReady(type: Int) {
        answerType = type
        sendAnswerIfReady()
    }

    private fun sendAnswerIfReady() {
        val held = control ?: return
        if (!answerWanted || answered) return
        answered = true
        val type = answerType
        scope.launch { runCatching { held.answer(type) } }
    }

    private var groupHooks: GroupCallHooks? = null

    /** Registers a group call with Telecom once, as an outgoing call of the same generic name; ended by [endGroup]. */
    override fun followGroup(callId: String?, video: Boolean, hooks: GroupCallHooks) {
        if (callId == null || followedCallId == GROUP_PREFIX + callId) return
        end()
        groupHooks = hooks
        followedCallId = GROUP_PREFIX + callId
        begin(incoming = false, video = video)
    }

    override fun endGroup() {
        if (followedCallId?.startsWith(GROUP_PREFIX) == true) end()
    }

    fun end() {
        val held = control
        val adding = job
        followedCallId = null
        groupHooks = null
        answerWanted = false
        answered = false
        job = null
        control = null
        // The call is disconnected before the scope that added it goes: a cancelled scope cannot disconnect it, and Telecom would keep it active
        scope.launch {
            try {
                held?.disconnect(DisconnectCause(DisconnectCause.LOCAL))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Already gone
            } finally {
                adding?.cancel()
            }
        }
        mutableEndpoints.value = emptyList()
        mutableCurrent.value = null
        releaseSpeaker()
        mutableMuted.value = false
    }

    override fun requestRoute(route: CallRoute) {
        val held = control ?: return
        if (forcedSpeaker.value != null) {
            if (route == CallRoute.SPEAKER) return
            releaseSpeaker()
        }
        val endpoint = mutableEndpoints.value.firstOrNull { routeOf(it.type) == route } ?: return
        scope.launch { runCatching { held.requestEndpointChange(endpoint) } }
    }

    private fun begin(incoming: Boolean, video: Boolean) {
        job?.cancel()
        control = null
        val hooks = groupHooks
        val addedAt = SystemClock.elapsedRealtime()
        job = scope.launch {
            try {
                val manager = CallsManager(context)
                if (!registered) {
                    manager.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE or CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING)
                    registered = true
                }
                // A group call starts on the loudspeaker unless a headset is connected; the person's pick follows from there
                val starting = if (hooks != null) withTimeoutOrNull(STARTING_ENDPOINTS_MS) { manager.getAvailableStartingCallEndpoints().first() } else null
                val start = starting?.let { endpoints -> groupStartRoute(endpoints.mapNotNull { routeOf(it.type) }) }
                val attributes = CallAttributesCompat(
                    GENERIC_NAME,
                    Uri.parse(GENERIC_ADDRESS),
                    if (incoming) CallAttributesCompat.DIRECTION_INCOMING else CallAttributesCompat.DIRECTION_OUTGOING,
                    if (video) CallAttributesCompat.CALL_TYPE_VIDEO_CALL else CallAttributesCompat.CALL_TYPE_AUDIO_CALL,
                    callCapabilities = 0,
                    preferredStartingCallEndpoint = starting?.firstOrNull { start != null && routeOf(it.type) == start },
                )
                manager.addCall(
                    attributes,
                    { _ -> if (hooks == null && !runtime.get().handle(CallEvent.SystemAnswer)) surface.get().raiseRing(runtime.get().state.value.ringsWithSound) },
                    { cause ->
                        Logger.w(TAG, "Telecom ended the call, cause ${cause.code}")
                        // The person's own refusal, on a car or a headset, declines; any other end of a ring files it as missed. The caller is told nothing
                        if (hooks != null) hooks.hangUp() else runtime.get().handle(if (cause.code == DisconnectCause.REJECTED && personCouldRefuse(addedAt)) CallEvent.HangUp else CallEvent.SystemEnded)
                    },
                    // Not expected of a call registered without hold; one held all the same sends nothing until it is active again
                    { if (hooks != null) hooks.held(false) else runtime.get().setHeld(false) },
                    { if (hooks != null) hooks.held(true) else runtime.get().setHeld(true) },
                ) {
                    control = this
                    sendAnswerIfReady()
                    launch {
                        currentCallEndpoint.collect {
                            mutableCurrent.value = it
                            // A headset that comes takes the call from a loudspeaker the audio manager holds
                            if (routeOf(it.type) == CallRoute.BLUETOOTH || routeOf(it.type) == CallRoute.WIRED) releaseSpeaker()
                        }
                    }
                    launch { availableEndpoints.collect { mutableEndpoints.value = it } }
                    launch { isMuted.collect { mutableMuted.value = it } }
                    if (!incoming) {
                        launch {
                            setActive()
                            if (start == CallRoute.SPEAKER) settleOnSpeaker(this@addCall)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: the call goes on without a system call
                Logger.w(TAG, "Telecom call not added: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Whether a refusal of the call added at [addedAt] is read as the person's: not in the first moments of it, and not while the
     * audio mode is a phone call's or another app's. The ringing mode counts as quiet, as this app's own ring sets it.
     */
    private fun personCouldRefuse(addedAt: Long): Boolean {
        if (SystemClock.elapsedRealtime() - addedAt < PERSON_REFUSES_AFTER_MS) return false
        val mode = context.getSystemService(AudioManager::class.java)?.mode ?: return false
        return mode == AudioManager.MODE_NORMAL || mode == AudioManager.MODE_RINGTONE
    }

    /**
     * Keeps a group call that should start on the loudspeaker there, as Signal does: the endpoint is requested, and once more if
     * Telecom leaves the call on the earpiece. Where Telecom keeps it there all the same (ColorOS), the audio manager moves it.
     */
    private suspend fun settleOnSpeaker(call: CallControlScope) {
        val onSpeaker = { routeOf(mutableCurrent.value?.type) == CallRoute.SPEAKER }
        withTimeoutOrNull(START_SETTLE_MS) { mutableEndpoints.first { it.isNotEmpty() } }
        repeat(SPEAKER_REQUESTS) {
            if (onSpeaker()) return
            val speaker = mutableEndpoints.value.firstOrNull { routeOf(it.type) == CallRoute.SPEAKER } ?: return
            call.requestEndpointChange(speaker)
            withTimeoutOrNull(START_SETTLE_MS) { mutableCurrent.first { routeOf(it?.type) == CallRoute.SPEAKER } }
        }
        if (!onSpeaker() && control === call) forceSpeaker()
    }

    private fun forceSpeaker() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val speaker = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return
        if (audio.setCommunicationDevice(speaker)) {
            Logger.w(TAG, "Telecom kept the group call on the earpiece; the audio manager moved it to the loudspeaker")
            forcedSpeaker.value = mutableEndpoints.value.firstOrNull { routeOf(it.type) == CallRoute.SPEAKER }
        }
    }

    private fun releaseSpeaker() {
        if (forcedSpeaker.value == null) return
        forcedSpeaker.value = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getSystemService(AudioManager::class.java)?.clearCommunicationDevice()
    }

    private companion object {
        const val TAG = "TelecomCall"
        const val GENERIC_NAME = "Nyx"
        const val GENERIC_ADDRESS = "nyx:call"

        /** [followedCallId] while a push-woken ring has no offer, and so no call id, yet. */
        const val PENDING_RING = "pending-ring"

        const val GROUP_PREFIX = "group:"

        /** A refusal sooner than this after the call was added is not read as the person's. */
        const val PERSON_REFUSES_AFTER_MS = 2_000L

        /** How long a group call waits for the routes it could start on before it starts on the default one. */
        const val STARTING_ENDPOINTS_MS = 1_500L

        /** How long a group call waits for Telecom to move it to the loudspeaker after each request. */
        const val START_SETTLE_MS = 1_500L

        const val SPEAKER_REQUESTS = 2
    }
}

/** The route a group call starts on, as Signal starts its group calls: the loudspeaker, unless a headset is connected. */
internal fun groupStartRoute(available: Collection<CallRoute>): CallRoute? = CallRoute.SPEAKER.takeIf { it in available && CallRoute.BLUETOOTH !in available && CallRoute.WIRED !in available }

internal fun routeOf(type: Int?): CallRoute? = when (type) {
    CallEndpointCompat.TYPE_EARPIECE -> CallRoute.EARPIECE
    CallEndpointCompat.TYPE_SPEAKER -> CallRoute.SPEAKER
    CallEndpointCompat.TYPE_BLUETOOTH -> CallRoute.BLUETOOTH
    CallEndpointCompat.TYPE_WIRED_HEADSET -> CallRoute.WIRED
    else -> null
}
