package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.navia.WireLimits
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.websocket.AckTracker
import com.nyx.nyxchat.data.websocket.InboundDeliveries
import com.nyx.nyxchat.data.websocket.InboundOrigin
import com.nyx.nyxchat.data.websocket.MediatorClockOffset
import com.nyx.nyxchat.data.websocket.MediatorEnvelope
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorDirectFrame
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult.NotSent.Reason
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.whistle.catchUpGap
import com.nyx.nyxchat.domain.whistle.model.WhistleLinkState
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * The connection of one whistle account to the mediator's onion service (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle",
 * "Onion transport"): the whistle's own socket, authenticated as the whistle's own DID, over Tor.
 * Nothing of the main account, its socket or its session is shared; the only network path is the
 * [WhistleSocketFactory]. It is a small state machine, not a second `WebSocketManager`:
 * `Idle -> WaitingForTor -> Connecting -> Authenticated -> Draining -> Idle` ([WhistleLinkState]).
 *
 * **When it dials.** Only while it has a reason: a demand ([wake]: something is owed, a message to
 * send, an open), a poll ([poll], the foreground check for replies), a pin (the thread is on screen)
 * or a hold ([holdFor], the accept of a confirmed open). With a reason and Tor not ready it sits in
 * [WhistleLinkState.WaitingForTor], asks for Tor to start and dials nothing, resolves nothing and
 * packs nothing. A failed dial of a link with a demand, a pin or a hold goes round again after
 * [AppConstants.Whistle.REDIAL_FIRST_MS] doubling to [AppConstants.Whistle.REDIAL_MAX_MS], spread by a
 * quarter; a failed poll is not retried.
 *
 * **The handshake.** The mediator speaks first: a hello with a challenge and a proof-of-work offer.
 * The link refuses to answer an algorithm other than `sha256` or more than
 * [AppConstants.Whistle.POW_MAX_BITS] bits, solves at `bits_known` for an account the mediator has
 * accepted before and at `bits_new` for one it has not, and sends the AUTH: `from` the whistle DID,
 * `body {challenge, client {platform, build}, pow {n}}`, no `device_epoch`. The plain text
 * `pow_required` clears the account's `established` mark and redials once at once; `Authentication
 * failed` is a failed dial. The AUTH ACK counts only when it arrives without a `delivery_id`, from the
 * mediator, naming the AUTH's id.
 *
 * **After it.** Queued deliveries go to [InboundDeliveries] with this socket's origin, so they run
 * through the one inbound pipeline; the mediator's direct ACKs and NACKs complete this link's own
 * [AckTracker]. A frame is written only as a [WhistlePacked] of this account. The link closes after
 * the idle time of its [LinkKind] ([AppConstants.Whistle.LINK_IDLE_CLOSE_MS], or
 * [AppConstants.Mailbox.LINK_IDLE_CLOSE_MS]) with no frame either way, nothing awaiting an answer and no
 * reason to stay. Logs name no DID, host, nonce or counter.
 *
 * **Mailbox kind** (`docs/protocols/mailboxes.md`). The same link serves a mailbox account. Its AUTH
 * claims `"account": "mailbox"` and carries `gen` when the phone was restored; a new mailbox pays the
 * hello's `bits_box`; and a close with code [AppConstants.Mailbox.SUPERSEDED_CLOSE_CODE] ends the
 * link for good, because a newer phone holds the mailbox.
 *
 * **The clock.** Every direct frame of a link (the AUTH, the ACKs, the control frames) is stamped
 * with the mediator's time: the `Date` of this socket's own upgrade response, carried on by the
 * monotonic [clock]. With no `Date` the frame is not packed and the socket ends, because the
 * device's clock would tie this link to the main socket by its offset.
 *
 * @property account what the registry of this link's account holds
 * @property onAuthenticated runs on each authentication, beside the frame loop (the sends the whistle
 *   owes), and is cancelled with the session
 * @property onQuiet runs when an authenticated socket closes by the idle rule: whatever waited for the account when it
 *   authenticated has come
 */
internal class WhistleLink(
    val whistleDid: String,
    private val account: LinkAccount,
    private val sockets: WhistleSocketFactory,
    private val pow: PowSolver,
    private val navia: NaviaManager,
    private val deliveries: InboundDeliveries,
    private val torStatus: StateFlow<TorStatus>,
    private val requestTor: () -> Unit,
    private val onAuthenticated: suspend (String) -> Unit,
    private val onDrained: (WhistleLink) -> Unit,
    private val onTraffic: (String) -> Unit = {},
    private val onQuiet: (did: String, authenticatedAt: Long) -> Unit = { _, _ -> },
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val random: Random,
    private val spreadLine: SpreadLine,
    /** The mediator answered this link's AUTH with a closing (protocol 5.2); only a mailbox of a linked device has one. */
    private val onClosedRefusal: (ByteArray) -> Unit = {},
) {
    private val _state = MutableStateFlow<WhistleLinkState>(WhistleLinkState.Idle)
    val state: StateFlow<WhistleLinkState> = _state.asStateFlow()

    /** Whether a socket is up and authenticated and not yet stopped: only then is anything packed for it. */
    val isAuthenticated: Boolean get() = session?.let { it.authenticated && !it.isRetired() } == true

    /** What the mediator said of the connection that is up, or null while none is authenticated. */
    val mediatorSession: MediatorSession? get() = session?.takeIf { it.authenticated && !it.isRetired() }?.mediatorSession

    /** Whether a thread on screen holds this link open. */
    val hasPin: Boolean get() = pins.get() > 0

    private val kind: LinkKind get() = account.kind

    private val bell = Channel<Unit>(Channel.CONFLATED)
    private val ackTracker = AckTracker()

    /** The control requests written on this link, by the socket they were written on. */
    private val correlator = ControlCorrelator()

    @Volatile private var demand = false

    /** A dial asks for the link ([dialAsked]); [giveUp] drops this and nothing else. */
    @Volatile private var dialDemand = false

    @Volatile private var pollOnce = false

    private val pins = AtomicInteger(0)

    @Volatile private var holdUntil = 0L

    @Volatile private var draining = false

    /** The app is in the background: the loop dials nothing until [resume]. */
    @Volatile private var suspended = false

    /** How often the background has taken the link: what was written before that asks for nothing, even once [resume] has run. */
    @Volatile private var suspensions = 0

    /** [retire] was called: the whistle is over, so the owner gives back its port once the link has ended. */
    @Volatile private var retireRequested = false

    /** The link ended because nothing asked for it ([retireIfIdle]); a caller that reached it a moment too late asks the owner for a new one. */
    @Volatile var endedIdle = false
        private set

    @Volatile private var session: Session? = null
    private val started = AtomicBoolean(false)
    private var runner: Job? = null

    // what the owner and the wire ask of the link

    /**
     * Something is owed on this account: connect at once and stay until it is done. While the background holds the link nothing
     * is kept, or it would dial at the return, together with the main account: what is owed waits for a later authentication.
     * [onScreen] is true once the app is back and the link is about to [resume].
     */
    fun wake(onScreen: Boolean = false) {
        if (draining || (suspended && !onScreen)) return
        demand = true
        ring()
    }

    /** Something brings the link up and waits for it: it connects as for [wake], until [giveUp]. */
    fun dialAsked() {
        if (draining) return
        dialDemand = true
        ring()
    }

    /** A wake-log hit while the app is in the background and the stay-connected service runs: dials although the link was suspended. */
    fun dialAskedInBackground() {
        suspended = false
        dialAsked()
    }

    /** Nobody waits for the [dialAsked] any more: if the background still holds the link, it is not dialled for at the return. */
    fun dialLeft() {
        if (suspended) giveUp()
    }

    /** The dial that was asked for did not come up in time: it is no longer owed. What is owed, a pin and a hold stay. */
    fun giveUp() {
        dialDemand = false
        ring()
    }

    /** One foreground check for replies: connect, take what is queued, close when idle. */
    fun poll() {
        if (draining || suspended) return
        pollOnce = true
        ring()
    }

    fun pin() {
        if (draining) return
        pins.incrementAndGet()
        ring()
    }

    fun unpin() {
        pins.updateAndGet { if (it > 0) it - 1 else 0 }
    }

    /** Stays up for [millis] from now, whether or not anything moves: the accept of a confirmed open. */
    fun holdFor(millis: Long) {
        holdUntil = maxOf(holdUntil, clock() + millis)
        ring()
    }

    /**
     * The whistle is over: no new dial. A link that is up stays until its last ACK is written (the
     * idle rule), then ends; one that is not on a socket is gone at once. [onDrained] runs once, when it has ended.
     */
    fun retire() {
        retireRequested = true
        draining = true
        demand = false
        dialDemand = false
        pollOnce = false
        if (session?.authenticated == true) _state.value = WhistleLinkState.Draining
        ring()
        if (session == null) {
            // Not on a socket (never started, waiting for Tor, dialling): nothing to drain, so it ends now
            runner?.cancel()
            finish()
        }
    }

    /**
     * A mailbox link that nothing asks for (no demand, no poll, no pin, no hold) is over: it ends and
     * [onDrained] gives its Tor port back, so a phone with many mailboxes never holds more ports than it has links in use.
     * A pin that the background suspended still counts as asking. True when the link ended.
     */
    private fun retireIfIdle(): Boolean {
        if (demand || dialDemand || pollOnce || pins.get() > 0 || holdUntil > clock() || session != null) return false
        endedIdle = true
        retire()
        return true
    }

    /**
     * The app went to the background: closes the socket, forgets what asked for it and parks the
     * loop until [resume], so nothing dials while the app is not on screen. A pin stays and dials once [resume] runs; what
     * was in flight, and a [wake] that comes meanwhile, ask for nothing.
     */
    fun suspendForBackground() {
        suspensions++
        suspended = true
        pollOnce = false
        demand = false
        dialDemand = false
        holdUntil = 0L
        session?.stop()
    }

    /** Nothing asks for this link any more: it ends by the idle rule, and a later [wake] or [pin] brings it back. */
    fun release() {
        demand = false
        dialDemand = false
        pollOnce = false
        holdUntil = 0L
        ring()
    }

    /** Returns once the socket has taken what was written on it: stopping it first discards what it still queues. */
    suspend fun awaitWrites() {
        val socket = session?.socket ?: return
        while (socket.queueSize() > 0) delay(WRITES_POLL_MS)
    }

    /** Takes the socket away whatever holds the link: what holds it then dials again, and that is a link-up of its own. */
    fun drop() {
        val live = session ?: return
        live.stop()
        // At once, so that nobody who waits for the next link-up takes the one that just went for it
        _state.value = WhistleLinkState.Idle
    }

    /** The app is on screen again: the loop dials for what it has a reason for, a pin or a kept demand. */
    fun resume() {
        suspended = false
        ring()
    }

    /** The session ended (lock, logout): the socket goes and every origin is retired. No new dial. */
    fun shutDown() {
        draining = true
        demand = false
        dialDemand = false
        pollOnce = false
        session?.stop()
        ring()
        runner?.cancel()
        _state.value = WhistleLinkState.Idle
    }

    /**
     * Sends [packed], written on this socket, and waits up to [timeoutMs] for the mediator's answer.
     * [AckResult.NotConnected] when the link is not authenticated; nothing is written then.
     */
    suspend fun send(packed: WhistlePacked, timeoutMs: Long): AckResult {
        val live = session?.takeIf { it.authenticated } ?: return AckResult.NotConnected
        val id = packed.ackId ?: return AckResult.Failed("A frame without an id")
        if (!fits(packed)) return AckResult.Failed("The frame is over the onion limit")
        val waiter = ackTracker.register(id)
        live.inFlight.incrementAndGet()
        val taken = suspensions
        var result: AckResult = AckResult.NotConnected
        try {
            if (!live.write(packed)) {
                ackTracker.unregister(id)
                return result
            }
            result = withTimeoutOrNull(timeoutMs) {
                try {
                    waiter.await()
                    AckResult.Acked
                } catch (e: MediatorNackedException) {
                    AckResult.Nacked(e.code, e.retryAfterSeconds, e.closed)
                } catch (e: IOException) {
                    AckResult.Failed("The link closed")
                }
            } ?: AckResult.TimedOut.also { ackTracker.unregister(id) }
            return result
        } finally {
            live.inFlight.decrementAndGet()
            // A send the mediator did not answer is owed again: the link dials again for it, unless the background stopped it
            if (!draining && suspensions == taken && result !is AckResult.Acked && result !is AckResult.Nacked) demand = true
        }
    }

    /**
     * Sends [frame] on this socket and waits up to [timeoutMs] for the mediator's answer. The frame
     * was packed from another DID of ours, sealed to its recipient, so the mediator learns of it only
     * that this account forwards it.
     */
    suspend fun sendRouted(frame: RoutedFrame, timeoutMs: Long): AckResult = send(WhistlePacked(whistleDid, frame.frame, frame.ackId), timeoutMs)

    /** Writes [packed] without waiting for an answer; true when the socket took it. */
    fun sendUnconfirmed(packed: WhistlePacked): Boolean {
        val live = session?.takeIf { it.authenticated } ?: return false
        return fits(packed) && live.write(packed)
    }

    /**
     * Sends one control frame of [type] on this link and waits up to [timeoutMs] for its answer: the
     * mediator's ACK, or in its place a content reply or a NACK (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). The
     * frame goes only on an authenticated socket whose session, from the AUTH ACK, lists every
     * feature in [requires]; it carries `body.session` and a fresh id, from the whistle DID to the
     * mediator. Nothing is written when the link is not up; [ControlResult.NotSent] says so. A request
     * that lost its socket, or whose socket refused the frame, leaves a demand on the link ([wake]), so the link is dialled
     * again for the item that asked, unless the background took the link meanwhile.
     */
    suspend fun request(type: String, requires: Set<MediatorFeature>, members: JSONObject, timeoutMs: Long): ControlReply {
        val live = session?.takeIf { it.authenticated && !it.isRetired() }
            ?: return ControlReply(ControlResult.NotSent(Reason.NOT_CONNECTED), 0)
        val connectionId = live.connectionId
        val mediator = live.mediatorSession ?: return ControlReply(ControlResult.NotSent(Reason.NO_SESSION), connectionId)
        if (!mediator.features.containsAll(requires)) return ControlReply(ControlResult.NotSent(Reason.FEATURE_NOT_LISTED), connectionId)
        val id = UUID.randomUUID().toString()
        val createdTime = live.mediatorSeconds() ?: return ControlReply(ControlResult.NotSent(Reason.PACK_FAILED), connectionId)
        val frame = try {
            navia.packWhistleDirectIfOpen(controlMessage(id, type, members, mediator), whistleDid, createdTime)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            return ControlReply(ControlResult.NotSent(Reason.NAVIA_CLOSED), connectionId)
        } catch (e: Exception) {
            // The type only: a pack error can quote its input
            Logger.w(TAG, "A control frame of a link was not packed (${e.javaClass.simpleName})")
            return ControlReply(ControlResult.NotSent(Reason.PACK_FAILED), connectionId)
        }
        if (!fits(frame)) return ControlReply(ControlResult.NotSent(Reason.FRAME_TOO_LARGE), connectionId)
        val waiter = correlator.register(connectionId, id) ?: return ControlReply(ControlResult.NotSent(Reason.ID_IN_USE), connectionId)
        live.inFlight.incrementAndGet()
        val taken = suspensions
        try {
            if (!live.write(frame)) {
                // The socket is closing: the request is owed again, so the link dials again for it
                if (suspensions == taken) wake()
                return ControlReply(ControlResult.NotSent(Reason.SOCKET_REFUSED), connectionId)
            }
            val result = withTimeoutOrNull(timeoutMs) { waiter.await() } ?: ControlResult.TimedOut
            // A request that lost its socket is owed again, as a send is: with no other reason the link
            // would stay down, and the transfer that asked would wait for a pin it does not have
            if (result == ControlResult.ConnectionLost && suspensions == taken) wake()
            return ControlReply(result, connectionId)
        } finally {
            live.inFlight.decrementAndGet()
            correlator.unregister(id, waiter)
        }
    }

    private fun fits(packed: WhistlePacked): Boolean = packed.length <= WireLimits.ONION_MAX_FRAME_BYTES && packed.whistleDid == whistleDid

    // the loop

    private fun ring() {
        bell.trySend(Unit)
        if (started.compareAndSet(false, true)) {
            runner = scope.launch { run() }
        }
    }

    private fun hasReason(): Boolean = !suspended && (demand || dialDemand || pollOnce || pins.get() > 0 || holdUntil > clock())

    private suspend fun run() {
        var failures = 0
        var backoff = 0L
        var powRetried = false
        try {
            while (!draining) {
                while (!hasReason() && !draining) {
                    if (kind == LinkKind.MAILBOX && retireIfIdle()) break
                    bell.receive()
                }
                if (draining) break
                if (torStatus.value != TorStatus.Ready) {
                    awaitTor()
                    spreadAfterTor()
                    continue
                }
                pollOnce = false
                _state.value = WhistleLinkState.Connecting
                val outcome = try {
                    connectOnce(failures)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The type only: a throwable skips the Logger sanitiser
                    Logger.w(TAG, "A whistle link attempt failed (${e.javaClass.simpleName})")
                    Outcome.FAILED
                }
                _state.value = WhistleLinkState.Idle
                when (outcome) {
                    Outcome.CLOSED -> {
                        failures = 0
                        backoff = 0
                        powRetried = false
                        // A socket the mediator closed under a link that still wants one is not redialled in a tight loop
                        if (hasReason() && !draining) delay(AppConstants.Whistle.REDIAL_FIRST_MS)
                    }
                    Outcome.POW_REQUIRED -> if (!powRetried) {
                        powRetried = true
                    } else {
                        failures++
                        backoff = redialDelay(backoff)
                    }
                    Outcome.FAILED -> {
                        Logger.w(TAG, "A link attempt ended before its AUTH was taken")
                        failures++
                        backoff = redialDelay(backoff)
                    }
                    Outcome.SUPERSEDED -> {
                        retireRequested = true
                        draining = true
                        demand = false
                        dialDemand = false
                        pollOnce = false
                    }
                }
            }
        } finally {
            _state.value = WhistleLinkState.Idle
            finish()
        }
    }

    private suspend fun redialDelay(previous: Long): Long {
        if (!hasReason() || draining) return 0
        val next = if (previous == 0L) AppConstants.Whistle.REDIAL_FIRST_MS else minOf(previous * 2, AppConstants.Whistle.REDIAL_MAX_MS)
        val spread = (next * AppConstants.Whistle.REDIAL_SPREAD).toLong()
        delay(next + if (spread > 0) random.nextLong(-spread, spread + 1) else 0L)
        return next
    }

    private suspend fun awaitTor() {
        val since = clock()
        _state.value = WhistleLinkState.WaitingForTor(since)
        while (hasReason() && !draining && torStatus.value != TorStatus.Ready) {
            requestTor()
            withTimeoutOrNull(AppConstants.Whistle.TOR_START_REPEAT_MS) { torStatus.first { it == TorStatus.Ready } }
        }
        _state.value = WhistleLinkState.Idle
    }

    /** Links that waited for Tor together do not dial together: each takes a gap of its own in [spreadLine], unless its chat is on screen. */
    private suspend fun spreadAfterTor() {
        if (draining || !hasReason() || pins.get() > 0 || torStatus.value != TorStatus.Ready) return
        coroutineScope {
            val gap = launch { spreadLine.wait(catchUpGap(random)) }
            while (gap.isActive && pins.get() == 0 && !draining) {
                select {
                    gap.onJoin {}
                    bell.onReceive {}
                }
            }
            gap.cancel()
        }
    }

    private val finished = AtomicBoolean(false)

    private fun finish() {
        if (retireRequested && finished.compareAndSet(false, true)) onDrained(this)
    }

    private enum class Outcome { CLOSED, POW_REQUIRED, FAILED, SUPERSEDED }

    // one socket

    private sealed interface Event {
        data class Text(val text: String) : Event

        /** The upgrade response arrived: the mediator's `Date` in milliseconds, or null without one, and the [clock] and device clock readings when it did. */
        data class Opened(val serverTimeMs: Long?, val at: Long, val deviceTimeMs: Long) : Event
        data object Closed : Event

        /** The mediator closed the socket because a newer phone holds the mailbox. */
        data object Superseded : Event
    }

    /** One socket's life: what the writer, the ACKs and the retire check of its deliveries share. */
    private inner class Session(val socket: WebSocket) : InboundOrigin {
        override val isMailbox: Boolean get() = kind == LinkKind.MAILBOX

        @Volatile var authenticated = false

        @Volatile var authenticatedAt = 0L

        /** This socket's place in the link's life: no two sockets of a link share it. */
        val connectionId: Int = nextSocketId.incrementAndGet()

        /** What the AUTH ACK's `session` said, or null while there is none. */
        @Volatile var mediatorSession: MediatorSession? = null

        @Volatile var lastActivity = clock()

        @Volatile private var mediatorDate: Event.Opened? = null
        private val clockOffset = MediatorClockOffset()
        val inFlight = AtomicInteger(0)
        private val acksOwed = AtomicInteger(0)
        private val retired = AtomicBoolean(false)
        private val writeLock = Any()

        @Volatile var flush: Job? = null

        override val whistleDid: String get() = this@WhistleLink.whistleDid

        override fun isRetired(): Boolean = retired.get()

        fun opened(event: Event.Opened) {
            mediatorDate = event
            event.serverTimeMs?.let { clockOffset.seed(it, event.deviceTimeMs) }
        }

        override fun onDeviceClock(receivedAt: Long, now: Long): Long = clockOffset.adjust(receivedAt, now)

        val clockAheadMs: Long? get() = clockOffset.aheadMs

        /** The mediator's time now, in seconds: the `Date` of this socket's upgrade response and the time since it. Null when the mediator sent none. */
        fun mediatorSeconds(): Long? = mediatorDate?.let { opened -> opened.serverTimeMs?.let { (it + clock() - opened.at) / MILLIS_PER_SECOND } }

        fun stop() {
            if (retired.compareAndSet(false, true)) {
                ackTracker.failAll("The link closed")
                correlator.onConnectionEnded(connectionId)
                socket.cancel()
            }
        }

        fun write(packed: WhistlePacked): Boolean {
            if (retired.get()) return false
            val sent = synchronized(writeLock) { packed.writeTo { socket.send(it) } }
            if (sent) lastActivity = clock()
            return sent
        }

        fun writeText(text: String): Boolean {
            if (retired.get()) return false
            val sent = synchronized(writeLock) { socket.send(text) }
            if (sent) lastActivity = clock()
            return sent
        }

        override fun ack(target: String) {
            if (retired.get()) return
            acksOwed.incrementAndGet()
            scope.launch {
                try {
                    val createdTime = mediatorSeconds()
                    if (createdTime == null) {
                        Logger.d(TAG, "An ACK of a link was not stamped: no mediator time")
                        return@launch
                    }
                    val frame = navia.packWhistleDirectIfOpen(ackMessage(target), whistleDid, createdTime)
                    if (!retired.get() && !write(frame)) Logger.d(TAG, "An ACK of a link was not written")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.d(TAG, "An ACK of a link was not sent (${e.javaClass.simpleName})")
                } finally {
                    acksOwed.decrementAndGet()
                }
            }
        }

        /** Whether the link has a reason to stay: work in hand, or, unless the whistle is over, a pin, a hold or a demand. */
        fun busy(): Boolean {
            val inHand = inFlight.get() > 0 || acksOwed.get() > 0 || ackTracker.pendingCount > 0 || flush?.isActive == true
            return inHand || (!draining && (pins.get() > 0 || holdUntil > clock() || demand || dialDemand))
        }
    }

    private fun ackMessage(target: String): String = JSONObject().apply {
        put("id", UUID.randomUUID().toString())
        put("type", DidCommTypes.ACK)
        put("from", whistleDid)
        put("to", JSONArray().put(BuildConfig.FIXED_MEDIATOR_DID))
        put("body", JSONObject().put("ids", JSONArray().put(target)))
    }.toString()

    private suspend fun connectOnce(attempt: Int): Outcome {
        val events = Channel<Event>(Channel.UNLIMITED)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val date = runCatching { response.headers.getDate("Date") }.getOrNull()
                events.trySend(Event.Opened(date?.time, clock(), System.currentTimeMillis()))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                events.trySend(Event.Text(text))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                events.trySend(Event.Text(bytes.utf8()))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(NORMAL_CLOSE, null)
                events.trySend(if (kind == LinkKind.MAILBOX && code == AppConstants.Mailbox.SUPERSEDED_CLOSE_CODE) Event.Superseded else Event.Closed)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                events.trySend(Event.Closed)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Logger.w(TAG, "A link socket failed (${t.javaClass.simpleName}, HTTP ${response?.code ?: "none"})")
                events.trySend(Event.Closed)
            }
        }
        val socket = try {
            sockets.open(whistleDid, attempt, listener)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A whistle socket could not be opened (${e.javaClass.simpleName})")
            return Outcome.FAILED
        }
        val live = Session(socket)
        session = live
        try {
            // The app went to the background while the socket was opening: it ends before the hello
            if (suspended) return Outcome.CLOSED
            return converse(live, events)
        } finally {
            live.stop()
            session = null
            ackTracker.failAll("The link closed")
            socket.close(NORMAL_CLOSE, null)
        }
    }

    /** The whole life of one socket: hello, AUTH, then the frame loop until it ends. */
    private suspend fun converse(live: Session, events: Channel<Event>): Outcome {
        val hello = withTimeoutOrNull(AppConstants.Whistle.HELLO_TIMEOUT_MS) { awaitHello(events, live) } ?: return Outcome.FAILED
        val challenge = MediatorDirectFrame.helloChallengeOf(hello) ?: return Outcome.FAILED
        val offer = MediatorDirectFrame.helloPowOf(hello)
        if (offer == null || offer.alg != POW_ALG || maxOf(offer.bitsKnown, offer.bitsNew, offer.bitsBox ?: 0) > AppConstants.Whistle.POW_MAX_BITS) {
            Logger.w(TAG, "A whistle hello asked for a proof of work this client does not give - not answered")
            return Outcome.FAILED
        }
        val nonce = try {
            Base64.getUrlDecoder().decode(challenge)
        } catch (e: IllegalArgumentException) {
            return Outcome.FAILED
        }
        val bits = when {
            account.established(whistleDid) -> offer.bitsKnown
            kind == LinkKind.MAILBOX -> offer.bitsBox ?: offer.bitsNew
            else -> offer.bitsNew
        }
        val counter = withTimeoutOrNull(AppConstants.Whistle.POW_DEADLINE_MS) { pow.solve(nonce, whistleDid, bits) }
            ?: return Outcome.FAILED
        val createdTime = live.mediatorSeconds()
        if (createdTime == null) {
            Logger.w(TAG, "The upgrade response of a link carried no Date - the AUTH is not stamped, so not sent")
            return Outcome.FAILED
        }
        val authId = UUID.randomUUID().toString()
        val auth = navia.packWhistleDirectIfOpen(authMessage(authId, challenge, counter, account.gen(whistleDid)), whistleDid, createdTime)
        if (!live.write(auth)) return Outcome.FAILED

        var authDeadline = clock() + AppConstants.Whistle.AUTH_ACK_TIMEOUT_MS
        return coroutineScope {
            var outcome = Outcome.CLOSED
            while (true) {
                val waitMs = if (!live.authenticated) {
                    authDeadline - clock()
                } else if (live.busy()) {
                    BUSY_POLL_MS
                } else {
                    kind.idleCloseMs - (clock() - live.lastActivity)
                }
                val event = withTimeoutOrNull(waitMs.coerceAtLeast(1L)) { events.receive() }
                if (event == null) {
                    if (!live.authenticated) {
                        outcome = Outcome.FAILED
                        break
                    }
                    if (!live.busy() && clock() - live.lastActivity >= kind.idleCloseMs) {
                        onQuiet(whistleDid, live.authenticatedAt)
                        break
                    }
                    continue
                }
                if (event is Event.Closed) {
                    outcome = if (live.authenticated) Outcome.CLOSED else Outcome.FAILED
                    break
                }
                if (event is Event.Superseded) {
                    outcome = Outcome.SUPERSEDED
                    break
                }
                val text = (event as? Event.Text)?.text ?: continue
                live.lastActivity = clock()
                if (text.length > AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES) return@coroutineScope Outcome.FAILED
                if (!live.authenticated) {
                    when {
                        text == POW_REQUIRED -> {
                            account.setEstablished(whistleDid, false)
                            return@coroutineScope Outcome.POW_REQUIRED
                        }
                        text.startsWith(AUTH_FAILED) -> return@coroutineScope Outcome.FAILED
                    }
                    MediatorDirectFrame.closingOf(text)?.let {
                        onClosedRefusal(it)
                        return@coroutineScope Outcome.FAILED
                    }
                }
                if (text.startsWith(AUTH_FAILED)) return@coroutineScope Outcome.FAILED
                // Every frame of an authenticated link keeps it from closing as idle: a delivery, an ACK, an answer
                if (live.authenticated) onTraffic(whistleDid)
                val handled = handle(live, text, authId)
                if (handled == null) {
                    outcome = Outcome.FAILED
                    break
                }
                if (handled && !live.authenticated) {
                    live.authenticated = true
                    live.authenticatedAt = clock()
                    authDeadline = Long.MAX_VALUE
                    _state.value = if (draining) WhistleLinkState.Draining else WhistleLinkState.Authenticated
                    demand = false
                    dialDemand = false
                    try {
                        account.setEstablished(whistleDid, true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.d(TAG, "The established mark was not stored (${e.javaClass.simpleName})")
                    }
                    live.flush = launch {
                        try {
                            onAuthenticated(whistleDid)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.w(TAG, "A whistle link's sends ended (${e.javaClass.simpleName})")
                        }
                    }
                }
            }
            // The sends waiting for an answer end as unanswered ones, and the flush is given a moment
            // to see that before it is cancelled: a socket that dropped under them refused nothing
            live.stop()
            withTimeoutOrNull(FLUSH_END_MS) { live.flush?.join() }
            live.flush?.cancel()
            // A phone that was superseded before its ACK is superseded all the same: it does not redial
            if (!live.authenticated && outcome != Outcome.SUPERSEDED) Outcome.FAILED else outcome
        }
    }

    /**
     * Handles one frame. Returns true when it is the AUTH's ACK, null when the link has to end, false
     * for every other frame.
     */
    private suspend fun handle(live: Session, text: String, authId: String): Boolean? {
        if (MediatorEnvelope.lane(text) == MediatorEnvelope.Lane.MAIN) {
            if (!live.authenticated) return false
            if (!deliveries.offer(text, live)) {
                Logger.w(TAG, "The inbound pipeline is full - the whistle link closes")
                return null
            }
            return false
        }
        val envelope = MediatorEnvelope.parse(text)
        if (envelope.deliveryId != null) return false
        val unpacked = try {
            navia.unpackIfOpen(envelope.payload)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.d(TAG, "A direct frame of a whistle link did not unpack (${e.javaClass.simpleName})")
            return false
        }
        // The mediator's own frames only: its DID is the sender, and it addresses this account alone
        if (unpacked.from != BuildConfig.FIXED_MEDIATOR_DID || unpacked.to != listOf(whistleDid)) return false
        return when (unpacked.msgType) {
            DidCommTypes.ACK -> {
                val ids = MediatorEnvelope.ackIds(unpacked.body)
                ackTracker.onAckReceived(ids)
                correlator.onAck(live.connectionId, ids)
                val isAuthAck = authId in ids
                if (isAuthAck) live.mediatorSession = MediatorDirectFrame.sessionOf(unpacked.body, live.clockAheadMs)
                isAuthAck
            }
            DidCommTypes.NACK -> {
                val nack = MediatorDirectFrame.nackOf(unpacked.body)
                ackTracker.onNackReceived(nack.ids, nack.code, nack.retryAfterSeconds, nack.closed)
                correlator.onNack(live.connectionId, nack.ids, nack.code, nack.retryAfterSeconds)
                false
            }
            // A content reply names the control request it answers by `request_id`
            else -> {
                MediatorDirectFrame.requestIdOf(unpacked.body)?.let { correlator.onReply(live.connectionId, it, unpacked.msgType, unpacked.body) }
                false
            }
        }
    }

    private fun controlMessage(id: String, type: String, members: JSONObject, mediator: MediatorSession): String = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("from", whistleDid)
        put("to", JSONArray().put(BuildConfig.FIXED_MEDIATOR_DID))
        put("body", JSONObject(members.toString()).put("session", mediator.nonce))
    }.toString()

    private fun authMessage(id: String, challenge: String, counter: Long, gen: Int?): String = JSONObject().apply {
        put("id", id)
        put("from", whistleDid)
        put("to", JSONArray().put(BuildConfig.FIXED_MEDIATOR_DID))
        put("type", DidCommTypes.AUTH)
        put(
            "body",
            JSONObject().apply {
                put("challenge", challenge)
                put("client", JSONObject().put("platform", CLIENT_PLATFORM).put("build", CLIENT_BUILD))
                if (kind == LinkKind.MAILBOX) {
                    put("account", MAILBOX_ACCOUNT)
                    gen?.let { put("gen", it) }
                }
                // The counter is a u64 on the wire; the search never gets near the sign bit
                put("pow", JSONObject().put("n", counter))
            },
        )
    }.toString()

    private suspend fun awaitHello(events: Channel<Event>, live: Session): String? {
        while (true) {
            when (val event = events.receive()) {
                is Event.Closed, is Event.Superseded -> return null
                is Event.Opened -> live.opened(event)
                is Event.Text -> if (MediatorDirectFrame.helloChallengeOf(event.text) != null) return event.text
            }
        }
    }

    private companion object {
        /** Counts every socket of every link in this process, so a connection id names one socket only. */
        val nextSocketId = AtomicInteger(0)

        const val TAG = "WhistleLink"
        const val NORMAL_CLOSE = 1000
        const val BUSY_POLL_MS = 1_000L
        const val WRITES_POLL_MS = 20L

        /** How long the sends of a link's flush may take to end once its socket is stopped. */
        const val FLUSH_END_MS = 1_000L
        const val POW_ALG = "sha256"
        const val POW_REQUIRED = "pow_required"
        const val AUTH_FAILED = "Authentication failed"

        /**
         * The `client` record of every AUTH of a whistle or mailbox link. The mediator accepts it and never
         * judges the build of these links, so nothing about the phone is told.
         */
        const val CLIENT_PLATFORM = "android"
        const val CLIENT_BUILD = 0
        const val MAILBOX_ACCOUNT = "mailbox"
        const val MILLIS_PER_SECOND = 1_000L
    }
}
