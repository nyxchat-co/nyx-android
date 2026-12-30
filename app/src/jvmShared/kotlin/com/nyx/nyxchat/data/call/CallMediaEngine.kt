package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.di.CallMediaDispatcher
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallEffectHandler
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallEventSink
import com.nyx.nyxchat.domain.call.CallQuality
import com.nyx.nyxchat.domain.call.SdpUfrag
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import com.nyx.nyxchat.domain.call.model.RenegotiationReason
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The media engine of `docs/protocols/calls.md`, "Media": it carries out the media [CallEffect]s of
 * `CallManager` on a [PeerLink] and reports back through [CallEventSink].
 *
 * Every media rule of the protocol is applied here, in JVM-tested code, and none in the libwebrtc adapter:
 * - the TURN URL filter on every grant ([RelayPeerConfig.from]); a grant with no TURN URL left,
 *   or a configuration libwebrtc refuses, is `MediaFailed`;
 * - the receiver's candidate filter on every remote description and candidate, before the link
 *   sees it ([SdpRelayFilter], [RelayCandidates]);
 * - half-trickle ([HalfTrickleGate]): a description goes out at native gathering complete or
 *   1 500 ms after `setLocalDescription`, through the sender's filter and [OutboundSdpCheck]; a
 *   description that breaks a rule never leaves the device and is `MediaFailed`;
 * - the sender's filter on every trickled candidate, then the 250 ms / 16 batches ([IceBatcher]).
 *   Under `GATHER_CONTINUALLY` more candidates can follow at any time, so no batch claims
 *   `complete`;
 * - the relay-only `getStats` guard ([RelayStatsGuard]) on `VerifyRelayOnly` and on every
 *   selected-pair change while connected, with one more look 2 s after an unmatched remote `prflx`.
 *
 * Finding a non-relay candidate of our own is a bug in the configuration: it is dropped, counted
 * in [strippedLocalNonRelay] and logged as a fixed error.
 *
 * It runs as one actor: effects, link callbacks and timer ticks go onto one unlimited queue and
 * are handled one at a time, in arrival order, on a serial dispatcher. The half-trickle wait and
 * the batch window are timers, so a `CloseMedia` or an `AddRemoteCandidates` queued behind a
 * `CreateAnswer` waits only for the link calls before it. A link call that has not completed
 * after [LINK_CALL_TIMEOUT_MS] fails the call, so a stuck native call cannot hold the queue.
 *
 * One call holds media at a time: a description effect for a new call closes the link of the
 * one before it (the glare order `CloseMedia(A)`, `CreateAnswer(B)` leaves one link open).
 * Effects for a call the engine does not hold are ignored. Nothing native is created before the
 * first `CreateOffer` or `CreateAnswer`.
 *
 * Logs are fixed strings: no description, candidate, address, TURN username or call id reaches
 * one.
 */
@Singleton
class CallMediaEngine @Inject constructor(
    private val links: PeerLinkFactory,
    private val sink: dagger.Lazy<CallEventSink>,
    @CallMediaDispatcher dispatcher: CoroutineDispatcher,
) : CallEffectHandler {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineName("CallMediaEngine"))
    private val commands = Channel<Command>(Channel.UNLIMITED)

    /** Screen switches run one at a time off the actor: a start waits on the system's dialog, and mute or hang-up must not wait behind it. */
    private val shares = Channel<ShareRequest>(Channel.UNLIMITED)

    /** Whether the last screen effect asked for a share; a start that returns after a stop takes itself down. */
    @Volatile
    private var screenWanted = false

    /** The call holding media, or null. Read and written only on the actor. */
    private var session: Session? = null

    /** The user's microphone switch; the link's track follows it once the call connects. Read and written only on the actor. */
    private var microphoneWanted = true

    /** The call ended while its link was still held: the next call starts unmuted once that link is closed. Read and written only on the actor. */
    private var microphoneResetPending = false
    private var lastLinkId = 0L

    private val mutableQuality = MutableStateFlow(CallQuality.GOOD)

    /** How the connected call is doing, from `getStats` every few seconds; GOOD when no call holds media. */
    val quality: StateFlow<CallQuality> = mutableQuality.asStateFlow()

    /** Our own non-relay candidates the sender's filter dropped: zero unless the configuration is wrong. */
    @Volatile
    var strippedLocalNonRelay: Int = 0
        private set

    init {
        scope.launch {
            for (command in commands) run(command)
        }
        scope.launch {
            for (request in shares) share(request)
        }
    }

    override fun accept(effect: CallEffect): Boolean {
        val media = when (effect) {
            is CallEffect.CreateOffer, is CallEffect.CreateAnswer, is CallEffect.ApplyAnswer,
            is CallEffect.AddRemoteCandidates, is CallEffect.CreateRenegotiation,
            is CallEffect.AnswerRenegotiation, is CallEffect.UpdateIceServers,
            is CallEffect.SetCameraEnabled, is CallEffect.SetScreenShare, is CallEffect.VerifyRelayOnly, is CallEffect.CloseMedia, CallEffect.ReleaseMedia,
            -> true
            else -> false
        }
        if (media && effect is CallEffect.SetScreenShare) screenWanted = effect.sourceId != null
        return media && commands.trySend(Command.Effect(effect)).isSuccess
    }

    /** Loads the media library ahead of a call, 1:1 or group, that is being fetched. It opens no device. */
    fun preload() {
        scope.launch { links.preload() }
    }

    /** Mutes or unmutes the microphone of the call that holds media. */
    fun setMicrophoneEnabled(enabled: Boolean) {
        commands.trySend(Command.Microphone(enabled))
    }

    /**
     * The call is over and the next one starts unmuted. Only the wish changes, never a link: a link still held keeps its microphone
     * until it closes, so this can never unmute a call on its way down.
     */
    fun resetMicrophone() {
        commands.trySend(Command.ResetMicrophone)
    }

    /** Stops the actor; for tests. The process-wide engine lives as long as the process. */
    fun shutdown() {
        commands.close()
        shares.close()
        scope.cancel()
    }

    private suspend fun run(command: Command) {
        try {
            when (command) {
                is Command.Effect -> execute(command.effect)
                is Command.Candidate -> live(command.linkId)?.let { localCandidate(it, command.candidate) }
                is Command.GatheringComplete -> live(command.linkId)?.let(::gatheringComplete)
                is Command.Connection -> live(command.linkId)?.let { connection(it, command.state) }
                is Command.SelectedPairChanged -> live(command.linkId)?.let { selectedPairChanged(it) }
                is Command.GateOpened -> live(command.linkId)?.let { session -> guarded(session) { gateOpened(session, command.op) } }
                is Command.Batch -> live(command.linkId)?.let { report(CallEvent.LocalCandidates(it.callId, command.ufrag, command.candidates, complete = false)) }
                is Command.Recheck -> live(command.linkId)?.let { recheck(it) }
                is Command.Quality -> live(command.linkId)?.let { session -> guarded(session) { mutableQuality.value = session.estimator.update(linkCall { session.link.stats() }) } }
                is Command.ScreenShareEnded -> live(command.linkId)?.let {
                    screenWanted = false
                    shares.trySend(ShareRequest(it, null))
                }
                Command.ResetMicrophone -> if (session == null) microphoneWanted = true else microphoneResetPending = true
                is Command.Microphone -> {
                    microphoneResetPending = false
                    microphoneWanted = command.enabled
                    // A mute applies at once; an unmute waits for the call to connect
                    session?.takeIf { !it.failed && (it.connected || !command.enabled) }?.link?.setMicrophoneEnabled(command.enabled)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "A media command failed: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun execute(effect: CallEffect) {
        when (effect) {
            is CallEffect.CreateOffer -> createOffer(effect)
            is CallEffect.CreateAnswer -> createAnswer(effect)
            is CallEffect.ApplyAnswer -> held(effect.callId)?.let { applyAnswer(it, effect.sdp) }
            is CallEffect.AddRemoteCandidates -> held(effect.callId)?.let { addRemoteCandidates(it, effect.candidates) }
            is CallEffect.CreateRenegotiation -> held(effect.callId)?.let { createRenegotiation(it, effect) }
            is CallEffect.AnswerRenegotiation -> held(effect.callId)?.let { answerRenegotiation(it, effect) }
            is CallEffect.UpdateIceServers -> held(effect.callId)?.let { session -> guarded(session) { updateIceServers(session, effect.grant) } }
            is CallEffect.SetCameraEnabled -> held(effect.callId)?.let { session -> guarded(session) { session.link.setCameraEnabled(effect.enabled) } }
            is CallEffect.SetScreenShare -> held(effect.callId)?.let { shares.trySend(ShareRequest(it, effect.sourceId)) }
            is CallEffect.VerifyRelayOnly -> held(effect.callId)?.let { session -> guarded(session) { look(session, finalLook = false) } }
            is CallEffect.CloseMedia -> closeMedia(effect.callId)
            CallEffect.ReleaseMedia -> releaseMedia()
            else -> Unit
        }
    }

    // effects

    /**
     * A screen that cannot be captured leaves the call as it was: the camera stays, and the manager is told nothing started.
     * A share that ended by itself is taken down here too, which sends the camera again.
     */
    private suspend fun share(request: ShareRequest) {
        val session = request.session
        val sharing = try {
            if (request.sourceId != null) {
                session.link.setScreenShare(request.sourceId)
                session.screenPublished = true
                if (screenWanted) true else takeScreenDown(session)
            } else {
                takeScreenDown(session)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The screen did not switch: ${e.javaClass.simpleName}")
            session.screenPublished
        }
        report(CallEvent.ScreenShareChanged(session.callId, sharing))
    }

    private suspend fun takeScreenDown(session: Session): Boolean {
        if (session.screenPublished) session.link.setScreenShare(null)
        session.screenPublished = false
        return false
    }

    private suspend fun createOffer(effect: CallEffect.CreateOffer) {
        val session = open(effect.callId, effect.grant) ?: return
        guarded(session) {
            session.link.applyPlan(MediaPlan.forCall(effect.media))
            muteUntilConnected(session)
            session.link.setCameraEnabled(effect.cameraEnabled && effect.media == CallMedia.VIDEO)
            val offer = linkCall { session.link.createOffer(iceRestart = false) }
            linkCall { session.link.setLocalDescription(SdpType.OFFER, offer) }
            startGate(session, effect.op)
        }
    }

    private suspend fun createAnswer(effect: CallEffect.CreateAnswer) {
        val offer = SdpRelayFilter.filter(effect.offerSdp)
        val session = open(effect.callId, effect.grant) ?: return
        session.peerRelayAddresses += offer.candidates.map { it.address }
        guarded(session) {
            linkCall { session.link.setRemoteDescription(SdpType.OFFER, offer.sdp) }
            answerWith(session, MediaPlan.forCall(effect.media, answering = true), effect.op, camera = effect.cameraEnabled && effect.media == CallMedia.VIDEO)
        }
    }

    private suspend fun applyAnswer(session: Session, sdp: String) {
        val answer = SdpRelayFilter.filter(sdp)
        session.peerRelayAddresses += answer.candidates.map { it.address }
        guarded(session) { linkCall { session.link.setRemoteDescription(SdpType.ANSWER, answer.sdp) } }
    }

    private suspend fun addRemoteCandidates(session: Session, candidates: List<IceCandidate>) {
        guarded(session) {
            for (candidate in candidates) {
                val relay = RelayCandidates.relayCandidate(candidate.candidate)?.withBlankRelatedAddress() ?: continue
                session.peerRelayAddresses += relay.address
                linkCall { session.link.addRemoteCandidate(IceCandidate(relay.render(), candidate.sdpMid, candidate.sdpMLineIndex)) }
            }
        }
    }

    private suspend fun createRenegotiation(session: Session, effect: CallEffect.CreateRenegotiation) {
        guarded(session) {
            session.link.applyPlan(MediaPlan.forCall(effect.media))
            val offer = linkCall { session.link.createOffer(iceRestart = effect.reason == RenegotiationReason.ICE_RESTART) }
            linkCall { session.link.setLocalDescription(SdpType.OFFER, offer) }
            startGate(session, effect.op)
        }
    }

    private suspend fun answerRenegotiation(session: Session, effect: CallEffect.AnswerRenegotiation) {
        val offer = SdpRelayFilter.filter(effect.remoteSdp)
        session.peerRelayAddresses += offer.candidates.map { it.address }
        guarded(session) {
            if (effect.rollback) {
                // The polite side of a collision: our unanswered description never reports.
                session.cancelGate()
                linkCall { session.link.setLocalDescription(SdpType.ROLLBACK, "") }
            }
            linkCall { session.link.setRemoteDescription(SdpType.OFFER, offer.sdp) }
            answerWith(session, MediaPlan.forCall(effect.media, answering = true), effect.op)
        }
    }

    private suspend fun answerWith(session: Session, plan: MediaPlan, op: Long, camera: Boolean? = null) {
        session.link.applyPlan(plan)
        muteUntilConnected(session)
        if (camera != null) session.link.setCameraEnabled(camera)
        val answer = linkCall { session.link.createAnswer() }
        linkCall { session.link.setLocalDescription(SdpType.ANSWER, answer) }
        startGate(session, op)
    }

    /** Every adapter holds the microphone muted until the call connects, whatever state its link creates the track in (the desktop's starts enabled). */
    private fun muteUntilConnected(session: Session) {
        if (!session.connected) session.link.setMicrophoneEnabled(false)
    }

    /** New credentials: a refusal is `MediaFailed`, since continuing would let the manager release credentials the transport still uses. */
    private suspend fun updateIceServers(session: Session, grant: IceServersGrant) {
        val config = RelayPeerConfig.from(grant) ?: return fail(session, Failure.NO_TURN_URL)
        if (!session.link.setConfiguration(config)) fail(session, Failure.CONFIGURATION_REFUSED)
    }

    private fun closeMedia(callId: CallId) {
        val current = session?.takeIf { it.callId == callId } ?: return
        current.close()
        session = null
        applyMicrophoneReset()
    }

    /** The manager holds no call: a link still open here is a bug, closed and logged, and the platform checks the microphone is off. */
    private fun releaseMedia() {
        session?.let {
            Logger.e(TAG, "A link was still open when the call ended")
            it.close()
        }
        session = null
        applyMicrophoneReset()
        links.released()
    }

    private fun applyMicrophoneReset() {
        if (microphoneResetPending) microphoneWanted = true
        microphoneResetPending = false
    }

    // half-trickle and candidates

    private fun startGate(session: Session, op: Long) {
        session.cancelGate()
        session.descriptionOut = false
        session.gateOp = op
        session.gate = HalfTrickleGate(scope) { commands.trySend(Command.GateOpened(session.linkId, op)) }.also { it.start() }
    }

    /** The description of [op] goes out: through the sender's filter and the outbound check, then reported. */
    private suspend fun gateOpened(session: Session, op: Long) {
        if (session.gateOp != op) return
        session.gateOp = null
        session.gate = null
        val raw = session.link.localDescription() ?: return fail(session, Failure.NO_LOCAL_DESCRIPTION)
        val filtered = SdpRelayFilter.filter(raw)
        if (filtered.dropped > 0) {
            strippedLocalNonRelay += filtered.dropped
            Logger.e(TAG, NON_RELAY_LOCAL)
        }
        OutboundSdpCheck.check(filtered.sdp)?.let { rule ->
            Logger.e(TAG, "Our description broke the outbound rule $rule")
            return fail(session, Failure.OUTBOUND_CHECK)
        }
        val ufrag = SdpUfrag.of(filtered.sdp) ?: return fail(session, Failure.OUTBOUND_CHECK)
        session.ourRelayAddresses += filtered.candidates.map { it.address }
        report(CallEvent.LocalDescriptionReady(session.callId, op, filtered.sdp))
        session.descriptionOut = true
        session.batcher.open(ufrag, filtered.candidates.map { it.key }.toSet())
        session.early.forEach(session.batcher::add)
        session.early.clear()
    }

    private fun localCandidate(session: Session, candidate: IceCandidate) {
        val relay = RelayCandidates.relayCandidate(candidate.candidate)?.withBlankRelatedAddress()
        if (relay == null) {
            strippedLocalNonRelay++
            Logger.e(TAG, NON_RELAY_LOCAL)
            return
        }
        session.ourRelayAddresses += relay.address
        val blanked = IceCandidate(relay.render(), candidate.sdpMid, candidate.sdpMLineIndex)
        when {
            session.descriptionOut -> session.batcher.add(blanked)
            session.early.size < MAX_EARLY_CANDIDATES -> session.early += blanked
        }
    }

    private fun gatheringComplete(session: Session) {
        session.gate?.gatheringComplete()
        session.batcher.gatheringComplete()
    }

    // connection and the guard

    private suspend fun connection(session: Session, state: LinkState) {
        when (state) {
            LinkState.CONNECTED -> if (!session.connected) {
                session.connected = true
                // The track is attached muted: the audio engine records from the moment it is unmuted, sent or not
                session.link.setMicrophoneEnabled(microphoneWanted)
                if (session.qualityJob == null) {
                    session.qualityJob = scope.launch {
                        while (true) {
                            delay(CallConstants.QUALITY_INTERVAL_MS)
                            commands.trySend(Command.Quality(session.linkId))
                        }
                    }
                }
                report(CallEvent.IceConnected(session.callId))
            }
            LinkState.DISCONNECTED -> {
                session.connected = false
                report(CallEvent.IceDisconnected(session.callId))
            }
            LinkState.FAILED -> {
                session.connected = false
                report(CallEvent.IceFailed(session.callId))
            }
            LinkState.NEW, LinkState.CONNECTING, LinkState.CLOSED -> Unit
        }
    }

    /**
     * A new selected pair on a connected call is how an ICE restart that never lost the
     * connection completes: reported as connected again, and the guard runs on the new pair.
     */
    private suspend fun selectedPairChanged(session: Session) {
        if (!session.connected) return
        report(CallEvent.IceConnected(session.callId))
        guarded(session) { look(session, finalLook = false) }
    }

    private suspend fun look(session: Session, finalLook: Boolean) {
        val stats = linkCall { session.link.stats() }
        when (val verdict = RelayStatsGuard.check(stats, session.ourRelayAddresses, session.peerRelayAddresses, finalLook)) {
            RelayStatsGuard.Verdict.Pass -> session.cancelRecheck()
            is RelayStatsGuard.Verdict.Fail -> {
                Logger.e(TAG, "The relay-only guard failed: ${verdict.rule}")
                fail(session, Failure.RELAY_GUARD)
            }
            // One more look at most 2 s after the first unmatched one; a later look does not postpone it.
            is RelayStatsGuard.Verdict.Recheck -> if (session.recheck == null) {
                session.recheck = scope.launch {
                    delay(CallConstants.STATS_REMOTE_RECHECK_MS)
                    commands.trySend(Command.Recheck(session.linkId))
                }
            }
        }
    }

    private suspend fun recheck(session: Session) {
        session.recheck = null
        guarded(session) { look(session, finalLook = true) }
    }

    // sessions

    /** Closes whatever call holds media, then creates the link for [callId], or reports `MediaFailed`. */
    private suspend fun open(callId: CallId, grant: IceServersGrant): Session? {
        session?.close()
        session = null
        val config = RelayPeerConfig.from(grant) ?: run {
            Logger.e(TAG, "Media failed: ${Failure.NO_TURN_URL}")
            DiagLog.event(DiagCode.CALL_SETUP, DiagKey.OUTCOME to 1 + Failure.NO_TURN_URL.ordinal, DiagKey.ICE to 0)
            report(CallEvent.MediaFailed(callId))
            return null
        }
        val linkId = ++lastLinkId
        val link = try {
            links.create(config, eventsFor(linkId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Media failed: ${Failure.LINK_CALL} ${e.javaClass.simpleName}")
            DiagLog.event(DiagCode.CALL_SETUP, DiagKey.OUTCOME to 1 + Failure.LINK_CALL.ordinal, DiagKey.ICE to 0)
            report(CallEvent.MediaFailed(callId))
            return null
        }
        return Session(callId, linkId, link).also { session = it }
    }

    /** The current session for [callId] when it has not failed. */
    private fun held(callId: CallId): Session? = session?.takeIf { it.callId == callId && !it.failed }

    /** The current session when [linkId] is its link and it has not failed: callbacks of a closed link land nowhere. */
    private fun live(linkId: Long): Session? = session?.takeIf { it.linkId == linkId && !it.failed }

    /** Runs [block]; a failed or stuck link call fails the call. */
    private suspend fun guarded(session: Session, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Media failed: ${Failure.LINK_CALL} ${e.javaClass.simpleName}")
            fail(session, Failure.LINK_CALL, logged = true)
        }
    }

    private suspend fun <T : Any> linkCall(call: suspend () -> T): T = withTimeoutOrNull(LINK_CALL_TIMEOUT_MS) { call() } ?: throw PeerLinkException("link call timed out")

    /** Reports `MediaFailed` once per session and releases its link at once; `CloseMedia` still clears it. */
    private suspend fun fail(session: Session, failure: Failure, logged: Boolean = false) {
        if (session.failed) return
        if (!logged) Logger.e(TAG, "Media failed: $failure")
        DiagLog.event(DiagCode.CALL_SETUP, DiagKey.OUTCOME to 1 + failure.ordinal, DiagKey.ICE to 0)
        session.failed = true
        session.close()
        report(CallEvent.MediaFailed(session.callId))
    }

    private suspend fun report(event: CallEvent) {
        try {
            sink.get().handle(event)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "The call manager failed on an engine event: ${e.javaClass.simpleName}")
        }
    }

    private fun eventsFor(linkId: Long): PeerLinkEvents = object : PeerLinkEvents {
        override fun onLocalCandidate(candidate: IceCandidate) {
            commands.trySend(Command.Candidate(linkId, candidate))
        }

        override fun onGatheringComplete() {
            commands.trySend(Command.GatheringComplete(linkId))
        }

        override fun onConnection(state: LinkState) {
            commands.trySend(Command.Connection(linkId, state))
        }

        override fun onSelectedPairChanged() {
            commands.trySend(Command.SelectedPairChanged(linkId))
        }

        override fun onScreenShareEnded() {
            commands.trySend(Command.ScreenShareEnded(linkId))
        }
    }

    /** The media of one call. Touched only on the actor and the timers of [scope], which share its serial dispatcher. */
    private inner class Session(val callId: CallId, val linkId: Long, val link: PeerLink) {
        var failed = false
        var connected = false
        private var closed = false

        /** The link sends a screen; touched only by the share worker. */
        var screenPublished = false

        var gate: HalfTrickleGate? = null
        var gateOp: Long? = null

        /** False from `setLocalDescription` until its description went out; candidates wait in [early] meanwhile. */
        var descriptionOut = false
        val early = ArrayList<IceCandidate>()
        val batcher = IceBatcher(scope) { ufrag, candidates -> commands.trySend(Command.Batch(linkId, ufrag, candidates)) }

        /** The addresses of the relay candidates we gathered, and of those the peer signalled: the guard's inputs. */
        val ourRelayAddresses = HashSet<String>()
        val peerRelayAddresses = HashSet<String>()
        var recheck: Job? = null

        fun cancelGate() {
            gate?.cancel()
            gate = null
            gateOp = null
        }

        val estimator = CallQualityEstimator()
        var qualityJob: Job? = null

        fun cancelRecheck() {
            recheck?.cancel()
            recheck = null
        }

        fun close() {
            cancelGate()
            cancelRecheck()
            qualityJob?.cancel()
            mutableQuality.value = CallQuality.GOOD
            batcher.close()
            early.clear()
            if (closed) return
            closed = true
            // The audio engine stops the microphone when every send stream is muted, never when a link that has not sent is disposed
            try {
                link.setMicrophoneEnabled(false)
            } catch (e: Exception) {
                Logger.e(TAG, "Muting the link failed: ${e.javaClass.simpleName}")
            }
            try {
                link.close()
            } catch (e: Exception) {
                Logger.e(TAG, "Closing the link failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private sealed interface Command {
        class Effect(val effect: CallEffect) : Command

        class Candidate(val linkId: Long, val candidate: IceCandidate) : Command

        class GatheringComplete(val linkId: Long) : Command

        class Connection(val linkId: Long, val state: LinkState) : Command

        class SelectedPairChanged(val linkId: Long) : Command

        class GateOpened(val linkId: Long, val op: Long) : Command

        class Batch(val linkId: Long, val ufrag: String, val candidates: List<IceCandidate>) : Command

        class Recheck(val linkId: Long) : Command

        class ScreenShareEnded(val linkId: Long) : Command

        class Microphone(val enabled: Boolean) : Command

        data object ResetMicrophone : Command

        class Quality(val linkId: Long) : Command
    }

    private class ShareRequest(val session: Session, val sourceId: String?)

    /** Why the engine reported `MediaFailed`; the name is all a log shows. */
    private enum class Failure {
        NO_TURN_URL,
        CONFIGURATION_REFUSED,
        LINK_CALL,
        NO_LOCAL_DESCRIPTION,
        OUTBOUND_CHECK,
        RELAY_GUARD,
    }

    companion object {
        private const val TAG = "CallMediaEngine"
        private const val NON_RELAY_LOCAL = "Dropped a local candidate that is not relay: the relay-only configuration is wrong"

        /** A link call that has not completed after this fails the call. */
        internal const val LINK_CALL_TIMEOUT_MS = 10_000L

        /** Candidates held while a description waits for its gate; libwebrtc gathers a handful per network. */
        private const val MAX_EARLY_CANDIDATES = 64
    }
}
