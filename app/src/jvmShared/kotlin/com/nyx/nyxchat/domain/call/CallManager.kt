package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.AnswerIntent
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallEnded
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.domain.call.model.GroupHandOver
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import com.nyx.nyxchat.domain.call.model.LinkHolds
import com.nyx.nyxchat.domain.call.model.LivePeers
import com.nyx.nyxchat.domain.call.model.RenegotiationReason
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.EnumMap

/**
 * The call state machine of `docs/protocols/calls.md`, "State machine", with its freshness and dedupe rules, glare,
 * perfect negotiation and the callee's silence. Pure Kotlin: the media
 * engine, the signal sender, the TURN client, the call log and Telecom sit behind [effects] and
 * [CallEvent]s, the key and lock state behind [CallEnvironment], `call_seen` behind
 * [CallSeenStore], and every timer runs on [CallClock], the monotonic clock.
 *
 * One call is current at a time; a second valid offer from someone else becomes the call-waiting
 * ring of [CallState.waiting]. [handle] takes one event at a time under a lock, as do the
 * timers, which run in [scope] and re-read the clock at least every [TIMER_RECHECK_MS] so that a
 * deadline passed in deep sleep is seen soon after the device wakes.
 *
 * What the callee withholds holds by construction: an incoming call creates no media,
 * requests no grant and sends nothing before [CallEvent.Accept], and a ring without keys sends
 * nothing at all. A decline or a missed ring without keys is kept in memory and filed once the
 * keys open: by `call_id` when the offer is held, or by ring id when a push-woken ring had none
 * ([PushRings]). Signals go out, and `call_seen` and the call log are written, only while
 * [CallEnvironment.keysOpen]; the writes wait in memory until then.
 *
 * Readings this code takes where the calls protocol leaves room, each written down so the design can settle it:
 * - `FETCHING` gives up 15 s after it starts, 30 s over Tor, and again 15 s after AUTH: the dial before AUTH
 *   needs a bound too. A drained offer there that is stale, or whose `end` arrived first, is "the
 *   offer is stale or ended": it is filed as missed and `FETCHING` ends at once, with no outcome
 *   kept, so a fresh offer drained after it still rings.
 * - `ACCEPTING` gives up at the ring deadline plus the 10 s by which the caller's 60 s timer
 *   outlasts the 50 s answerable window: past that the answer reaches nobody. After its grant,
 *   `PREPARING` gives the engine another 10 s for the offer.
 * - A fresh offer from the peer of a call that only rings, or of the call-waiting ring, replaces
 *   that ring silently: nothing may be sent before accept. From the peer of an accepted call
 *   (`ACCEPTING` or later), the peer lost its call state, as the calls protocol says for `CONNECTING` onward.
 * - An `end` that arrives before its offer marks `call_seen` ended; the offer, when it follows
 *   in the same process, is filed as missed, unless the end was a glare loser's, whose offer is
 *   only dropped. After a process death the offer is only dropped.
 * - A ring wake and its frame are tied by the ring id alone, never by time. A frame without one is tied to no wake, so freshness
 *   alone decides it, and its wake rings as an unknown call.
 * - Both description counters start at 1 (the offer and its answer); a renegotiation from the
 *   peer applies when its `rev` exceeds the last one applied, which starts at 0, so either
 *   reading of the callee's first `rev` is accepted.
 * - The glare loser's surviving call is logged as an incoming call: it is the peer's `call_id`,
 *   and the loser is its polite callee. The loser's own row is dropped.
 * - TURN credentials are refreshed at 80 % of their lifetime after the grant (480 s of 600 s). The
 *   replaced usernames are released when the ICE restart onto the new ones completes (the next
 *   [CallEvent.IceConnected]), and every username at the end.
 */
class CallManager(
    private val clock: CallClock,
    private val environment: CallEnvironment,
    private val callSeen: CallSeenStore,
    private val scope: CoroutineScope,
    private val newCallId: () -> CallId = CallId::random,
) : GenericRingPort {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(CallState())
    private val effectChannel = Channel<CallEffect>(Channel.UNLIMITED)

    /** What every call surface observes. */
    val state: StateFlow<CallState> = mutableState.asStateFlow()

    /** The commands for the layers that carry them out, in order; one collector takes each. */
    val effects: Flow<CallEffect> = effectChannel.receiveAsFlow()

    private var phase = CallPhase.IDLE

    /** See [CallState.handOver]. */
    private var handOver: GroupHandOver? = null
    private var current: CallRecord? = null
    private var waiting: CallRecord? = null
    private var ended: CallEnded? = null

    /** The call that just ended, kept so the ended screen still names its peer; null for a push ring that never had an offer. */
    private var endedRecord: CallRecord? = null

    /** Calls that ended while their `end`, TURN releases or log row still go out: their peers' links stay held until the last of them is done. */
    private val lingering = ArrayList<CallRecord>()

    /** A description effect went out since the manager last held no call: the engine may hold a link. */
    private var mediaOpen = false

    private var phaseDeadlineMs: Long? = null

    /** The keyguard as the last event left it, so that a lock that just happened is told from one that has held all along. */
    private var keyguardWasLocked = false

    /** Effects emitted that still owe a result: a signal on the wire, a TURN release or a log write. */
    private var owedEffects = 0
    private val requeuedLogs = HashSet<Pair<CallId, CallOutcome>>()

    private val rings = PushRings(clock)
    private val ringSpam = RingSpamGuard()

    /** `call_id`s whose `end` arrived before their offer, with the time it did. */
    private val endedBeforeOffer = LinkedHashMap<CallId, Long>()

    /** `call_id`s another device of ours declined before their offer was read here. */
    private val declinedElsewhere = LinkedHashMap<CallId, Declined>()

    /** A word of another device for a call, by id and chat, that an Answer here was on for: it holds where that Answer is taken back. */
    private var keptWord: Pair<CallId, String>? = null

    private class Declined(val conversationId: String, val atMs: Long)

    /** A queued offer that waits for the `end` of its call before it rings, with the signals of that call that arrived meanwhile. */
    private var heldOffer: HeldOffer? = null

    /**
     * Offers whose ring is over here while their caller may still ring, by conversation: a declined call, or one whose ring was over when
     * its offer came. A call back to that caller meets theirs, and their mailbox link stays as long as it would have while ringing.
     * A lock and a closed session drop them all, and past [MAX_FILED_OFFERS] the oldest goes.
     */
    private val filedOffers = LinkedHashMap<String, HeldOffer>()
    private val pendingWrites = ArrayDeque<PendingWrite>()
    private var lastToken = 0L
    private var lastOp = 0L

    private val timerJobs = EnumMap<Timer, Job>(Timer::class.java)
    private val timerGenerations = EnumMap<Timer, Long>(Timer::class.java)

    /**
     * Applies [event]. True when the current state took it; false when it does not apply there
     * and was dropped. For [CallEvent.SystemAnswer], true means the call was answered.
     */
    override suspend fun handle(event: CallEvent): Boolean = mutex.withLock {
        flushPendingWrites()
        noticeKeyguard()
        val taken = when (event) {
            is CallEvent.StartCall -> startCall(event.peer, event.media, event.warned)
            CallEvent.HangUp -> hangUp()
            CallEvent.AnswerTapped -> answerTapped()
            CallEvent.PinVerified -> pinVerified()
            CallEvent.AddressConfirmed -> addressConfirmed()
            is CallEvent.AnswerWaitingTapped -> answerWaitingTapped(event.callId)
            CallEvent.SystemEnded -> systemEnded()
            CallEvent.AnswerTakenBack -> answerTakenBack()
            is CallEvent.Accept -> accept(event.media, event.warned, event.callId)
            CallEvent.Decline -> decline()
            is CallEvent.DeclinedElsewhere -> declinedElsewhere(event.callId, event.conversationId)
            CallEvent.DeclineWaiting -> declineWaiting()
            is CallEvent.EndAndAnswerWaiting -> endAndAnswerWaiting(event.callId, event.warned)
            is CallEvent.SetVideo -> setVideo(event.enabled)
            is CallEvent.SetScreenShare -> setScreenShare(event.sourceId)
            is CallEvent.ScreenShareChanged -> screenShareChanged(event.callId, event.sharing)
            CallEvent.SystemAnswer -> systemAnswer()
            is CallEvent.RingWake -> ringWake(event.sentTimeMs, event.networkNowMs, event.ringId)
            is CallEvent.RingCancelled -> ringCancelled(event.ringId)
            is CallEvent.RingRead -> ringRead(event.ringId, event.missed)
            is CallEvent.GroupRingSettled -> groupRingSettled(event.ring as PushRing, event)
            CallEvent.SessionOpened -> sessionOpened()
            CallEvent.Authenticated -> authenticated()
            CallEvent.SessionClosed -> sessionClosed()
            CallEvent.AppLocked -> appLocked()
            // What the lock takes back was taken as the event came in
            CallEvent.LockStateChanged -> true
            is CallEvent.EffectFinished -> effectFinished(event.failedLog)
            is CallEvent.SignalReceived -> signalReceived(event.peer, event.signal, event.ageMs, event.ringId)
            is CallEvent.PackChecked -> packChecked(event.token, event.packed)
            is CallEvent.IceServersGranted -> iceServersGranted(event.token, event.grant)
            is CallEvent.IceServersRefused -> iceServersRefused(event.token, event.failure)
            is CallEvent.RelayAcked -> relayAcked(event.callId, event.seq)
            is CallEvent.RelayFailed -> relayFailed(event)
            is CallEvent.LocalDescriptionReady -> localDescriptionReady(event.callId, event.op, event.sdp)
            is CallEvent.LocalCandidates -> localCandidates(event)
            is CallEvent.IceConnected -> iceConnected(event.callId)
            is CallEvent.IceDisconnected -> iceDisconnected(event.callId)
            is CallEvent.IceFailed -> connectivityLost(event.callId)
            CallEvent.NetworkChanged -> current?.let { connectivityLost(it.callId) } ?: false
            is CallEvent.MediaFailed -> mediaFailed(event.callId)
        }
        applyKeptWord()
        settle()
        taken
    }

    // the user

    /** The call needs the IP warning: our DID in the chat is a mailbox, or the device uses Tor. Read fresh at each decision. */
    private fun leavesTor(peer: CallPeer): Boolean = peer.mailbox || environment.usesTor()

    private fun needsWarning(record: CallRecord): Boolean = leavesTor(record.peer) && !record.consent.addressConfirmed && !coveredByCallOn(record)

    /** A second caller does not ask again what was accepted for the call that is on, where both chats are on the main account. */
    private fun coveredByCallOn(record: CallRecord): Boolean {
        val on = current?.takeIf { record === waiting && it.addressAccepted } ?: return false
        return !on.peer.mailbox && !record.peer.mailbox
    }

    /** The consent for the call or the push ring the screen is about. */
    private fun consentInPlay(): Consent? = current?.consent ?: rings.up?.consent

    private suspend fun startCall(peer: CallPeer, media: CallMedia, warned: Boolean): Boolean {
        releaseHeldOffer()
        if (!phase.isIdle || !environment.keysOpen() || environment.otherCallEngaged()) return false
        // A lock can come while the person was asked about the IP address or the microphone, and the close it holds back keeps the keys open
        if (!environment.sessionUsable()) return false
        // The IP warning is the caller's to show; no TURN request goes out before it for a call that leaves Tor or sits on a mailbox
        if (leavesTor(peer) && !warned) return false
        val theirs = filedOffers[peer.conversationId]?.takeIf { it.peer.isSame(peer) && now() < it.deadline }
        val record = CallRecord(newCallId(), CallDirection.OUTGOING, peer, media).apply {
            localMedia = media
            desiredMedia = media
            cameraEnabled = media == CallMedia.VIDEO
            addressAccepted = warned && leavesTor(peer)
        }
        // The two calls cross as two offers would: where theirs wins it is answered, and ours never goes out
        if (theirs != null && !record.callId.winsGlareAgainst(theirs.offer.callId)) {
            filedOffers.remove(peer.conversationId)
            requestGrant(record)
            glare(record, theirs.peer, theirs.offer, theirs.deadline)
            theirs.signals.forEach { signalReceived(theirs.peer, it, 0) }
            return true
        }
        adopt(record)
        requestGrant(record)
        enter(CallPhase.PREPARING, now() + CallConstants.CONTROL_REPLY_WAIT_MS)
        return true
    }

    /** [byThePerson]: false when the system ended it, which is no answer of the person to tell the other devices. */
    private suspend fun hangUp(byThePerson: Boolean = true): Boolean {
        val record = current
        return when (phase) {
            CallPhase.IDLE -> {
                val given = handOver?.takeUnless { it.hungUp } ?: return false
                handOver = given.copy(hungUp = true)
                true
            }
            CallPhase.ENDED -> false
            CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING, CallPhase.FETCHING, CallPhase.RINGING -> decline()
            CallPhase.PREPARING -> endCall(record ?: return false, CallOutcome.CANCELLED, CallEndReason.CANCELLED, send = null)
            CallPhase.OFFERED -> endCall(record ?: return false, CallOutcome.CANCELLED, CallEndReason.CANCELLED, send = CallEndReason.CANCELLED)
            CallPhase.ACCEPTING -> {
                if (record == null) return false
                // Until our answer goes out the caller is told nothing; after it, a hang-up
                if (record.answerSeq != null) return endCall(record, CallOutcome.DECLINED, CallEndReason.HANGUP, send = CallEndReason.HANGUP)
                // Answer was tapped, so their call may still be answered for as long as they ring
                fileDeclined(record, until = record.ringDeadlineMs + ANSWERED_EXTRA_MS)
                if (byThePerson) tellDeclined(record)
                endCall(record, CallOutcome.DECLINED, CallEndReason.DECLINED, send = null)
            }
            CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING -> {
                if (record == null) return false
                val outcome = when {
                    record.connected -> CallOutcome.ANSWERED
                    record.direction == CallDirection.OUTGOING -> CallOutcome.CANCELLED
                    else -> CallOutcome.DECLINED
                }
                endCall(record, outcome, CallEndReason.HANGUP, send = CallEndReason.HANGUP)
            }
        }
    }

    private suspend fun decline(): Boolean {
        val record = current
        when (phase) {
            CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING, CallPhase.FETCHING -> if (record == null) {
                // A hang-up on an answered ring is of the callers that were answered: who rang since was never heard, and rings on
                val ringsOn = rings.up?.consent?.answered == true && ringOnForOthers(CallOutcome.DECLINED)
                if (!ringsOn) finishPushRing(CallOutcome.DECLINED, notify = false, remember = true)
                return true
            }
            CallPhase.RINGING -> Unit
            else -> return false
        }
        if (record == null) return false
        // The caller is told nothing, at any level, with the keys open or closed: their call rings on until they give up
        fileDeclined(record)
        tellDeclined(record)
        return endCall(record, CallOutcome.DECLINED, CallEndReason.DECLINED, send = null)
    }

    /** The person's other devices ring for [record] too. */
    private fun tellDeclined(record: CallRecord) = tellDeclined(record.peer, record.callId, CallConstants.ANSWERABLE_OFFER_AGE_MS - (record.ringDeadlineMs - now()))

    private fun tellDeclined(peer: CallPeer, callId: CallId, ageMs: Long) {
        // A locked app tells nothing
        if (environment.sessionUsable()) emit(CallEffect.TellDeclined(peer, callId, ageMs.coerceAtLeast(0)))
    }

    /**
     * Another device of ours declined [callId]. What rings or waits here for it ends as declined, its caller told nothing as from that
     * device, and no notice of it stays. A call answered or being answered here goes on. One whose offer is still to come is noted, so
     * that it does not ring.
     */
    private suspend fun declinedElsewhere(callId: CallId, conversationId: String): Boolean {
        emit(CallEffect.WithdrawMissedCall(callId))
        fun matches(id: CallId, peer: CallPeer) = id == callId && peer.conversationId == conversationId
        heldOffer?.takeIf { matches(it.offer.callId, it.peer) }?.let { held ->
            heldOffer = null
            cancel(Timer.OFFER_HOLD)
            // Kept with the candidates that came while it waited, as a declined one is
            file(held)
            return fileOffer(held.peer, held.offer, CallOutcome.DECLINED, notify = false)
        }
        waiting?.takeIf { matches(it.callId, it.peer) }?.let { call ->
            if (call.consent.answered) return keep(callId, conversationId)
            fileDeclined(call)
            endWaiting(call, CallOutcome.DECLINED, notify = false)
            return true
        }
        current?.takeIf { matches(it.callId, it.peer) }?.let { record ->
            val rings = phase == CallPhase.RINGING || phase == CallPhase.PENDING_UNLOCK || phase == CallPhase.UNLOCKING
            if (!rings || record.direction != CallDirection.INCOMING) return false
            if (record.consent.answered) return keep(callId, conversationId)
            fileDeclined(record)
            return endCall(record, CallOutcome.DECLINED, CallEndReason.DECLINED, send = null)
        }
        rememberDeclinedElsewhere(callId, conversationId)
        return true
    }

    private fun keep(callId: CallId, conversationId: String): Boolean {
        keptWord = callId to conversationId
        return true
    }

    /** A kept word holds once the Answer is taken back, and is dropped once the call is answered or over. */
    private suspend fun applyKeptWord() {
        val (callId, conversationId) = keptWord ?: return
        val call = listOfNotNull(current, waiting).firstOrNull { it.callId == callId }
        if (call?.consent?.answered == true) return
        keptWord = null
        if (call != null) declinedElsewhere(callId, conversationId)
    }

    private fun answerTapped(): Boolean = when (phase) {
        CallPhase.PENDING_UNLOCK -> consentInPlay()?.let { consent ->
            if (current == null) rings.up?.answerGiven()
            missGroupRings()
            if (current == null && environment.sessionUsable() && !environment.keyguardLocked()) {
                // Answer was the consent, so the fetched offer is answered as it lands
                consent.intent = AnswerIntent.ANSWERING
                startFetching()
            } else {
                consent.intent = AnswerIntent.AWAITING_PIN
                enter(CallPhase.UNLOCKING, phaseDeadlineMs?.let { deadlineOf(it, consent) })
            }
            true
        } ?: false
        CallPhase.RINGING -> {
            val record = current
            if (record == null || record.consent.intent == AnswerIntent.AWAITING_PIN) {
                false
            } else if (presentation(record) == CallPresentation.NAMED) {
                // Answer on the notification answers a named ring at once, with audio, as a headset does, once the microphone is granted
                if (record.direction == CallDirection.INCOMING && environment.keysOpen()) {
                    acceptCall(record, CallMedia.AUDIO)
                } else {
                    false
                }
            } else {
                // The PIN pad takes the screen; the user chose to answer, so the PIN answers
                record.consent.intent = AnswerIntent.AWAITING_PIN
                missGroupRings()
                enter(CallPhase.UNLOCKING, deadlineOf(record))
                true
            }
        }
        else -> false
    }

    /** A group call that still sounds is over as the Answer is taken. Without keys none does: a lock ends them all, and none begins. */
    private fun missGroupRings() {
        if (environment.keysOpen()) emit(CallEffect.MissGroupRings)
    }

    /** Answer on the second caller's card: on a locked phone the PIN comes first, as it does for a ring. */
    private fun answerWaitingTapped(callId: CallId): Boolean {
        val call = waiting?.takeIf { it.callId == callId } ?: return false
        call.waitedFor = true
        call.consent.intent = if (presentation(call) == CallPresentation.GENERIC) AnswerIntent.AWAITING_PIN else AnswerIntent.ANSWERING
        schedule(Timer.WAITING, deadlineOf(call))
        return true
    }

    private fun answerTakenBack(): Boolean {
        if (phase != CallPhase.UNLOCKING) {
            val second = waiting ?: return false
            second.consent.intent = AnswerIntent.NONE
            return true
        }
        consentInPlay()?.intent = AnswerIntent.NONE
        enter(if (current != null && environment.keysOpen()) CallPhase.RINGING else CallPhase.PENDING_UNLOCK, phaseDeadlineMs)
        return true
    }

    private fun pinVerified(): Boolean {
        when (phase) {
            CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING -> {
                val record = current
                if (record != null) {
                    record.consent.pinEntered()
                    enter(CallPhase.RINGING, deadlineOf(record))
                    answerAfterPin(record)
                } else {
                    rings.up?.consent?.pinEntered()
                    startFetching()
                }
                return true
            }
            CallPhase.IDLE, CallPhase.ENDED -> return false
            else -> {
                val consents = listOfNotNull(current?.consent, waiting?.consent, rings.up?.consent)
                consents.forEach { it.pinEntered() }
                return consents.isNotEmpty()
            }
        }
    }

    /** A PIN that the user's tap on Answer asked for answers the call, with audio: that tap was the consent. While the device uses Tor the IP warning comes first. */
    private fun answerAfterPin(record: CallRecord) {
        val consent = record.consent
        val answer = consent.answered && presentation(record) == CallPresentation.NAMED && phase == CallPhase.RINGING && environment.keysOpen()
        val asks = answer && environment.usesTor() && !consent.addressConfirmed
        consent.intent = if (asks) AnswerIntent.AWAITING_ADDRESS else AnswerIntent.NONE
        if (answer && !asks) acceptCall(record, CallMedia.AUDIO)
    }

    /** The answer goes on: at once with the offer here, else when it lands. */
    private fun addressConfirmed(): Boolean {
        val consent = consentInPlay()?.takeIf { it.intent == AnswerIntent.AWAITING_ADDRESS } ?: return false
        consent.addressConfirmed = true
        consent.intent = AnswerIntent.ANSWERING
        current?.let(::answerAfterPin)
        return true
    }

    /** The one place consent is taken back: a lock, a keyguard or a closed session takes what was said for every ring and call here. */
    private fun takeBack(appLock: Boolean = false) {
        val calls = listOfNotNull(current, waiting, endedRecord).map { it.consent }
        (calls + listOfNotNull(rings.up?.consent, rings.ended?.consent)).forEach { it.takeBack(appLock) }
    }

    private fun accept(media: CallMedia, warned: Boolean, callId: CallId?): Boolean {
        val record = current
        if (phase != CallPhase.RINGING || record == null || !environment.keysOpen()) return false
        if (callId != null && record.callId != callId) return false
        if (needsWarning(record) && !warned) return false
        if (presentation(record) != CallPresentation.NAMED) return false
        return acceptCall(record, media, warned)
    }

    /**
     * [warned] is true only with the person's confirmation as they answer, from the call screen's Answer or the second caller's card: an
     * answer from a headset or a notification never is, and counts only where the person confirmed it for this call before. [covered] is a
     * second caller who asks nothing because of the call that was on: it answers, and is no word of the person's for a third one.
     * Such an answer on a call that shows the IP warning answers nothing and raises the ring, where the warning is shown. So does any answer
     * while the microphone is not granted, as the ring's own Answer asks for it. Returns whether the call was answered.
     */
    private fun acceptCall(record: CallRecord, media: CallMedia, warned: Boolean = false, covered: Boolean = false): Boolean {
        // Answered here: no word of another device takes it, though the ring may still wait for the microphone
        if (keptWord?.first == record.callId) keptWord = null
        if ((needsWarning(record) && !warned && !covered) || !environment.microphoneGranted()) {
            emit(CallEffect.RaiseFullScreenRing)
            return false
        }
        val local = media.coerceAtMost(record.requestedMedia)
        record.localMedia = local
        record.desiredMedia = local
        record.cameraEnabled = local == CallMedia.VIDEO
        record.consent.intent = AnswerIntent.NONE
        record.addressAccepted = leavesTor(record.peer) && (warned || record.consent.addressConfirmed)
        requestGrant(record)
        enter(CallPhase.ACCEPTING, acceptingDeadline(record))
        return true
    }

    private suspend fun declineWaiting(): Boolean {
        val call = waiting ?: return false
        fileDeclined(call)
        tellDeclined(call)
        endWaiting(call, CallOutcome.DECLINED, notify = false)
        return true
    }

    private suspend fun endAndAnswerWaiting(callId: CallId, warned: Boolean): Boolean {
        val next = waiting?.takeIf { it.callId == callId } ?: return false
        if (!environment.keysOpen() || !environment.microphoneGranted()) return false
        if (presentation(next) != CallPresentation.NAMED || (needsWarning(next) && !warned)) return false
        // Read while the call it waits beside is still on
        val covered = coveredByCallOn(next)
        // Ending the current call promotes the waiting one to the ringing call
        hangUp()
        return current === next && acceptCall(next, CallMedia.AUDIO, warned, covered)
    }

    private fun setVideo(enabled: Boolean): Boolean {
        val record = current ?: return false
        if (!phase.isEngaged) return false
        if (record.desiredMedia == CallMedia.VIDEO) {
            if (record.cameraEnabled == enabled) return false
            record.cameraEnabled = enabled
            if (record.mediaStarted) emit(CallEffect.SetCameraEnabled(record.callId, enabled))
            return true
        }
        if (!enabled || phase !in RENEGOTIABLE) return false
        // An audio call becomes a video call by renegotiation; the camera turns on with it.
        record.desiredMedia = CallMedia.VIDEO
        record.cameraEnabled = true
        maybeRenegotiate(record)
        return true
    }

    private fun setScreenShare(sourceId: String?): Boolean {
        val record = current ?: return false
        // A stop goes through while the call reconnects too, or the share would come back with it
        if (phase != CallPhase.ACTIVE && (sourceId != null || !phase.isEngaged)) return false
        if (sourceId == null) {
            record.screenSourceAfterUpgrade = null
            if (!record.screenSharing && !record.screenStarting) return false
            emit(CallEffect.SetScreenShare(record.callId, null))
            return true
        }
        if (record.desiredMedia == CallMedia.VIDEO) {
            record.screenStarting = true
            emit(CallEffect.SetScreenShare(record.callId, sourceId))
            return true
        }
        // An audio call has no video section yet: it gets one, with the camera off, and the screen follows the answer
        record.desiredMedia = CallMedia.VIDEO
        record.cameraEnabled = false
        record.screenSourceAfterUpgrade = sourceId
        record.screenStarting = true
        maybeRenegotiate(record)
        return true
    }

    private fun screenShareChanged(callId: CallId, sharing: Boolean): Boolean {
        val record = current?.takeIf { it.callId == callId } ?: return false
        record.screenStarting = false
        if (record.screenSharing == sharing) return false
        record.screenSharing = sharing
        send(record, CallSignal.ScreenShare(record.callId, record.nextSeq(), sharing))
        return true
    }

    private fun systemAnswer(): Boolean = when (phase) {
        CallPhase.RINGING -> {
            val record = current
            if (record != null && presentation(record) == CallPresentation.NAMED && environment.keysOpen()) {
                acceptCall(record, CallMedia.AUDIO)
            } else {
                emit(CallEffect.RaiseFullScreenRing)
                false
            }
        }
        CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING, CallPhase.FETCHING -> {
            emit(CallEffect.RaiseFullScreenRing)
            false
        }
        else -> false
    }

    // the session and the device

    private suspend fun ringWake(sentTimeMs: Long, networkNowMs: Long?, ringId: Long): Boolean {
        releaseHeldOffer()
        val now = now()
        // A frame or a cancel that came first, or a replay: this wake rings nothing
        if (!rings.open(ringId)) return false
        val wake = Wake(ringId, CallFreshness.ringWakeDeadline(now, sentTimeMs, networkNowMs))
        if (!phase.isIdle) {
            // A second wake for a generic ring that still waits: the ring is that caller's too
            rings.up?.let {
                it.add(wake)
                followOpenWakes(it)
            }
            return false
        }
        // A group call holds the phone: its offer is filed when the lane brings it
        if (environment.otherCallEngaged()) return false
        rings.start(wake)
        ended = null
        enter(CallPhase.PENDING_UNLOCK, wake.deadlineMs)
        if (environment.inForeground() && environment.sessionUsable()) {
            schedule(Timer.FOREGROUND_REDIAL, now + CallConstants.FOREGROUND_REDIAL_MS)
        }
        return true
    }

    /**
     * The caller ended the ring [ringId]. A generic ring that waits for its offer ends once every id it holds is cancelled; one that
     * is fetching, ringing or over is left to the offer and the lane's `end`, except that a fetch whose answered callers have all
     * given up, while another rings on, rings again. A held offer of that ring is missed. The id is kept: its wake, should it come
     * late, rings nothing, and neither does its offer.
     */
    private suspend fun ringCancelled(ringId: Long): Boolean {
        heldOffer?.takeIf { it.ringId == ringId }?.let { held ->
            heldOffer = null
            cancel(Timer.OFFER_HOLD)
            fileOffer(held.peer, held.offer, CallOutcome.MISSED, notify = true)
        }
        rings.cancel(ringId)
        val ring = rings.up ?: return false
        if (!ring.ringIds.remove(ringId)) return false
        if (ring.ringIds.isNotEmpty()) {
            followOpenWakes(ring)
            return false
        }
        if (current != null || (phase != CallPhase.PENDING_UNLOCK && phase != CallPhase.UNLOCKING)) return false
        finishPushRing(CallOutcome.MISSED, notify = true, remember = true)
        return true
    }

    /** A ring that waits for Answer or the PIN lasts as long as the latest of its callers may still call. */
    private fun followOpenWakes(ring: PushRing) {
        // Nobody the Answer was given to calls any more: who rings on is answered anew. A claimed ring's answer is its group call's.
        val withdrawn = !ring.claimed && ring.consent.answered && ring.ringIds.none(ring::answeredFor)
        if (withdrawn) ring.consent.withdraw()
        // A fetch sounds nothing, so a withdrawn one goes back to ringing
        if (phase == CallPhase.FETCHING && !withdrawn) return
        val next = if (withdrawn) CallPhase.PENDING_UNLOCK else phase
        enter(next, ring.deadlineMs?.let { deadlineOf(it, ring.consent) })
    }

    /**
     * A ring's frame was read and rings nothing of its own. A ring that a group call claimed stays that call's. [missed]: it was a real
     * caller's, so the ring it started says so, and a wake that is still to come rings until its deadline does.
     */
    private fun ringRead(ringId: Long, missed: Boolean): Boolean {
        if (missed && rings.up?.holds(ringId) != true) return false
        rings.read(ringId)
        // While the call is being fetched the screen says that it ended
        return rings.up?.claimed != true && endWaitingRing(ringId, notify = missed && phase != CallPhase.FETCHING)
    }

    // a group call's ring wake

    override suspend fun claim(ringId: Long): GenericRingPort.Ring? = mutex.withLock { rings.claim(ringId) }

    override suspend fun besideStart(): GenericRingPort.Ring? = mutex.withLock { rings.besideStart() }

    override suspend fun look(ring: GenericRingPort.Ring): GenericRing = mutex.withLock {
        if (noticeKeyguard()) settle()
        if (ring === rings.up && (ring as PushRing).claimed && phase == CallPhase.FETCHING) {
            val until = now() + CallConstants.CLAIM_HOLD_MS
            if ((phaseDeadlineMs ?: 0) < until) enter(CallPhase.FETCHING, until)
        }
        rings.standing(ring as PushRing, phase)
    }

    /** Nothing is remembered: the ring was no offer's, so an offer that drains later is not filed by it and has a notice of its own. */
    private fun groupRingSettled(ring: PushRing, settled: CallEvent.GroupRingSettled): Boolean {
        val seen = settled.seen
        val stands = when (ring.end) {
            null -> rings.standing(ring, phase) == seen
            GenericRing.TAKEN -> false
            // Consent counts only while it holds: not after a lock, and not beside another call
            else -> !seen.isUp && (seen != GenericRing.CONSENTED || (ring.end == GenericRing.CONSENTED && phase.isIdle))
        }
        if (!stands) return false
        if (ring === rings.up) finishPushRing(CallOutcome.MISSED, notify = false, remember = false)
        ring.end = if (settled.over) GenericRing.NONE else GenericRing.TAKEN
        // A caller given up on before this keeps the outcome they got then
        ring.wakes.filter { it.ringId !in ring.givenUp }.forEach { rings.forget(it.ringId) }
        if (settled.over) {
            if ((seen == GenericRing.ANSWERED || seen == GenericRing.ASKED) && !settled.endSeen) ended = ended?.copy(failure = CallFailure.GROUP_CALL_UNAVAILABLE)
            return true
        }
        // One that held a second wake speaks for that caller too
        if (ring.noticeStands && ring.wakes.size == 1) emit(CallEffect.ClearMissedCall)
        if (phase == CallPhase.ENDED && rings.ended === ring && endedRecord == null) {
            // The group call goes on in its own window, so this one closes and does not say that the call ended
            ended = null
            enter(CallPhase.IDLE, null)
            handOver = settled.joins?.let(::GroupHandOver)
        }
        return true
    }

    /** The frame of [ringId] does not ring. The ring it started ends with it, unless another of its callers still calls or a group call has it. */
    private fun endWaitingRing(ringId: Long?, notify: Boolean = false, outcome: CallOutcome = CallOutcome.MISSED): Boolean {
        if (ringId == null) return false
        val ring = rings.up?.takeIf { it.holds(ringId) } ?: return false
        if (ring.ringIds.remove(ringId)) rings.settle(ringId)
        if (ring.claimed) return false
        if (ring.ringIds.isNotEmpty()) {
            followOpenWakes(ring)
            return false
        }
        finishPushRing(outcome, notify = notify, remember = false)
        if (ring.end != GenericRing.CONSENTED) ring.end = GenericRing.TAKEN
        return true
    }

    private fun sessionOpened(): Boolean {
        val record = current
        // The user unlocked the app itself: a ring held through the lock rings again, named or not by the predicate.
        if (phase == CallPhase.PENDING_UNLOCK && record != null) enter(CallPhase.RINGING, deadlineOf(record))
        return true
    }

    private fun authenticated(): Boolean {
        val record = current
        if (record != null && record.refreshDue && phase in RENEGOTIABLE) {
            // The TURN refresh that failed for want of an authenticated socket goes out as soon as there is one
            requestRefresh(record)
            return true
        }
        if (phase != CallPhase.FETCHING) return false
        enter(CallPhase.FETCHING, now() + CallConstants.FETCH_WAIT_MS)
        return true
    }

    private suspend fun sessionClosed(): Boolean {
        val released = heldOffer != null
        releaseHeldOffer()
        dropFiledOffers()
        takeBack()
        val record = current
        return when {
            phase == CallPhase.RINGING && record != null -> {
                // A call that only rings does not hold the keys: the decoded offer stays in memory.
                enter(CallPhase.PENDING_UNLOCK, deadlineOf(record))
                true
            }
            phase == CallPhase.FETCHING -> {
                // The generic ring goes on to its own deadline.
                enter(CallPhase.PENDING_UNLOCK, rings.up?.deadlineMs ?: now())
                true
            }
            phase.isEngaged && record != null -> {
                // The close waits for an engaged call; when it runs anyway (a logout), no signal can go out.
                endCall(record, failedOutcome(record), reason = null, send = null)
            }
            else -> released
        }
    }

    private fun appLocked(): Boolean {
        dropFiledOffers()
        takeBack(appLock = true)
        // The PIN that opened the app for that answer does not count for the next one
        rings.ended?.takeIf { it.end == GenericRing.CONSENTED }?.end = GenericRing.MISSED
        return current != null || waiting != null || rings.up != null
    }

    /**
     * A keyguard that locked since the last look takes back the name an earlier PIN gave. Android says nothing when it locks some time
     * after the screen went off, so every event and timer looks. True when it just locked.
     */
    private fun noticeKeyguard(): Boolean {
        val locked = environment.keyguardLocked()
        val justLocked = locked && !keyguardWasLocked
        keyguardWasLocked = locked
        if (justLocked) takeBack()
        return justLocked
    }

    private suspend fun effectFinished(failedLog: CallLogEntry?): Boolean {
        if (owedEffects > 0) owedEffects--
        if (owedEffects == 0) cancel(Timer.FINISH)
        // A log write that failed waits for the next flush, once
        if (failedLog != null && requeuedLogs.add(failedLog.callId to failedLog.outcome)) enqueueOrWrite(PendingWrite.Log(failedLog))
        return true
    }

    // signalling

    private suspend fun signalReceived(peer: CallPeer, signal: CallSignal, ageMs: Long, ringId: Long? = null): Boolean {
        // A signal is decoded with the keys open; one that races the close is dropped.
        if (!environment.keysOpen()) return false
        // Noted before the call is told apart: a second entry of one call has a wake of its own, which rings nothing
        val ringEnd = if (signal is CallSignal.Offer) ringId?.let(rings::read) else null
        heldOffer?.takeIf { it.offer.callId == signal.callId }?.let { return heldOfferSignal(it, peer, signal) }
        filedOffers[peer.conversationId]?.takeIf { it.offer.callId == signal.callId && it.peer.isSame(peer) }?.let { filedOfferSignal(it, signal) }
        val held = listOfNotNull(current, waiting).firstOrNull { it.callId == signal.callId }
        if (held != null) {
            if (!held.peer.isSame(peer) || !held.inboundSeqs.add(signal.seq)) return false
            if (signal is CallSignal.Ice) keepCallerIce(held, signal)
            return if (held === waiting) waitingSignal(held, signal) else callSignal(held, signal)
        }
        val mark = try {
            callSeen.lookup(signal.callId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "call_seen lookup failed; the signal is dropped")
            return false
        }
        return when (signal) {
            is CallSignal.Offer -> newOffer(peer, signal, ageMs.coerceAtLeast(0), mark, ringId, ringEnd)
            is CallSignal.End -> if (mark == null) {
                markSeen(signal.callId, ended = true)
                // A glare end is no missed call: its sender lost and is answering our call. Nor is an end from elsewhere: another device of ours took the call.
                if (signal.reason != CallEndReason.GLARE && signal.reason != CallEndReason.ELSEWHERE) rememberEndedBeforeOffer(signal.callId)
                true
            } else {
                false
            }
            else -> false
        }
    }

    private suspend fun newOffer(peer: CallPeer, offer: CallSignal.Offer, ageMs: Long, mark: CallSeenMark?, ringId: Long?, ringEnd: RingFact.Settled?): Boolean {
        val now = now()
        releaseHeldOffer()
        val endedFirst = mark == CallSeenMark.ENDED && endedBeforeOffer.remove(offer.callId) != null
        if (mark != null && !endedFirst) {
            endWaitingRing(ringId)
            return false
        }

        val over = endedFirst || ringEnd?.cancelled == true
        // The Answer to a ring that is a group call's says nothing of this offer
        val answered = current == null && rings.up?.takeIf { !it.claimed && it.answeredFor(ringId) }?.consent?.answered == true
        val callingThem = current?.peer?.isSame(peer) == true && (phase == CallPhase.PREPARING || phase == CallPhase.OFFERED)
        // Asked ahead of how the ring ended here: declined on another device it is filed as declined, not as missed
        if (declinedElsewhere[offer.callId]?.conversationId == peer.conversationId) {
            declinedElsewhere.remove(offer.callId)
            if (answered) {
                keep(offer.callId, peer.conversationId)
            } else if (!callingThem) {
                return fileDeclinedElsewhere(peer, offer, ageMs, ringId, over)
            }
        }
        ringEnd?.outcome?.let { outcome ->
            rings.explain(ringId)
            // Our call back to that very caller: where their id wins, the two offers are a glare all the same, and theirs is answered
            if (over || !CallFreshness.isFresh(ageMs) || !yieldsTo(peer, offer)) {
                if (!over && CallFreshness.isFresh(ageMs)) {
                    file(HeldOffer(peer, offer, CallFreshness.ringDeadline(now, ageMs), ringId).apply { seqs.add(offer.seq) })
                }
                // A Decline taken before the call was known is told now that it is
                if (!over && outcome == CallOutcome.DECLINED) tellDeclined(peer, offer.callId, ageMs)
                fileOffer(peer, offer, outcome, notify = false)
                return true
            }
        }
        if (over || !CallFreshness.isFresh(ageMs, answered)) return fileUnrungOffer(peer, offer, ringId).also { rings.explain(ringId) }
        val deadline = CallFreshness.ringDeadline(now, ageMs)
        if (phase.isIdle && ageMs >= CallConstants.QUEUED_OFFER_MIN_AGE_MS && !environment.otherCallEngaged()) {
            holdOffer(peer, offer, deadline, now, ringId)
            return true
        }
        return freshOffer(peer, offer, deadline, ringId)
    }

    /** The offer of a call declined on another device of ours: filed as declined with no ring, and the ring its wake started ends. */
    private suspend fun fileDeclinedElsewhere(peer: CallPeer, offer: CallSignal.Offer, ageMs: Long, ringId: Long?, over: Boolean): Boolean {
        rings.explain(ringId)
        if (!over && CallFreshness.isFresh(ageMs)) file(HeldOffer(peer, offer, CallFreshness.ringDeadline(now(), ageMs), ringId).apply { seqs.add(offer.seq) })
        endWaitingRing(ringId, outcome = CallOutcome.DECLINED)
        return fileOffer(peer, offer, CallOutcome.DECLINED, notify = false)
    }

    /** We are calling [peer], and their [offer] wins over ours. */
    private fun yieldsTo(peer: CallPeer, offer: CallSignal.Offer): Boolean {
        val ours = current?.takeIf { phase == CallPhase.PREPARING || phase == CallPhase.OFFERED } ?: return false
        return ours.peer.isSame(peer) && !ours.callId.winsGlareAgainst(offer.callId)
    }

    private suspend fun fileUnrungOffer(peer: CallPeer, offer: CallSignal.Offer, ringId: Long?): Boolean {
        // The generic ring of a push wake has no offer yet: its own one, stale or ended and drained over a live socket, ends it at once.
        // In FETCHING the screen says "Call ended" instead of a notification.
        val fetching = phase == CallPhase.FETCHING
        val ringOver = endWaitingRing(ringId)
        fileOffer(peer, offer, CallOutcome.MISSED, notify = !(fetching && ringOver))
        return true
    }

    private suspend fun holdOffer(peer: CallPeer, offer: CallSignal.Offer, deadline: Long, now: Long, ringId: Long?) {
        heldOffer = HeldOffer(peer, offer, deadline, ringId).apply { seqs.add(offer.seq) }
        markSeen(offer.callId, ended = false)
        enqueueOrWrite(PendingWrite.Log(CallLogEntry(offer.callId, peer.conversationId, CallDirection.INCOMING, offer.media, CallOutcome.MISSED, connected = false)))
        schedule(Timer.OFFER_HOLD, minOf(now + CallConstants.QUEUED_OFFER_HOLD_MS, deadline))
    }

    private suspend fun heldOfferSignal(held: HeldOffer, peer: CallPeer, signal: CallSignal): Boolean {
        if (!held.peer.isSame(peer) || !held.seqs.add(signal.seq)) return false
        if (signal !is CallSignal.End) {
            held.signals.add(signal)
            return true
        }
        heldOffer = null
        cancel(Timer.OFFER_HOLD)
        if (signal.reason == CallEndReason.ELSEWHERE) {
            markSeen(held.offer.callId, ended = true)
            dropLog(held.offer.callId)
        } else {
            fileOffer(held.peer, held.offer, CallOutcome.MISSED, notify = true)
        }
        return true
    }

    /** Candidates wait with a filed offer, and its caller's `end` drops it. */
    private fun filedOfferSignal(filed: HeldOffer, signal: CallSignal) {
        when (signal) {
            is CallSignal.End -> filedOffers.remove(filed.peer.conversationId)
            is CallSignal.Ice -> if (filed.seqs.add(signal.seq) && filed.signals.size < MAX_BUFFERED_ICE) filed.signals.add(signal)
            else -> Unit
        }
    }

    /** Keeps [held], latest last. Nothing is kept on a locked app: no offer and no link stays over a lock. */
    private fun file(held: HeldOffer) {
        if (!environment.sessionUsable()) return
        filedOffers.remove(held.peer.conversationId)
        filedOffers[held.peer.conversationId] = held
        if (filedOffers.size > MAX_FILED_OFFERS) filedOffers.remove(filedOffers.keys.first())
        armFiledOffers()
    }

    private fun dropFiledOffers() {
        filedOffers.clear()
        cancel(Timer.FILED_OFFER)
    }

    /** [record] is declined before any answer of ours: its offer and the caller's candidates are filed [until] their ring is over. */
    private fun fileDeclined(record: CallRecord, until: Long = deadlineOf(record)) {
        val sdp = record.offerSdp ?: return
        val seq = record.offerSeq ?: return
        if (now() >= until) return
        val offer = CallSignal.Offer(record.callId, seq, record.requestedMedia, sdp)
        file(
            HeldOffer(record.peer, offer, until, ringId = null).apply {
                seqs.add(seq)
                record.callerIce.forEach { ice ->
                    seqs.add(ice.seq)
                    signals.add(ice)
                }
            },
        )
    }

    /** Forgets the filed offers whose rings are over, and waits for the next one. */
    private fun armFiledOffers() {
        val now = now()
        filedOffers.values.removeAll { it.deadline <= now }
        filedOffers.values.minOfOrNull { it.deadline }?.let { schedule(Timer.FILED_OFFER, it) }
    }

    /** Rings the held offer as a fresh one would, then lets it take the signals that came while it waited. */
    private suspend fun releaseHeldOffer() {
        val held = heldOffer ?: return
        heldOffer = null
        cancel(Timer.OFFER_HOLD)
        freshOffer(held.peer, held.offer, held.deadline, held.ringId)
        held.signals.forEach { signalReceived(held.peer, it, 0) }
    }

    private suspend fun freshOffer(peer: CallPeer, offer: CallSignal.Offer, deadline: Long, ringId: Long?): Boolean {
        val record = current
        val now = now()
        if (phase.isIdle) {
            // A group call holds the device. Nothing goes out: an answer of any kind would tell the caller that the person is on a call
            if (environment.otherCallEngaged()) return fileOffer(peer, offer, CallOutcome.MISSED, notify = true)
            if (!ringSpam.admit(peer.conversationId, now)) return fileOffer(peer, offer, CallOutcome.MISSED, notify = false)
            ringNew(peer, offer, deadline)
            return true
        }
        if (record == null) {
            if (phase != CallPhase.PENDING_UNLOCK && phase != CallPhase.UNLOCKING && phase != CallPhase.FETCHING) return false
            // The push-woken ring had no offer: the first fresh one is the call that rang.
            if (!ringSpam.admit(peer.conversationId, now)) {
                fileOffer(peer, offer, CallOutcome.MISSED, notify = false)
                endWaitingRing(ringId)
                return true
            }
            val adopted = incoming(peer, offer, deadline)
            rings.adopt()?.let { ring ->
                adopted.consent = ring.consent
                // The Answer is for the ring it was given to
                if (!ring.answeredFor(ringId)) adopted.consent.withdraw()
                // A ring known to be a group call's was confirmed for that call
                if (ring.claimed) adopted.consent.addressConfirmed = false
            }
            cancel(Timer.FOREGROUND_REDIAL)
            adopt(adopted)
            enter(if (phase == CallPhase.UNLOCKING && adopted.consent.answered) CallPhase.UNLOCKING else CallPhase.RINGING, deadlineOf(adopted))
            if (phase == CallPhase.RINGING) answerAfterPin(adopted)
            return true
        }
        if (record.peer.isSame(peer)) return offerFromCurrentPeer(record, peer, offer, deadline)
        // Their newer call takes the place of a kept offer of this chat
        filedOffers.remove(peer.conversationId)
        if (!ringSpam.admit(peer.conversationId, now)) return fileOffer(peer, offer, CallOutcome.MISSED, notify = false)
        // A waiting caller who calls again supersedes its own waiting ring, silently.
        waiting?.takeIf { it.peer.isSame(peer) }?.let { endWaiting(it, CallOutcome.MISSED, notify = false) }
        if (waiting != null) return fileOffer(peer, offer, CallOutcome.MISSED, notify = true)
        val call = incoming(peer, offer, deadline)
        waiting = call
        markSeen(call.callId, ended = false)
        log(call, CallOutcome.IN_PROGRESS)
        schedule(Timer.WAITING, deadline)
        return true
    }

    private suspend fun offerFromCurrentPeer(record: CallRecord, peer: CallPeer, offer: CallSignal.Offer, deadline: Long): Boolean = when (phase) {
        CallPhase.PREPARING, CallPhase.OFFERED -> glare(record, peer, offer, deadline)
        CallPhase.RINGING, CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING -> {
            if (!ringSpam.admit(peer.conversationId, now())) {
                fileOffer(peer, offer, CallOutcome.MISSED, notify = false)
            } else {
                // The peer called again: the first ring is superseded, silently, since nothing goes out before accept.
                val phaseBefore = phase
                endCall(record, CallOutcome.MISSED, reason = null, send = null, promoteWaiting = false)
                val replacement = incoming(peer, offer, deadline)
                adopt(replacement)
                enter(phaseBefore, deadline)
                true
            }
        }
        CallPhase.ACCEPTING, CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING -> {
            // The peer lost its call state: the old call fails, and the new one rings.
            endCall(record, failedOutcome(record), CallEndReason.FAILED, send = CallEndReason.FAILED, promoteWaiting = false)
            ringNew(peer, offer, deadline)
            true
        }
        else -> false
    }

    /** Simultaneous offers: the lower `call_id` wins on both devices. */
    private suspend fun glare(ours: CallRecord, peer: CallPeer, offer: CallSignal.Offer, deadline: Long): Boolean {
        if (ours.callId.winsGlareAgainst(offer.callId)) {
            // The winner keeps its call, drops the other offer without a ring and sends nothing.
            markSeen(offer.callId, ended = true)
            return false
        }
        if (ours.offerMayBeQueued) send(ours, CallSignal.End(ours.callId, ours.nextSeq(), CallEndReason.GLARE))
        if (ours.mediaStarted) emit(CallEffect.CloseMedia(ours.callId))
        markSeen(ours.callId, ended = true)
        if (ours.logged) dropLog(ours.callId)

        // The loser answers at once, with only what its own user chose: that choice was the consent.
        // The camera stays as that user last set it; the peer's offer never turns it on.
        val call = incoming(peer, offer, deadline).apply {
            val local = ours.requestedMedia.coerceAtMost(offer.media)
            localMedia = local
            desiredMedia = local
            cameraEnabled = local == CallMedia.VIDEO && ours.cameraEnabled
            consent = ours.consent
            addressAccepted = ours.addressAccepted
            grant = ours.grant
            grantToken = ours.grantToken
            mintedUsernames += ours.mintedUsernames
        }
        adopt(call)
        enter(CallPhase.ACCEPTING, acceptingDeadline(call))
        call.grant?.let { createAnswer(call, it) }
        return true
    }

    private suspend fun waitingSignal(call: CallRecord, signal: CallSignal): Boolean = when (signal) {
        is CallSignal.End -> {
            val elsewhere = signal.reason == CallEndReason.ELSEWHERE
            endWaiting(call, CallOutcome.MISSED, notify = !elsewhere, logged = !elsewhere)
            true
        }
        is CallSignal.Ice -> {
            bufferRemoteIce(call, signal)
            true
        }
        else -> false
    }

    private suspend fun callSignal(record: CallRecord, signal: CallSignal): Boolean = when (signal) {
        is CallSignal.Offer -> false
        is CallSignal.Answer -> answer(record, signal)
        is CallSignal.Ice -> remoteIce(record, signal)
        is CallSignal.Renegotiate -> renegotiate(record, signal)
        is CallSignal.End -> {
            val ringing = phase == CallPhase.RINGING || phase == CallPhase.PENDING_UNLOCK || phase == CallPhase.UNLOCKING
            val elsewhere = signal.reason == CallEndReason.ELSEWHERE
            endCall(record, remoteEndOutcome(record, signal.reason), signal.reason, send = null, notifyMissed = ringing && !elsewhere, logged = !elsewhere)
        }
        is CallSignal.ScreenShare -> if (phase.isEngaged && signal.seq > record.remoteScreenSeq) {
            record.remoteScreenSeq = signal.seq
            val changed = record.remoteScreenSharing != signal.sharing
            record.remoteScreenSharing = signal.sharing
            changed
        } else {
            false
        }
        is CallSignal.Ringing -> if (phase == CallPhase.OFFERED) {
            record.remoteRinging = true
            true
        } else {
            false
        }
    }

    private fun answer(record: CallRecord, answer: CallSignal.Answer): Boolean {
        if (phase == CallPhase.OFFERED && answer.rev == 1L) {
            record.remoteMedia = answer.media
            applyRemoteDescription(record, answer.sdp, CallEffect.ApplyAnswer(record.callId, answer.sdp))
            enter(CallPhase.CONNECTING, now() + CallConstants.CONNECT_TIMEOUT_MS)
            return true
        }
        val pending = record.pendingRenegotiation
        if (phase !in RENEGOTIABLE || pending == null || !pending.sent || pending.rev != answer.rev) return false
        record.pendingRenegotiation = null
        record.remoteMedia = answer.media
        record.localMedia = pending.media
        applyRemoteDescription(record, answer.sdp, CallEffect.ApplyAnswer(record.callId, answer.sdp))
        if (pending.reason == RenegotiationReason.ICE_RESTART) record.awaitingRestartConnected = true
        // The audio call became a video call: the camera turns on only now, with the video section negotiated
        if (pending.reason == RenegotiationReason.MEDIA && pending.media == CallMedia.VIDEO && record.cameraEnabled) {
            emit(CallEffect.SetCameraEnabled(record.callId, true))
        }
        if (pending.reason == RenegotiationReason.MEDIA && pending.media == CallMedia.VIDEO) {
            record.screenSourceAfterUpgrade?.let { source ->
                record.screenStarting = true
                emit(CallEffect.SetScreenShare(record.callId, source))
            }
            record.screenSourceAfterUpgrade = null
        }
        maybeRenegotiate(record)
        return true
    }

    private fun remoteIce(record: CallRecord, ice: CallSignal.Ice): Boolean {
        if (record.remoteDescriptionSet && ice.ufrag == record.remoteUfrag) {
            emit(CallEffect.AddRemoteCandidates(record.callId, ice.ufrag, ice.candidates, ice.complete))
        } else {
            bufferRemoteIce(record, ice)
        }
        return true
    }

    /** Perfect negotiation: the original callee is polite, the original caller impolite. */
    private fun renegotiate(record: CallRecord, renegotiation: CallSignal.Renegotiate): Boolean {
        if (phase !in RENEGOTIABLE || renegotiation.rev <= record.lastRemoteRev) return false
        val collision = (record.descriptionOp != null && record.descriptionKind == DescriptionKind.RENEGOTIATION) ||
            record.pendingRenegotiation?.sent == true
        // The impolite peer ignores it and waits for the answer to its own.
        if (collision && record.direction == CallDirection.OUTGOING) return false
        // The polite peer rolls back, answers, then sends its own again with a new rev.
        if (collision) {
            record.pendingRenegotiation?.apply {
                sent = false
                rev = null
            }
        }
        record.lastRemoteRev = renegotiation.rev
        record.remoteMedia = renegotiation.media
        if (renegotiation.reason == RenegotiationReason.ICE_RESTART) record.awaitingRestartConnected = true
        val op = startDescription(record, DescriptionKind.RENEGOTIATION_ANSWER)
        record.answeringRemoteRev = renegotiation.rev
        val media = record.localMedia ?: CallMedia.AUDIO
        applyRemoteDescription(record, renegotiation.sdp, CallEffect.AnswerRenegotiation(record.callId, op, renegotiation.sdp, media, rollback = collision))
        return true
    }

    // TURN and the relay

    private suspend fun iceServersGranted(token: Long, grant: IceServersGrant): Boolean {
        val record = current ?: return false
        when (token) {
            record.grantToken -> {
                record.grantToken = null
                if (grant.servers.isEmpty()) return failCall(record, CallFailure.UNAVAILABLE)
                takeGrant(record, grant)
                when (phase) {
                    CallPhase.PREPARING -> {
                        createOffer(record, grant)
                        enter(CallPhase.PREPARING, now() + CallConstants.CONTROL_REPLY_WAIT_MS)
                    }
                    CallPhase.ACCEPTING -> createAnswer(record, grant)
                    else -> Unit
                }
                return true
            }
            record.refreshToken -> {
                record.refreshToken = null
                if (grant.servers.isEmpty() || phase !in RENEGOTIABLE) return true
                record.refreshDue = false
                record.grant?.let { record.retiredUsernames += it.usernames }
                takeGrant(record, grant)
                emit(CallEffect.UpdateIceServers(record.callId, grant))
                record.needsIceRestart = true
                maybeRenegotiate(record)
                return true
            }
            else -> return false
        }
    }

    private suspend fun iceServersRefused(token: Long, failure: CallFailure): Boolean {
        val record = current ?: return false
        return when (token) {
            record.grantToken -> {
                record.grantToken = null
                failCall(record, failure)
            }
            // A failed refresh is tried again when the socket authenticates, while the call is engaged
            record.refreshToken -> {
                record.refreshToken = null
                if (phase in RENEGOTIABLE) record.refreshDue = true
                true
            }
            else -> false
        }
    }

    private fun relayAcked(callId: CallId, seq: Long): Boolean {
        val record = current?.takeIf { it.callId == callId } ?: return false
        if (phase != CallPhase.ACCEPTING || seq != record.answerSeq) return false
        enter(CallPhase.CONNECTING, now() + CallConstants.CONNECT_TIMEOUT_MS)
        return true
    }

    private suspend fun relayFailed(event: CallEvent.RelayFailed): Boolean {
        val record = current?.takeIf { it.callId == event.callId } ?: return false
        return when {
            phase == CallPhase.OFFERED && event.seq == record.offerSeq -> {
                val cancel = if (event.mayHaveBeenQueued) CallEndReason.CANCELLED else null
                endCall(record, CallOutcome.FAILED, cancel, event.failure, send = cancel)
            }
            phase == CallPhase.ACCEPTING && event.seq == record.answerSeq ->
                endCall(record, CallOutcome.FAILED, CallEndReason.FAILED, event.failure, send = CallEndReason.FAILED)
            else -> false
        }
    }

    // the media engine

    private suspend fun localDescriptionReady(callId: CallId, op: Long, sdp: String): Boolean {
        val record = current?.takeIf { it.callId == callId && it.descriptionOp == op } ?: return false
        val kind = record.descriptionKind
        record.descriptionOp = null
        record.descriptionKind = null
        if (sdp.isEmpty() || sdp.length > CallConstants.MAX_SDP_CHARS) return failCall(record, CallFailure.MEDIA)
        record.localUfrag = SdpUfrag.of(sdp)
        when (kind) {
            DescriptionKind.OFFER -> {
                val seq = record.nextSeq()
                record.offerSeq = seq
                record.offerMayBeQueued = true
                send(record, CallSignal.Offer(record.callId, seq, record.requestedMedia, sdp))
                enter(CallPhase.OFFERED, now() + CallConstants.CALLER_RING_TIMEOUT_MS)
            }
            DescriptionKind.ANSWER -> {
                val seq = record.nextSeq()
                record.answerSeq = seq
                // Kept for a decline only, and there is none past here
                record.callerIce.clear()
                send(record, CallSignal.Answer(record.callId, seq, 1L, record.localMedia ?: CallMedia.AUDIO, sdp), answersRing = true)
            }
            DescriptionKind.RENEGOTIATION -> {
                val pending = record.pendingRenegotiation ?: return true
                record.localRev += 1
                pending.rev = record.localRev
                pending.sent = true
                send(record, CallSignal.Renegotiate(record.callId, record.nextSeq(), record.localRev, pending.reason, pending.media, sdp))
            }
            DescriptionKind.RENEGOTIATION_ANSWER -> {
                val rev = record.answeringRemoteRev ?: return true
                record.answeringRemoteRev = null
                send(record, CallSignal.Answer(record.callId, record.nextSeq(), rev, record.localMedia ?: CallMedia.AUDIO, sdp))
                maybeRenegotiate(record)
            }
            null -> return false
        }
        flushLocalCandidates(record)
        return true
    }

    private fun localCandidates(event: CallEvent.LocalCandidates): Boolean {
        val record = current?.takeIf { it.callId == event.callId && it.mediaStarted } ?: return false
        return when {
            event.ufrag == record.localUfrag -> {
                sendCandidates(record, event.ufrag, event.candidates, event.complete)
                true
            }
            record.descriptionOp != null -> {
                record.localCandidateBuffer.addLast(event)
                if (record.localCandidateBuffer.size > MAX_BUFFERED_ICE) record.localCandidateBuffer.removeFirst()
                true
            }
            // A batch for a description that is no longer current is discarded.
            else -> false
        }
    }

    private suspend fun iceConnected(callId: CallId): Boolean {
        val record = current?.takeIf { it.callId == callId } ?: return false
        when (phase) {
            CallPhase.ACCEPTING, CallPhase.CONNECTING -> {
                if (phase == CallPhase.ACCEPTING && record.answerSeq == null) return false
                record.connected = true
                record.connectedAtMs = now()
                enter(CallPhase.ACTIVE, null)
                log(record, CallOutcome.IN_PROGRESS)
                completeRestart(record)
            }
            CallPhase.RECONNECTING -> {
                enter(CallPhase.ACTIVE, null)
                completeRestart(record)
            }
            CallPhase.ACTIVE -> {
                cancel(Timer.ICE_DISCONNECTED)
                if (record.awaitingRestartConnected) completeRestart(record)
            }
            else -> return false
        }
        return true
    }

    private fun iceDisconnected(callId: CallId): Boolean {
        current?.takeIf { it.callId == callId } ?: return false
        if (phase != CallPhase.ACTIVE) return false
        if (!timerJobs.containsKey(Timer.ICE_DISCONNECTED)) schedule(Timer.ICE_DISCONNECTED, now() + CallConstants.ICE_DISCONNECTED_RESTART_MS)
        return true
    }

    private suspend fun connectivityLost(callId: CallId): Boolean {
        val record = current?.takeIf { it.callId == callId } ?: return false
        if (phase != CallPhase.ACTIVE && phase != CallPhase.RECONNECTING) return false
        restartIce(record)
        return true
    }

    private suspend fun mediaFailed(callId: CallId): Boolean {
        val record = current?.takeIf { it.callId == callId && it.mediaStarted } ?: return false
        return failCall(record, CallFailure.MEDIA)
    }

    /**
     * An ICE restart for lost connectivity: `ACTIVE` moves to `RECONNECTING`. A restart
     * already under way absorbs the trigger; a fourth within 60 s gives up instead.
     */
    private suspend fun restartIce(record: CallRecord) {
        cancel(Timer.ICE_DISCONNECTED)
        val restartUnderWay = record.needsIceRestart || record.pendingRenegotiation?.reason == RenegotiationReason.ICE_RESTART
        if (!restartUnderWay) {
            val now = now()
            while (record.restartTimes.isNotEmpty() && now - record.restartTimes.first() >= CallConstants.RESTART_WINDOW_MS) {
                record.restartTimes.removeFirst()
            }
            if (record.restartTimes.size >= CallConstants.MAX_RESTARTS_IN_WINDOW) {
                failCall(record, CallFailure.MEDIA)
                return
            }
            record.restartTimes.addLast(now)
            record.needsIceRestart = true
        }
        if (phase == CallPhase.ACTIVE) enter(CallPhase.RECONNECTING, now() + CallConstants.RECONNECT_GIVE_UP_MS)
        maybeRenegotiate(record)
    }

    /** Starts our next renegotiation when none is in flight: a resend after a rollback, an ICE restart, then a media change. */
    private fun maybeRenegotiate(record: CallRecord) {
        if (phase !in RENEGOTIABLE || record.descriptionOp != null) return
        val pending = record.pendingRenegotiation
        if (pending != null) {
            if (!pending.sent) createRenegotiation(record, pending)
            return
        }
        val desired = record.desiredMedia ?: return
        val reason = when {
            record.needsIceRestart -> RenegotiationReason.ICE_RESTART
            desired != record.localMedia -> RenegotiationReason.MEDIA
            else -> return
        }
        record.needsIceRestart = false
        val next = PendingRenegotiation(reason, desired)
        record.pendingRenegotiation = next
        createRenegotiation(record, next)
    }

    private fun createRenegotiation(record: CallRecord, pending: PendingRenegotiation) {
        val op = startDescription(record, DescriptionKind.RENEGOTIATION)
        emit(CallEffect.CreateRenegotiation(record.callId, op, pending.reason, pending.media))
    }

    /** The engine starts with the camera as the user last set it, so a camera turned off before the grant never turns on. */
    private fun createOffer(record: CallRecord, grant: IceServersGrant) {
        val op = startDescription(record, DescriptionKind.OFFER)
        record.mediaStarted = true
        mediaOpen = true
        val camera = record.requestedMedia == CallMedia.VIDEO && record.cameraEnabled
        emit(CallEffect.CreateOffer(record.callId, op, record.requestedMedia, camera, grant))
    }

    private fun createAnswer(record: CallRecord, grant: IceServersGrant) {
        val offerSdp = record.offerSdp ?: return
        val media = record.localMedia ?: CallMedia.AUDIO
        val op = startDescription(record, DescriptionKind.ANSWER)
        record.mediaStarted = true
        mediaOpen = true
        val camera = media == CallMedia.VIDEO && record.cameraEnabled
        applyRemoteDescription(record, offerSdp, CallEffect.CreateAnswer(record.callId, op, offerSdp, media, camera, grant))
    }

    private fun startDescription(record: CallRecord, kind: DescriptionKind): Long {
        val op = ++lastOp
        record.descriptionOp = op
        record.descriptionKind = kind
        return op
    }

    /** Emits [effect], which sets [sdp] as the remote description, then the buffered candidates that belong to it. */
    private fun applyRemoteDescription(record: CallRecord, sdp: String, effect: CallEffect) {
        emit(effect)
        record.remoteDescriptionSet = true
        record.remoteUfrag = SdpUfrag.of(sdp)
        val buffered = record.remoteIceBuffer.toList()
        record.remoteIceBuffer.clear()
        buffered.filter { it.ufrag == record.remoteUfrag }.forEach {
            emit(CallEffect.AddRemoteCandidates(record.callId, it.ufrag, it.candidates, it.complete))
        }
    }

    /** The engine takes the candidates as they come, so a call that may still be declined keeps them as well. */
    private fun keepCallerIce(record: CallRecord, ice: CallSignal.Ice) {
        if (record.direction == CallDirection.INCOMING && record.answerSeq == null && record.callerIce.size < MAX_BUFFERED_ICE) record.callerIce.add(ice)
    }

    /** Remote candidates wait for the description they belong to; the oldest go first when too many wait. */
    private fun bufferRemoteIce(record: CallRecord, ice: CallSignal.Ice) {
        record.remoteIceBuffer.addLast(ice)
        if (record.remoteIceBuffer.size > MAX_BUFFERED_ICE) record.remoteIceBuffer.removeFirst()
    }

    private fun flushLocalCandidates(record: CallRecord) {
        val buffered = record.localCandidateBuffer.toList()
        record.localCandidateBuffer.clear()
        buffered.filter { it.ufrag == record.localUfrag }.forEach { sendCandidates(record, it.ufrag, it.candidates, it.complete) }
    }

    /** Sends [candidates] in batches of at most 16, with `complete` on the last. */
    private fun sendCandidates(record: CallRecord, ufrag: String, candidates: List<IceCandidate>, complete: Boolean) {
        val usable = candidates.filter { it.candidate.isNotEmpty() && it.candidate.length <= CallConstants.MAX_CANDIDATE_CHARS }
        val batches = usable.chunked(CallConstants.MAX_ICE_CANDIDATES)
        if (batches.isEmpty()) {
            if (complete) send(record, CallSignal.Ice(record.callId, record.nextSeq(), ufrag, emptyList(), complete = true))
            return
        }
        batches.forEachIndexed { index, batch ->
            send(record, CallSignal.Ice(record.callId, record.nextSeq(), ufrag, batch, complete && index == batches.lastIndex))
        }
    }

    private fun completeRestart(record: CallRecord) {
        record.awaitingRestartConnected = false
        emit(CallEffect.VerifyRelayOnly(record.callId))
        record.retiredUsernames.forEach { emit(CallEffect.ReleaseIceServers(it, record.peer.wireDid)) }
        record.mintedUsernames -= record.retiredUsernames
        record.retiredUsernames.clear()
    }

    /** A mailbox call proves its signals can be packed before it asks for TURN credentials; any other call asks at once. */
    private fun requestGrant(record: CallRecord) {
        val token = ++lastToken
        record.grantToken = token
        emit(if (record.peer.mailbox) CallEffect.CheckPack(token, record.peer) else CallEffect.RequestIceServers(token, record.peer.wireDid))
    }

    private suspend fun packChecked(token: Long, packed: Boolean): Boolean {
        val record = current?.takeIf { it.grantToken == token } ?: return false
        if (!packed) {
            record.grantToken = null
            return failCall(record, CallFailure.UNAVAILABLE)
        }
        emit(CallEffect.RequestIceServers(token, record.peer.wireDid))
        return true
    }

    private fun requestRefresh(record: CallRecord) {
        if (record.refreshToken != null) return
        record.refreshDue = false
        val token = ++lastToken
        record.refreshToken = token
        emit(CallEffect.RequestIceServers(token, record.peer.wireDid))
    }

    private fun takeGrant(record: CallRecord, grant: IceServersGrant) {
        record.grant = grant
        record.mintedUsernames += grant.usernames
        val lifetimeMs = grant.ttlSeconds * 1000
        val refreshInMs = lifetimeMs * CallConstants.TURN_REFRESH_AT_PERCENT / 100
        schedule(Timer.TURN_REFRESH, now() + refreshInMs)
    }

    // endings

    /** Ends the current call: a failure sends `end{failed}` unless nothing has gone out to the peer yet. */
    private suspend fun failCall(record: CallRecord, failure: CallFailure): Boolean {
        val nothingSent = phase == CallPhase.PREPARING ||
            phase == CallPhase.RINGING ||
            phase == CallPhase.PENDING_UNLOCK ||
            phase == CallPhase.UNLOCKING
        val send = if (nothingSent) null else CallEndReason.FAILED
        return endCall(record, failedOutcome(record), if (nothingSent) null else CallEndReason.FAILED, failure, send = send)
    }

    /**
     * Ends [record], the current call: sends `end{[send]}` while the keys are open, releases the
     * media and every TURN username, marks `call_seen` and files the log row. A call-waiting ring
     * then becomes the ringing call when [promoteWaiting].
     *
     * Whatever ends an incoming call before its answer has gone out, its caller is told nothing: [send] is dropped. So is the
     * `end` of a call that fails while the relay has not taken its answer; a hang-up of the person still goes out then.
     */
    private suspend fun endCall(
        record: CallRecord,
        outcome: CallOutcome,
        reason: CallEndReason?,
        failure: CallFailure? = null,
        send: CallEndReason?,
        notifyMissed: Boolean = false,
        promoteWaiting: Boolean = true,
        logged: Boolean = true,
    ): Boolean {
        val untold = record.direction == CallDirection.INCOMING &&
            (record.answerSeq == null || (phase == CallPhase.ACCEPTING && send == CallEndReason.FAILED))
        if (send != null && !untold) send(record, CallSignal.End(record.callId, record.nextSeq(), send))
        if (record.mediaStarted) emit(CallEffect.CloseMedia(record.callId))
        record.mintedUsernames.forEach { emit(CallEffect.ReleaseIceServers(it, record.peer.wireDid)) }
        record.mintedUsernames.clear()
        record.retiredUsernames.clear()
        markSeen(record.callId, ended = true)
        if (logged) log(record, outcome)
        if (notifyMissed && !record.peer.muted) emit(CallEffect.NotifyMissedCall(record.callId))
        cancel(Timer.ICE_DISCONNECTED)
        cancel(Timer.TURN_REFRESH)
        cancel(Timer.FOREGROUND_REDIAL)
        current = null
        record.consent.intent = AnswerIntent.NONE
        ended = CallEnded(outcome, reason, failure)
        endedRecord = record
        lingering += record
        record.forgetOffer()
        enter(CallPhase.ENDED, null)
        val next = waiting
        if (promoteWaiting && next != null) {
            waiting = null
            cancel(Timer.WAITING)
            current = next
            ended = null
            // A second caller whose Answer still waits for the PIN keeps the pad, unless the phone was unlocked and names them by now
            val waitsForPin = next.consent.intent == AnswerIntent.AWAITING_PIN
            val pad = waitsForPin && presentation(next) == CallPresentation.GENERIC
            if (waitsForPin && !pad) next.consent.intent = AnswerIntent.NONE
            enter(if (pad) CallPhase.UNLOCKING else CallPhase.RINGING, deadlineOf(next))
        }
        return true
    }

    /** Ends the second caller's ring. Nothing goes out: it was never answered. */
    private suspend fun endWaiting(call: CallRecord, outcome: CallOutcome, notify: Boolean, logged: Boolean = true) {
        markSeen(call.callId, ended = true)
        if (logged) log(call, outcome)
        if (notify && !call.peer.muted) emit(CallEffect.NotifyMissedCall(call.callId))
        waiting = null
        lingering += call
        call.forgetOffer()
        cancel(Timer.WAITING)
    }

    /** Ends a push-woken ring that holds no offer. [remember] keeps the outcome for the offer that drains later. */
    private fun finishPushRing(outcome: CallOutcome, notify: Boolean, remember: Boolean) {
        if (notify) emit(CallEffect.NotifyMissedCall())
        cancel(Timer.FOREGROUND_REDIAL)
        rings.finish(outcome, notify, remember)
        ended = CallEnded(outcome, reason = null, failure = null)
        endedRecord = null
        enter(CallPhase.ENDED, null)
    }

    /** Files an offer that does not ring: `call_seen` and the log, and the missed-call notification when [notify]. */
    private suspend fun fileOffer(peer: CallPeer, offer: CallSignal.Offer, outcome: CallOutcome, notify: Boolean): Boolean {
        markSeen(offer.callId, ended = true)
        enqueueOrWrite(PendingWrite.Log(CallLogEntry(offer.callId, peer.conversationId, CallDirection.INCOMING, offer.media, outcome, connected = false)))
        if (notify && !peer.muted) emit(CallEffect.NotifyMissedCall(offer.callId))
        return true
    }

    private fun failedOutcome(record: CallRecord): CallOutcome = if (record.connected) CallOutcome.ANSWERED else CallOutcome.FAILED

    private fun remoteEndOutcome(record: CallRecord, reason: CallEndReason): CallOutcome = when {
        record.connected -> CallOutcome.ANSWERED
        reason == CallEndReason.DECLINED -> CallOutcome.DECLINED
        reason == CallEndReason.BUSY -> CallOutcome.BUSY
        reason == CallEndReason.FAILED -> CallOutcome.FAILED
        record.direction == CallDirection.INCOMING -> CallOutcome.MISSED
        // The callee hung up before the media connected.
        else -> CallOutcome.DECLINED
    }

    // calls, phases and timers

    private suspend fun ringNew(peer: CallPeer, offer: CallSignal.Offer, deadline: Long) {
        adopt(incoming(peer, offer, deadline))
        enter(CallPhase.RINGING, deadline)
    }

    private fun incoming(peer: CallPeer, offer: CallSignal.Offer, deadline: Long): CallRecord = CallRecord(offer.callId, CallDirection.INCOMING, peer, offer.media).apply {
        offerSdp = offer.sdp
        ringDeadlineMs = deadline
        offerSeq = offer.seq
        inboundSeqs.add(offer.seq)
    }

    /** Makes [record] the current call, with its `call_seen` mark (incoming) and its in-progress log row. */
    private suspend fun adopt(record: CallRecord) {
        current = record
        ended = null
        // A newer call of that chat: the filed offer is not the one its caller rings with
        filedOffers.remove(record.peer.conversationId)
        if (record.direction == CallDirection.INCOMING) markSeen(record.callId, ended = false)
        log(record, CallOutcome.IN_PROGRESS)
    }

    private fun startFetching() {
        cancel(Timer.FOREGROUND_REDIAL)
        val tor = environment.usesTor()
        rings.up?.consent?.takeIf { it.answered }?.intent = if (tor) AnswerIntent.AWAITING_ADDRESS else AnswerIntent.ANSWERING
        enter(CallPhase.FETCHING, now() + if (tor) CallConstants.FETCH_WAIT_TOR_MS else CallConstants.FETCH_WAIT_MS)
        emit(CallEffect.FetchCallLane)
    }

    /** Once Answer was tapped the PIN and the offer may take as long as the caller rings, past the [ringDeadlineMs] of this phone. */
    private fun deadlineOf(ringDeadlineMs: Long, consent: Consent): Long = if (consent.answered) ringDeadlineMs + ANSWERED_EXTRA_MS else ringDeadlineMs

    private fun deadlineOf(record: CallRecord): Long = if (record.waitedFor) record.ringDeadlineMs + ANSWERED_EXTRA_MS else deadlineOf(record.ringDeadlineMs, record.consent)

    private fun acceptingDeadline(record: CallRecord): Long = maxOf(record.ringDeadlineMs, now()) + ANSWERED_EXTRA_MS

    private fun enter(next: CallPhase, deadlineMs: Long?) {
        phase = next
        handOver = null
        phaseDeadlineMs = deadlineMs
        if (deadlineMs == null) cancel(Timer.PHASE) else schedule(Timer.PHASE, deadlineMs)
    }

    private suspend fun phaseDeadline() {
        val record = current
        when (phase) {
            CallPhase.PREPARING -> if (record != null) failCall(record, if (record.grant == null) CallFailure.NO_REPLY else CallFailure.MEDIA)
            CallPhase.OFFERED -> if (record != null) endCall(record, CallOutcome.MISSED, CallEndReason.TIMEOUT, send = CallEndReason.TIMEOUT)
            CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING, CallPhase.RINGING -> missRing()
            CallPhase.FETCHING -> fetchRanOut()
            CallPhase.ACCEPTING -> if (record != null) failCall(record, CallFailure.NO_REPLY)
            CallPhase.CONNECTING, CallPhase.RECONNECTING -> if (record != null) failCall(record, CallFailure.MEDIA)
            CallPhase.IDLE, CallPhase.ACTIVE, CallPhase.ENDED -> Unit
        }
    }

    /**
     * The offer did not come in time. The person is told, since the screen says it only while they look at it, unless a group call has
     * the ring and says it itself. A caller who rang since the Answer has not had their time, and rings on for an Answer of their own.
     */
    private fun fetchRanOut() {
        if (ringOnForOthers(CallOutcome.MISSED)) {
            emit(CallEffect.NotifyMissedCall())
        } else {
            finishPushRing(CallOutcome.MISSED, notify = rings.up?.claimed != true, remember = true)
        }
    }

    /** Ends the callers the Answer was given to as [outcome] and rings on for who rang since; false when nobody is left to ring. */
    private fun ringOnForOthers(outcome: CallOutcome): Boolean {
        val ring = rings.up ?: return false
        if (!rings.giveUpAnswered(outcome, now())) return false
        ring.consent.withdraw()
        enter(CallPhase.PENDING_UNLOCK, ring.deadlineMs)
        return true
    }

    /** The ring is missed, and nothing goes to the caller, who rings on to their own timeout. */
    private suspend fun missRing() {
        val record = current
        if (record == null) {
            finishPushRing(CallOutcome.MISSED, notify = true, remember = true)
        } else {
            endCall(record, CallOutcome.MISSED, reason = null, send = null, notifyMissed = true)
        }
    }

    /** The system ended the call for another one. A ring was not refused by the person, so its caller is told nothing. */
    private suspend fun systemEnded(): Boolean = when (phase) {
        CallPhase.PENDING_UNLOCK, CallPhase.UNLOCKING, CallPhase.FETCHING, CallPhase.RINGING -> {
            // An Answer that was under way goes with the ring, so that no group call joins on it
            consentInPlay()?.intent = AnswerIntent.NONE
            missRing()
            true
        }
        else -> hangUp(byThePerson = false)
    }

    private suspend fun onTimer(timer: Timer) {
        when (timer) {
            Timer.PHASE -> phaseDeadline()
            Timer.WAITING -> waiting?.let { endWaiting(it, CallOutcome.MISSED, notify = true) }
            Timer.ICE_DISCONNECTED -> current?.takeIf { phase == CallPhase.ACTIVE }?.let { restartIce(it) }
            Timer.TURN_REFRESH -> current?.takeIf { phase in RENEGOTIABLE && it.refreshToken == null }?.let(::requestRefresh)
            Timer.FINISH -> owedEffects = 0
            Timer.OFFER_HOLD -> releaseHeldOffer()
            Timer.FILED_OFFER -> armFiledOffers()
            Timer.FOREGROUND_REDIAL -> if (phase == CallPhase.PENDING_UNLOCK && current == null) emit(CallEffect.FetchCallLane)
        }
    }

    private fun schedule(timer: Timer, atMs: Long) {
        cancel(timer)
        val generation = timerGenerations.getOrDefault(timer, 0L)
        timerJobs[timer] = scope.launch {
            while (true) {
                val left = atMs - now()
                if (left <= 0) break
                delay(minOf(left, TIMER_RECHECK_MS))
            }
            mutex.withLock {
                if (timerGenerations.getOrDefault(timer, 0L) != generation) return@withLock
                timerJobs.remove(timer)
                flushPendingWrites()
                noticeKeyguard()
                onTimer(timer)
                settle()
            }
        }
    }

    private fun cancel(timer: Timer) {
        timerGenerations[timer] = timerGenerations.getOrDefault(timer, 0L) + 1
        timerJobs.remove(timer)?.cancel()
    }

    // persistence and output

    private fun send(record: CallRecord, signal: CallSignal, answersRing: Boolean = false) {
        if (environment.keysOpen()) emit(CallEffect.SendSignal(record.peer, signal, answersRing, record.connected))
    }

    private suspend fun markSeen(callId: CallId, ended: Boolean) = enqueueOrWrite(PendingWrite.Seen(callId, ended))

    private suspend fun log(record: CallRecord, outcome: CallOutcome) {
        record.logged = true
        enqueueOrWrite(PendingWrite.Log(CallLogEntry(record.callId, record.peer.conversationId, record.direction, record.requestedMedia, outcome, record.connected)))
    }

    private suspend fun dropLog(callId: CallId) = enqueueOrWrite(PendingWrite.DropLog(callId))

    private suspend fun enqueueOrWrite(write: PendingWrite) {
        if (environment.keysOpen() && pendingWrites.isEmpty()) {
            write(write)
        } else {
            pendingWrites.addLast(write)
            if (pendingWrites.size > MAX_PENDING_WRITES) pendingWrites.removeFirst()
            flushPendingWrites()
        }
    }

    private suspend fun flushPendingWrites() {
        while (pendingWrites.isNotEmpty() && environment.keysOpen()) write(pendingWrites.removeFirst())
    }

    private suspend fun write(write: PendingWrite) {
        when (write) {
            is PendingWrite.Seen -> try {
                callSeen.record(write.callId, write.ended)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "call_seen write failed")
            }
            is PendingWrite.Log -> emit(CallEffect.LogCall(write.entry))
            is PendingWrite.DropLog -> emit(CallEffect.DropCallLog(write.callId))
        }
    }

    private fun rememberEndedBeforeOffer(callId: CallId) {
        val now = now()
        endedBeforeOffer.entries.removeAll { (_, at) -> now - at > CallConstants.OFFER_TTL_MS }
        endedBeforeOffer[callId] = now
        if (endedBeforeOffer.size > MAX_ENDED_BEFORE_OFFER) endedBeforeOffer.remove(endedBeforeOffer.keys.first())
    }

    private fun rememberDeclinedElsewhere(callId: CallId, conversationId: String) {
        val now = now()
        declinedElsewhere.entries.removeAll { (_, word) -> now - word.atMs > CallConstants.OFFER_TTL_MS }
        declinedElsewhere[callId] = Declined(conversationId, now)
        if (declinedElsewhere.size > MAX_ENDED_BEFORE_OFFER) declinedElsewhere.remove(declinedElsewhere.keys.first())
    }

    private fun emit(effect: CallEffect) {
        if (effect.owesResult()) {
            owedEffects++
            if (!timerJobs.containsKey(Timer.FINISH)) schedule(Timer.FINISH, now() + FINISH_HOLD_MAX_MS)
        }
        effectChannel.trySend(effect)
    }

    private fun CallEffect.owesResult(): Boolean = this is CallEffect.SendSignal || this is CallEffect.ReleaseIceServers || this is CallEffect.LogCall || this is CallEffect.DropCallLog

    private fun settle() {
        if (owedEffects == 0) lingering.clear()
        // Whatever ended the call, no link outlives it
        if (phase.isIdle && mediaOpen) {
            mediaOpen = false
            emit(CallEffect.ReleaseMedia)
        }
        mutableState.value = CallState(
            phase = phase,
            call = current?.let(::view),
            waiting = waiting?.let(::view),
            ended = ended.takeIf { phase == CallPhase.ENDED },
            endedCall = endedRecord.takeIf { phase == CallPhase.ENDED }?.let(::view),
            pinRequested = consentInPlay()?.intent == AnswerIntent.AWAITING_PIN,
            asksAddress = consentInPlay()?.intent == AnswerIntent.AWAITING_ADDRESS,
            waitingIntent = waiting?.consent?.intent ?: AnswerIntent.NONE,
            finishing = owedEffects > 0,
            linkHolds = LinkHolds(((listOfNotNull(current, waiting) + lingering).map { it.peer } + filedOffers.values.map { it.peer }).filter { it.mailbox }.mapTo(HashSet()) { it.wireDid }),
            livePeers = LivePeers(listOfNotNull(current, waiting).map { it.peer }),
            handOver = handOver,
        )
    }

    /** The locked predicate of the calls protocol: a surface names the caller only after the PIN for this call, or with the session usable and the keyguard unlocked. */
    private fun presentation(record: CallRecord): CallPresentation = if (record.consent.pinUnlocked || (environment.sessionUsable() && !environment.keyguardLocked())) CallPresentation.NAMED else CallPresentation.GENERIC

    private fun view(record: CallRecord): CallView = when (presentation(record)) {
        CallPresentation.NAMED -> CallView(
            callId = record.callId,
            direction = record.direction,
            presentation = CallPresentation.NAMED,
            // A hidden conversation is never named, so no screen looks up its contact
            conversationId = record.peer.conversationId.takeUnless { record.peer.hidden },
            requestedMedia = record.requestedMedia,
            localMedia = record.localMedia,
            remoteMedia = record.remoteMedia,
            cameraEnabled = record.cameraEnabled,
            remoteRinging = record.remoteRinging,
            screenSharing = record.screenSharing,
            screenStarting = record.screenStarting,
            remoteScreenSharing = record.remoteScreenSharing,
            connectedAtMs = record.connectedAtMs,
            muted = record.peer.muted,
            warns = needsWarning(record),
        )
        CallPresentation.GENERIC -> CallView(
            callId = record.callId,
            direction = record.direction,
            presentation = CallPresentation.GENERIC,
            conversationId = null,
            requestedMedia = null,
            localMedia = null,
            remoteMedia = null,
            cameraEnabled = null,
            remoteRinging = record.remoteRinging,
            connectedAtMs = record.connectedAtMs,
            muted = record.peer.muted,
        )
    }

    private fun now(): Long = clock.elapsedRealtimeMs()

    private class HeldOffer(val peer: CallPeer, val offer: CallSignal.Offer, val deadline: Long, val ringId: Long?) {
        val seqs = HashSet<Long>()
        val signals = ArrayList<CallSignal>()
    }

    private sealed interface PendingWrite {
        data class Seen(val callId: CallId, val ended: Boolean) : PendingWrite
        data class Log(val entry: CallLogEntry) : PendingWrite
        data class DropLog(val callId: CallId) : PendingWrite
    }

    private enum class Timer { PHASE, WAITING, ICE_DISCONNECTED, TURN_REFRESH, FOREGROUND_REDIAL, FINISH, OFFER_HOLD, FILED_OFFER }

    private companion object {
        const val TAG = "CallManager"

        /** How many callers' offers are kept at once: more than ring within one ring's time by chance. */
        const val MAX_FILED_OFFERS = 4

        /** How much longer the caller rings than the callee. */
        const val ANSWERED_EXTRA_MS = CallConstants.CALLER_RING_TIMEOUT_MS - CallConstants.ANSWERABLE_OFFER_AGE_MS

        /** How often a timer re-reads the monotonic clock, so a deadline passed in deep sleep fires soon after waking. */
        const val TIMER_RECHECK_MS = 5_000L

        /** Remote `ice` batches waiting for their description, and local ones waiting for theirs. */
        const val MAX_BUFFERED_ICE = 32

        /** Writes waiting for the keys; a ring without keys produces a handful. */
        const val MAX_PENDING_WRITES = 128

        const val MAX_ENDED_BEFORE_OFFER = 64

        /** The longest an owed result holds the session open: the sender's own deadline is 60 s. */
        const val FINISH_HOLD_MAX_MS = 90_000L

        /** The phases in which a renegotiation can be sent or applied. */
        val RENEGOTIABLE = setOf(CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING)
    }
}
