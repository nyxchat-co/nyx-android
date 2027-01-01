package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.diag.DiagRingWait
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.RingTorWarmup
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.CallClock
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallEnvironment
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.call.CallManager
import com.nyx.nyxchat.domain.call.CallQuality
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.call.GenericRing
import com.nyx.nyxchat.domain.call.GenericRingPort
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * The one place the call state machine meets the rest of the app (`docs/protocols/calls.md`, "On the device"): it owns the
 * [CallManager], carries out its effects on the media engine, the signal sender, the TURN client
 * and the call log, and feeds what happens back as events.
 *
 * Nothing here runs before a call surface, a call frame or a ring wake asks for it, and its
 * database access sits behind [dagger.Lazy], so a ring wake without keys builds no database
 * (`docs/protocols/calls.md`, "On the device", decision 3).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class CallRuntime @Inject constructor(
    private val environment: CallEnvironment,
    private val clock: CallClock,
    seen: RoomCallSeenStore,
    private val engine: dagger.Lazy<CallMediaEngine>,
    private val sender: CallSignalSender,
    private val ice: IceServersClient,
    private val log: CallLogStore,
    private val peers: CallPeerResolver,
    private val surface: Provider<CallSurface>,
    private val engagement: CallEngagement,
    private val auth: dagger.Lazy<AuthenticationStateManager>,
    private val control: MediatorControlClient,
    private val routeStore: MediatorRouteStore,
    private val torWarmup: RingTorWarmup,
    private val navia: NaviaManager,
    mailboxes: dagger.Lazy<MailboxLinks>,
    private val system: dagger.Lazy<CallSystem>,
    private val videoPictures: dagger.Lazy<com.nyx.nyxchat.domain.call.CallVideo>,
    private val deviceSignals: CallDeviceSignals,
    private val announcer: dagger.Lazy<GroupCallAnnouncer>,
    private val handled: dagger.Lazy<CallHandledSync>,
    @ApplicationScope private val scope: CoroutineScope,
) : GenericRingPort,
    CallController {
    private val manager = CallManager(clock, environment, seen, scope)

    override val state = manager.state

    override val video: com.nyx.nyxchat.domain.call.CallVideo get() = videoPictures.get()

    override val available: StateFlow<Boolean> = control.connection
        .map { it?.lists(MediatorFeature.CALL) == true && it.lists(MediatorFeature.ICE_SERVERS) }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private val mutableControls = MutableStateFlow(CallControls())
    override val controls: StateFlow<CallControls> = mutableControls.asStateFlow()

    @Volatile
    private var onHold = false

    private val linkHolds = MailboxCallHolds(mailboxes)

    /** The ring follows the state and the screen one at a time, so a ring that ended is never raised again from a stale read. */
    private val ringLock = Mutex()

    /** When each call was first written to the log, for the length `call.end` records. */
    private val callStarts = ConcurrentHashMap<CallId, Long>()

    private val sendLanes = CallSendLanes(scope, { effect, mayBeOut -> sender.send(effect.peer, effect.signal, mayBeOut) }, ::reportSignal)

    init {
        scope.launch { manager.effects.collect(::carryOut) }
        scope.launch {
            system.get().audio.collect { mutableControls.update { controls -> controls.copy(routes = it.routes, route = it.current) } }
        }
        scope.launch {
            // The system's own mute (a headset button, the car) moves the microphone as the in-app button does
            system.get().systemMuted.drop(1).collect { setMuted(it) }
        }
        deviceSignals.start(scope) { handle(it) }
        scope.launch {
            // The ringing call is part of the key, so a ring of another call is raised as a new one
            manager.state.map { listOf(it.phase, it.ringsHere, it.ringsWithSound, it.call?.callId?.takeIf { _ -> it.ringsHere }) }.distinctUntilChanged().collect {
                ringLock.withLock { surface.get().follow(manager.state.value) }
            }
        }
        scope.launch {
            // Idle or with an offer, the call that rang was read, and what waited beside it is read over the same connection
            manager.state.map { (it.ringsHere && it.call == null) to (it.phase == CallPhase.IDLE || it.call != null) }.distinctUntilChangedBy { it.first }.collectLatest { (rings, read) ->
                engagement.genericRing = rings
                if (rings) {
                    surface.get().pushRingStarted()
                } else {
                    // The missed call of the ring goes out on a way of its own, and the foreground holds after a call screen closes
                    delay(PUSH_RING_SETTLED_MS)
                    surface.get().pushRingOver(opened = read || (environment.inForeground() && control.connection.value?.session != null))
                }
            }
        }
        scope.launch {
            manager.state.map { it.wantsRoute }.distinctUntilChanged().collect { if (it) torWarmup.start() else torWarmup.end() }
        }
        scope.launch {
            var fetching = false
            manager.state.collect {
                // A group call that takes the ring leaves nothing on, an offer is the call, and a ring that found neither has ended
                if (fetching && (it.phase == CallPhase.IDLE || it.call != null)) reportWait(DiagRingWait.READ)
                fetching = it.phase == CallPhase.FETCHING
            }
        }
        scope.launch {
            manager.state.map { it.phase }.distinctUntilChanged().collect {
                if (it == CallPhase.IDLE || it == CallPhase.ENDED) {
                    mutableControls.value = CallControls()
                    clearHold()
                    // The next call starts unmuted, as the controls now show; the link of the call that ended is left to its close
                    if (it == CallPhase.ENDED) engine.get().resetMicrophone()
                }
            }
        }
        scope.launch {
            // So does a second caller's, which takes the place of the first call with no end shown in between
            var before = manager.state.value
            manager.state.collect {
                if (it.replaces(before)) {
                    mutableControls.update { controls -> controls.copy(muted = false) }
                    clearHold()
                    engine.get().resetMicrophone()
                }
                before = it
            }
        }
        scope.launch {
            // A call on a mailbox chat holds that chat's link from its start to the end of the last signal and TURN release going out
            manager.state.map { it.linkHolds.dids }.distinctUntilChanged().collect(linkHolds::follow)
        }
        scope.launch {
            // The session close waits for the end of an engaged call and for its `end`, TURN releases and log row to go out
            manager.state.map { it.holdsSession }.distinctUntilChanged().collect(engagement::set)
        }
        scope.launch {
            manager.state.map { it.isEngaged }.distinctUntilChanged()
                .flatMapLatest { engaged -> if (engaged) engine.get().quality else flowOf(CallQuality.GOOD) }
                .collect { mutableControls.update { controls -> controls.copy(quality = it) } }
        }
        scope.launch {
            control.connection.map { it?.session != null }.distinctUntilChanged().collect {
                if (it && handle(CallEvent.Authenticated) && manager.state.value.phase == CallPhase.FETCHING) reportWait(DiagRingWait.CONNECTED)
            }
        }
        scope.launch { auth.get().isLocked.collect { if (it) handle(CallEvent.AppLocked) } }
        scope.launch {
            auth.get().isAuthenticated.collect {
                if (it) {
                    handle(CallEvent.SessionOpened)
                    // Keys are open: a call the process died in is over, and old rows go (docs/protocols/calls.md, "On the device")
                    try {
                        val interrupted = log.failInterrupted()
                        log.prune()
                        scope.launch { interrupted.forEach { endInterrupted(it) } }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w(TAG, "Interrupted calls not closed (${e.javaClass.simpleName})")
                    }
                } else {
                    handle(CallEvent.SessionClosed)
                }
            }
        }
    }

    override suspend fun handle(event: CallEvent): Boolean = manager.handle(event)

    override suspend fun claim(ringId: Long): GenericRingPort.Ring? = manager.claim(ringId)

    override suspend fun besideStart(): GenericRingPort.Ring? = manager.besideStart()

    override suspend fun look(ring: GenericRingPort.Ring): GenericRing = manager.look(ring)

    override suspend fun peerAvatar(conversationId: String): AvatarRef? = peers.conversation(conversationId)?.let { ConversationMapper.toDomainModel(it, local = peers.local(conversationId)).avatarRef }

    override suspend fun peerName(conversationId: String): String? = peers.conversation(conversationId)?.let { ConversationMapper.toDomainModel(it, local = peers.local(conversationId)).displayName }

    override fun setMuted(muted: Boolean) {
        mutableControls.update { controls -> controls.copy(muted = muted) }
        applyMicrophone()
    }

    /** Telecom put the call on hold or took it off: nothing is sent while it is held (`docs/protocols/calls.md`, "On the device"). */
    fun setHeld(held: Boolean) {
        onHold = held
        applyMicrophone()
        videoPictures.get().setOnHold(held)
    }

    private fun clearHold() {
        if (!onHold) return
        onHold = false
        videoPictures.get().setOnHold(false)
    }

    private fun applyMicrophone() = engine.get().setMicrophoneEnabled(!mutableControls.value.muted && !onHold)

    /** The best-effort `end{failed}` for a call the process died in; the peer's own timers end it otherwise. */
    private suspend fun endInterrupted(row: CallEntity) {
        val callId = CallId.parse(row.callId) ?: return
        val current = manager.state.value
        if (callId == current.call?.callId || callId == current.waiting?.callId) return
        val peer = peers.outbound(row.conversationId) ?: return
        sender.send(peer, CallSignal.End(callId, INTERRUPTED_END_SEQ, CallEndReason.FAILED))
    }

    override fun onScreenVisible(visible: Boolean) {
        scope.launch {
            ringLock.withLock {
                surface.get().setScreenVisible(visible)
                val call = manager.state.value
                if (call.ringsHere) surface.get().raiseRing(call.ringsWithSound)
            }
        }
    }

    override fun clearMissedCall() = surface.get().clearMissedCall()

    override fun setRoute(route: CallRoute) {
        system.get().requestRoute(route)
    }

    /** The call the user starts from a chat; false when the chat cannot call. */
    override suspend fun start(conversationId: String, media: CallMedia, warned: Boolean): Boolean {
        val peer = peers.outbound(conversationId) ?: return false
        val started = manager.handle(CallEvent.StartCall(peer, media, warned))
        if (!started) Logger.w(TAG, "Outgoing call refused by the call manager")
        return started
    }

    override suspend fun needsWarning(conversationId: String): Boolean = peers.outbound(conversationId)?.mailbox == true || routeStore.isTor

    /** A signal off the call lane, already past Navia's `authenticated` check and the calls protocol peer checks. */
    suspend fun onSignal(peer: CallPeer, signal: CallSignal, ageMs: Long, ringId: Long? = null): Boolean = manager.handle(CallEvent.SignalReceived(peer, signal, ageMs, ringId))

    /** One device of the callee took or refused [callId]: every other device of it that still rings is told it was taken elsewhere (protocol 10.4). */
    fun releaseOtherDevices(peer: CallPeer, callId: CallId) {
        scope.launch { sender.send(peer, CallSignal.End(callId, ELSEWHERE_END_SEQ, CallEndReason.ELSEWHERE)) }
    }

    private suspend fun carryOut(effect: CallEffect) {
        if (engine.get().accept(effect)) return
        when (effect) {
            is CallEffect.SendSignal -> sendLanes.submit(effect)
            is CallEffect.CheckPack -> scope.launch { handle(CallEvent.PackChecked(effect.token, sender.canPack(effect.peer))) }
            is CallEffect.RequestIceServers -> scope.launch {
                when (val result = ice.request(effect.wireDid)) {
                    is GrantResult.Granted -> handle(CallEvent.IceServersGranted(effect.token, result.grant))
                    is GrantResult.Refused -> handle(CallEvent.IceServersRefused(effect.token, result.failure))
                }
            }
            is CallEffect.ReleaseIceServers -> scope.launch {
                try {
                    ice.release(effect.username, effect.wireDid)
                } finally {
                    handle(CallEvent.EffectFinished())
                }
            }
            // A row that could not be written goes back to the manager, which keeps it for the next flush
            is CallEffect.LogCall -> {
                val now = clock.elapsedRealtimeMs()
                val started = callStarts.getOrPut(effect.entry.callId) { now }
                if (effect.entry.outcome != CallOutcome.IN_PROGRESS) {
                    callStarts.remove(effect.entry.callId)
                    DiagLog.event(DiagCode.CALL_END, DiagKey.REASON to effect.entry.outcome.ordinal, DiagKey.DUR to DiagLog.bucket((now - started) / MS_PER_S))
                }
                handle(CallEvent.EffectFinished(failedLog = effect.entry.takeUnless { navia.isInitialized() && guarded { log.write(effect.entry) } }))
            }
            is CallEffect.DropCallLog -> {
                if (navia.isInitialized()) guarded { log.drop(effect.callId) }
                handle(CallEvent.EffectFinished())
            }
            // One collector posts and withdraws, so a withdrawal never passes the post it is for
            is CallEffect.NotifyMissedCall -> surface.get().postMissedCall(effect.callId)
            is CallEffect.WithdrawMissedCall -> surface.get().withdrawMissedCall(effect.callId)
            is CallEffect.TellDeclined -> {
                // The session is held for the word and the device is free: taken ahead of the log write that ends the call
                engagement.wordLeaving()
                val telling = scope.launch { handled.get().declined(effect.peer, effect.callId, effect.ageMs) }
                scope.launch {
                    try {
                        withTimeoutOrNull(CallConstants.WORD_HOLD_MAX_MS) { telling.join() }
                    } finally {
                        engagement.wordGone()
                    }
                }
            }
            CallEffect.ClearMissedCall -> surface.get().takeBackMissedCall()
            CallEffect.MissGroupRings -> announcer.get().missRinging()
            CallEffect.FetchCallLane -> {
                surface.get().fetchCallLane()
                engine.get().preload()
            }
            CallEffect.RaiseFullScreenRing -> surface.get().raiseNewRing(manager.state.value.ringsWithSound)
            else -> Unit
        }
    }

    private fun reportWait(outcome: Int) = DiagLog.event(DiagCode.CALL_SETUP, DiagKey.OUTCOME to outcome, DiagKey.ICE to 0)

    private suspend fun reportSignal(effect: CallEffect.SendSignal, outcome: RelayOutcome) {
        handle(
            when (outcome) {
                RelayOutcome.Acked -> CallEvent.RelayAcked(effect.signal.callId, effect.signal.seq)
                is RelayOutcome.Failed -> CallEvent.RelayFailed(effect.signal.callId, effect.signal.seq, outcome.failure, outcome.mayHaveBeenQueued)
            },
        )
        handle(CallEvent.EffectFinished())
    }

    /** True when [block] ran to the end; a failure is logged by its type and reported, so the caller can keep what it was writing. */
    private suspend fun guarded(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Call log not written (${e.javaClass.simpleName})")
        false
    }

    private companion object {
        const val TAG = "CallRuntime"
        const val MS_PER_S = 1_000L

        /** How long the process still counts as in the foreground after a call screen closes. */
        const val FOREGROUND_HOLD_MS = 700L
        const val PUSH_RING_SETTLED_MS = FOREGROUND_HOLD_MS + 300L

        /** A `seq` no live call of the dead process can have used, so the peer's redelivery window does not drop the `end`. */
        const val INTERRUPTED_END_SEQ = 1_000_000L

        /** Likewise for the `end{elsewhere}`: the callee's other devices saw this call's offer and ice only, never a seq this high. */
        const val ELSEWHERE_END_SEQ = 1_000_001L
    }
}
