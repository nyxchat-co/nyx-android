package com.nyx.nyxchat.data.websocket

import androidx.annotation.VisibleForTesting
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.devices.InboundDevices
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.network.security.MediatorDialPolicy
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.security.MonotonicClock
import com.nyx.nyxchat.data.tor.MediatorRoute
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorDirectFrame
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.devices.ClosedRefusal
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.redact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The app's one connection to the mediator: dialling, authenticating, keeping the socket alive and
 * redialling it. What is written to it, what is read from it, and what the mediator's answers
 * mean live in the classes this one wires together: [MediatorSocketListener] (the OkHttp
 * callbacks), [MediatorHandshake] (the AUTH), [MediatorSender] (every outbound frame and its ACK),
 * [InboundQueues], [FrameDecoder] and [InboundPipeline] (every inbound frame, through the
 * handlers), [LivenessProbe], [UpdateRequiredGate] and [ClockFault].
 *
 * ## Connection states
 * The socket being open is not the same as being usable. The mediator only registers our DID
 * after it has processed the AUTH frame, and it signals that by ACKing the AUTH message id.
 * [isConnected] therefore stays false until that ACK arrives as a direct frame from the
 * configured mediator DID ([BuildConfig.FIXED_MEDIATOR_DID]), which Navia unpacks only with its
 * sender proven, as the mediator's authcrypted ACK always is; [isSocketOpen] tracks the raw
 * transport for lifecycle bookkeeping only.
 *
 * ## Control plane
 * From the mediator 1.2.8 the ACK of the connection AUTH carries the connection's session
 * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): a nonce and the features the mediator serves on it. [FrameDecoder]
 * keeps it from the mediator's own ACK that names the AUTH id of the current connection, and
 * [authenticate] hands it to the [ControlCorrelator] before [isConnected] turns true, so
 * whatever reacts to the flip reads that connection's session; an AUTH ACK without one, from an
 * older mediator, publishes a connection without a session. Every end of a connection
 * ([disconnect], a dropped socket, a redial) clears it there and fails the control requests
 * written on it. [sendOnConnection] writes a control frame on the connection it was built for and
 * on no other.
 *
 * ## Dialling and liveness
 * One dial loop owns every attempt ([startDialLocked]): it packs the AUTH frame and hands a socket
 * to OkHttp, and retries with backoff (1 s doubling to 30 s, each wait spread 25 % either way) until a socket is handed
 * over or the connection is no longer wanted. A failed pack is one more turn of that loop, never
 * the end of reconnection. [connect], [disconnect], the listener callbacks and the liveness paths
 * below change the connection state under [stateLock], never across a suspension point.
 *
 * A release build dials only a mediator that a pin names, over `wss`: OkHttp's pinner passes a host
 * no pin names, so [MediatorDialPolicy] refuses the attempt, before the AUTH frame is packed, when
 * the client's pins do not name the host of [mediatorUrl] or the scheme is not `wss`. The attempt
 * is retried like any failed dial. A debug build pins nothing and sets no such requirement, so it
 * dials a local mediator ([requirePinnedMediator]).
 *
 * OkHttp pings every 30 s and fails a socket whose pong is missing, so a running process notices
 * a dead peer within about a minute. That misses a process that was frozen or Dozing, which runs
 * no pings, and a transport that answers pings while the mediator no longer serves the socket.
 * Three checks cover those:
 * - [checkLiveness], on a return to the foreground after at least
 *   [AppConstants.WebSocket.LIVENESS_PROBE_MIN_BACKGROUND_MS] in the background: an authenticated
 *   socket is sent a [LivenessProbe]. A shorter absence sends no probe: the mediator logs each one
 *   against the user, so probing on every return would report every app open, a few seconds in the
 *   camera included. With no socket, a reconnect waiting out its backoff dials at once whatever
 *   the absence; a dial that is already packing is left alone.
 * - [probeAfterControlTimeout], when a control request written on the authenticated socket gets
 *   no answer: the same probe, in the foreground only and whatever the time away, so a socket
 *   that went half open while the app was in use is redialled within the probe's wait rather than
 *   after OkHttp's ping notices.
 * - [onDefaultNetworkChanged]: a socket dialled on a network that is no longer the default is
 *   closed and redialled once the burst of callbacks settles, and the loss of the default network
 *   cancels at once a socket dialled on that network, so no send or ACK is written to it in the
 *   time OkHttp's ping would take to notice. A socket dialled on another network is left to the
 *   settled change of the next default network.
 *
 * In the foreground, the dial loop pauses while no usable network is known: while the system
 * blocks this app's traffic on the default network ([onDefaultNetworkBlockedChanged], reported
 * from API 31 on; API 37 blocks a backgrounded app a few seconds after it leaves the foreground),
 * and from the loss of the default network until a new one is reported. In the background it
 * pauses unless a call is engaged (`docs/protocols/push.md` decision A): a socket lost in the
 * background stays down until the next foregrounding, whose [checkLiveness] dials at once. With a
 * call engaged it dials with the usual backoff whatever network is on record, because the network
 * is reported only in the foreground and what was reported there may no longer hold. The
 * foreground is read at each attempt rather than pushed. A socket opened in the foreground is
 * left as it is in the background, and carries frames until the session closes (decision B); only
 * the redial waits. A paused loop ends before its attempt, so it spends no attempt and does not
 * grow the backoff. The report that lifts a block dials at once with the backoff reset; after a
 * loss, the next default network dials once its change settles ([onDefaultNetworkChanged]).
 *
 * A redial goes through the same authenticated-connection flip as a natural drop, so the outbox
 * sweep and the readvertise run again once the new socket authenticates.
 *
 * ## App lock
 * The socket runs on threads of its own, in the background too, so it runs the app lock's
 * deadline check ([LockDeadlineCheck], `docs/protocols/push.md`, "What a woken app does") itself: before each dial
 * attempt packs its AUTH frame, and before each inbound frame is unpacked. A device that wakes
 * past the deadline can redial, or deliver on a socket that survived the sleep, before the
 * deadline timer reads the clock again; the check locks the session there first, and the close
 * that follows disconnects. A dial on a session that is closing after a lock is abandoned before it
 * uses a key. A frame goes on either way: main-lane deliveries are stored and receipted until the
 * close (decision B), which retires the connection and so drops the frames still queued.
 */
@Singleton
class WebSocketManager internal constructor(
    private val okHttpClient: OkHttpClient,
    private val userPreferences: UserPreferences,
    private val naviaManager: NaviaManager,
    private val mediatorDidRepository: MediatorDidRepository,
    private val inboxJournalDao: dagger.Lazy<InboxJournalDao>,
    private val ackTracker: AckTracker,
    private val controlCorrelator: ControlCorrelator,
    private val lockDeadlineCheck: LockDeadlineCheck,
    private val engagedCallHook: EngagedCallHook,
    private val keyGate: KeyGate,
    private val isInForeground: () -> Boolean,
    private val coroutineScope: CoroutineScope,
    /** Read when each AUTH is packed: sent as `device_epoch` only when set, never created here. */
    private val deviceEpoch: DeviceEpochRepository? = null,
    /** Set by a 4001 close; while it is set, no connection is dialled. */
    private val supersededState: AccountSupersededRepository? = null,
    /** The mediator's WebSocket URL, the one every dial goes to. */
    private val mediatorUrl: String = BuildConfig.BASE_URL_WEBSOCKET,
    /**
     * Whether a dial needs a `wss` URL whose host a pin of [okHttpClient] names ([MediatorDialPolicy]).
     * On in every release build; off only in a debug build, which pins nothing and may dial a local
     * mediator.
     */
    private val requirePinnedMediator: Boolean = !BuildConfig.DEBUG,
    /** The build this app is, sent in the AUTH and held against the mediator's `min_client`. */
    private val buildNumber: Long = BuildConfig.VERSION_CODE.toLong(),
    /**
     * The ratchet layer: opens the frames of type `navia-ratchet/1.0/msg` inside the journal
     * transaction, and its presence is what makes the pipeline refuse a bare peer frame outside the
     * allow-list. Null in a test that exercises the pipeline without it; production always sets it.
     */
    private val ratchet: dagger.Lazy<RatchetService>? = null,
    /** The origin the release probe's DID names as its service endpoint; with none, the probe is not sent. */
    private val mediatorOrigin: MediatorOriginConfig = MediatorOriginConfig(null),
    /** The wall clock the AUTH anchor and the check against it read, and the time a frame is adjusted to and journaled at, in epoch milliseconds. */
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    /** The monotonic clock the AUTH anchor and the check against it read; it ignores a clock set by hand. */
    private val elapsedRealtimeMs: () -> Long = { System.nanoTime() / 1_000_000 },
    /** A random number in [0, 1) that spreads each reconnect delay ([reconnectDelayMs]); a test pins it. */
    private val reconnectRandom: () -> Double = Math::random,
    /**
     * Where every dial gets its socket, by the person's route: the clearnet host or the onion service
     * ([MediatorSocketDialer]). Production always sets it; the default is the clearnet dial of
     * [okHttpClient] at [mediatorUrl], for a test that runs the clearnet route only.
     */
    private val dialer: MediatorSocketDialer = ClearnetMediatorDialer(okHttpClient, mediatorUrl, requirePinnedMediator),
    /**
     * The person's route and whether the onion route has accepted this account ([MediatorRouteStore]).
     * Null in a test that runs the clearnet route only, which reads as the clearnet; production always sets it.
     */
    private val routeStore: MediatorRouteStore? = null,
    /** The proof of work of an onion AUTH. Null in a test that runs the clearnet route only; production always sets it. */
    private val powSolver: PowSolver? = null,
    private val callFrames: dagger.Lazy<CallFrameSink>? = null,
    private val blocked: BlockedInbound? = null,
    /** Places a ratchet frame among the devices of its sender and ours; null in a test of an account with one device. */
    private val devices: dagger.Lazy<InboundDevices>? = null,
    /** Takes a `closed` refusal of an AUTH; null in a test of an account with one device. */
    private val closedRefusal: dagger.Lazy<ClosedRefusal>? = null,
) : InboundDeliveries {
    /** The device clock's lead over the mediator's on the current connection; see [MediatorClockOffset]. */
    internal val mediatorClockOffset = MediatorClockOffset()

    @Inject
    constructor(
        okHttpClient: OkHttpClient,
        userPreferences: UserPreferences,
        naviaManager: NaviaManager,
        mediatorDidRepository: MediatorDidRepository,
        inboxJournalDao: dagger.Lazy<InboxJournalDao>,
        ackTracker: AckTracker,
        controlCorrelator: ControlCorrelator,
        lockDeadlineCheck: LockDeadlineCheck,
        engagedCallHook: EngagedCallHook,
        keyGate: KeyGate,
        @WebSocketScope coroutineScope: CoroutineScope,
        deviceEpoch: DeviceEpochRepository,
        supersededState: AccountSupersededRepository,
        ratchet: dagger.Lazy<RatchetService>,
        mediatorOrigin: MediatorOriginConfig,
        dialer: MediatorSocketDialer,
        routeStore: MediatorRouteStore,
        powSolver: PowSolver,
        callFrames: dagger.Lazy<CallFrameSink>,
        blocked: BlockedInbound,
        devices: dagger.Lazy<InboundDevices>,
        appVisibility: AppVisibility,
        monotonicClock: MonotonicClock,
        closedRefusal: dagger.Lazy<ClosedRefusal>,
    ) : this(
        okHttpClient = okHttpClient,
        userPreferences = userPreferences,
        naviaManager = naviaManager,
        mediatorDidRepository = mediatorDidRepository,
        inboxJournalDao = inboxJournalDao,
        ackTracker = ackTracker,
        controlCorrelator = controlCorrelator,
        lockDeadlineCheck = lockDeadlineCheck,
        engagedCallHook = engagedCallHook,
        keyGate = keyGate,
        isInForeground = appVisibility::isVisible,
        coroutineScope = coroutineScope,
        deviceEpoch = deviceEpoch,
        supersededState = supersededState,
        ratchet = ratchet,
        mediatorOrigin = mediatorOrigin,
        dialer = dialer,
        routeStore = routeStore,
        powSolver = powSolver,
        callFrames = callFrames,
        blocked = blocked,
        devices = devices,
        elapsedRealtimeMs = monotonicClock::elapsedRealtimeMs,
    )

    companion object {
        internal const val TAG = "WebSocketManager"
        internal const val INVITE_FLOW_TAG = "INVITE_FLOW_RECEIVER"

        private const val BASE_RECONNECT_DELAY_MS = 1000L
        private const val MAX_RECONNECT_DELAY_MS = 30000L

        /** How far a reconnect delay is spread either way: a quarter of itself. */
        private const val RECONNECT_JITTER = 0.25

        /**
         * The wait before reconnect attempt number [attempt] (0 for the first): 1 s doubling to a
         * 30 s cap, then spread by [RECONNECT_JITTER] either way so phones that lost the same
         * mediator at the same moment do not all dial again together. [random] is in [0, 1): 0.5
         * leaves the delay as it is, 0 takes the quarter off and 1 would add it.
         */
        internal fun reconnectDelayMs(attempt: Int, random: Double): Long {
            val base = (BASE_RECONNECT_DELAY_MS * (1 shl attempt.coerceIn(0, 10))).coerceAtMost(MAX_RECONNECT_DELAY_MS)
            val spread = 1.0 + (random.coerceIn(0.0, 1.0) * 2.0 - 1.0) * RECONNECT_JITTER
            return (base * spread).toLong()
        }

        /** RFC 6455 1013: the client closes a socket it has no room to read from, to reconnect. */
        internal const val CLOSE_OVERLOADED = 1013

        /** Prefix the mediator uses for a plain-text auth rejection (not a DIDComm frame) */
        internal const val AUTH_FAILURE_PREFIX = "Authentication failed"
    }

    /** True only once the mediator has ACKed our connection AUTH message. */
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    /**
     * True while a connection is being attempted: the dial loop passed its pause check and has not
     * since ended, so a dial is under way, waiting out a backoff, or its socket is open and not yet
     * authenticated. False while no connection is wanted ([disconnect], a locked session, a
     * superseded account) and while the loop is paused for no usable network or the background.
     * What waits for a connection reads it to time the wait from when the attempt began, not from
     * when the connection last went down.
     */
    private val _isDialling = MutableStateFlow(false)
    val isDialling: StateFlow<Boolean> = _isDialling.asStateFlow()

    /** True while the raw transport is open, regardless of authentication. */
    private val _isSocketOpen = MutableStateFlow(false)
    val isSocketOpen: StateFlow<Boolean> = _isSocketOpen.asStateFlow()

    // WebSocket instance.
    // @Volatile throughout: these are written from the IO coroutine that builds the socket and
    // from OkHttp's callback threads, and read from a third context in sendRouted. Without a
    // memory barrier a stale null here silently skips the AUTH handshake.
    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var reconnectAttempts = 0

    /**
     * True while the dial in [reconnectJob] is waiting out a backoff delay, false while it packs
     * or is about to. [checkLiveness] and the default-network redial may cut a backoff short, but
     * restarting a dial that is packing would throw that pack away and start another.
     * Meaningless while no dial is running.
     */
    @Volatile
    private var dialWaitingInBackoff = false

    /**
     * Guards the connection state: [webSocket], [reconnectJob], [dialWaitingInBackoff],
     * [reconnectAttempts], [intentionalDisconnect], [livenessJob], [retiredBelow], the state of
     * [network], [socketFramesReceived], [connectionAuth] and every claim of a new [connectionGeneration].
     * Held only for plain reads and writes, never across a suspension point. OkHttp's calls made
     * under it only enqueue work, and OkHttp calls the listener outside its own locks, so a
     * callback waiting on this lock cannot deadlock.
     */
    private val stateLock = Any()

    /**
     * True while no connection is wanted: from construction until [connect], and again from
     * [disconnect] on. While it is set, a close we asked for does not schedule a reconnect, and
     * the dial loop, the liveness probe and the network-change redial all stand down.
     */
    @Volatile
    private var intentionalDisconnect = true

    /**
     * True from [expectClose] until [expectClose] takes it back or [disconnect] ends the connection (the wipe): [connect] refuses meanwhile. The mediator is about to end
     * this connection for good (the account delete), so no dial is wanted, but the frame that asks
     * for it still goes out ([sendOnConnection]).
     */
    @Volatile
    private var closeExpected = false

    /** The liveness probe in flight, started by [checkLiveness]. */
    @Volatile
    private var livenessJob: Job? = null

    /** Which network the socket runs on and whether one is usable; its state is guarded by [stateLock]. */
    private val network = DefaultNetworkTracker(
        lock = stateLock,
        scope = coroutineScope,
        isWanted = { !intentionalDisconnect },
        hasSocket = { webSocket != null },
        dialNow = ::dialNowLocked,
        redial = { reason, cancelSocket -> forceReconnectLocked(connectionGeneration.get(), reason, cancelSocket) },
    )

    /**
     * How many frames the socket of the latest dial has received, counted by its listener as each
     * one arrives, before a decode stage sees it. Every dial gets a counter of its own, so a
     * count read through the counter [checkLiveness] captured belongs to the socket it probes.
     * The probe compares it across its wait: see [LivenessProbe.run].
     */
    @Volatile
    private var socketFramesReceived = AtomicLong()

    /**
     * Identifies the current dial attempt.
     *
     * Every listener captures the generation it was created for and ignores its own callbacks once
     * that generation is superseded. Without it a socket's late `onClosed` tears down whichever
     * connection happens to be current — e.g. lock→re-login, where socket A's close arrives after
     * socket B has already been assigned, nulling B's handle and dialling a third time.
     */
    private val connectionGeneration = AtomicInteger(0)

    /**
     * Every [connectionGeneration] below this belongs to a connection [disconnect] ended: the app
     * lock or a logout. No inbound stage records, hands out or ACKs a frame tagged with such a
     * generation ([ConnectionView.isRetired]), so the mediator redelivers it after login. Only [disconnect]
     * writes it, under [stateLock]. A natural drop, a liveness redial or a network redial retires
     * nothing: the frames of such a connection are still applied, and the copies the mediator
     * redelivers are de-duplicated.
     */
    @Volatile
    private var retiredBelow = 0

    /**
     * The AUTH of the latest dial, set as its generation is claimed and cleared when its
     * connection ends. Guarded by [stateLock].
     */
    private var connectionAuth: ConnectionAuth? = null

    /**
     * The AUTH of the connection of [generation]. Its fields are written and read under [stateLock].
     *
     * @property ackSeen true once the mediator's own ACK naming [authMessageId] was decoded; a later
     *   copy changes nothing
     * @property session the session that ACK carried, or null when it carried none; [authenticate]
     *   reads it once that ACK has completed the AUTH. Its `min_client` is what a NACK of
     *   `update_required` names later.
     */
    private class ConnectionAuth(val generation: Int, val authMessageId: String) {
        var ackSeen = false
        var session: MediatorSession? = null
    }

    /**
     * Whether the onion AUTH has been redialled once at once for a `pow_required` answer since the
     * last authenticated connection: the first answer redials without delay and at the dearer proof, a
     * second goes through the backoff.
     */
    private val powRedialed = AtomicBoolean(false)

    /** An answered ring waits for this connection, and no dial for it has failed yet. Guarded by [stateLock]. */
    private var ringWaits = false

    /**
     * What the collaborators read of this connection and report back to it. Each answer is a
     * snapshot of state this class guards; the state itself stays private to it.
     */
    private val connection = object : ConnectionView, ConnectionEvents {
        override fun isRetired(generation: Int) = generation < retiredBelow

        override fun authenticatedOn(generation: Int) = _isConnected.value && connectionGeneration.get() == generation

        override fun isAuthenticated() = _isConnected.value

        override fun isSocketOpen() = _isSocketOpen.value

        override fun currentSocket() = webSocket

        override fun onAuthRejected() {
            _isConnected.value = false
        }

        /** [authenticate] publishes the session once the ACK has completed the AUTH. */
        override fun keepSessionOfAuthAck(generation: Int, ackedIds: List<String>, ackBody: String) {
            val auth = synchronized(stateLock) {
                connectionAuth?.takeIf { it.generation == generation && connectionGeneration.get() == generation && !it.ackSeen }
            } ?: return
            if (auth.authMessageId !in ackedIds) return
            val session = MediatorDirectFrame.sessionOf(ackBody, mediatorClockOffset.aheadMs)
            synchronized(stateLock) {
                if (connectionAuth === auth && !auth.ackSeen) {
                    auth.ackSeen = true
                    auth.session = session
                }
            }
        }

        override fun forceReconnect(generation: Int, reason: String, cancelSocket: Boolean) {
            synchronized(stateLock) { forceReconnectLocked(generation, reason, cancelSocket) }
        }
    }

    private val socketHost = object : MediatorSocketListener.Host {
        override fun isSuperseded(generation: Int) = connectionGeneration.get() != generation

        override fun openIfCurrent(generation: Int): Boolean = synchronized(stateLock) {
            (connectionGeneration.get() == generation).also { if (it) _isSocketOpen.value = true }
        }

        override suspend fun authenticate(
            socket: WebSocket,
            generation: Int,
            authMessageId: String,
            authDid: String,
            hello: CompletableDeferred<String>,
            route: MediatorRoute,
            onAuthSending: () -> Unit,
        ) = this@WebSocketManager.authenticate(socket, generation, authMessageId, authDid, hello, route, onAuthSending)

        override fun onClosedRefusal(did: String, closing: ByteArray) {
            coroutineScope.launch { closedRefusal?.get()?.take(did, closing) }
        }

        override fun onPowRequired(socket: WebSocket, generation: Int) = this@WebSocketManager.onPowRequired(socket, generation)

        override fun onSuperseded() = this@WebSocketManager.onSuperseded()

        override fun onConnectionLost(generation: Int) = handleDisconnection(generation)
    }

    private val clock = ClockFault(wallClockMs, elapsedRealtimeMs) { connection.authenticatedOn(it) }

    /** True while this phone's clock is the likely reason frames fail Navia's time check ([ClockFault]). The clock screen reads it. */
    val clockFault: StateFlow<Boolean> = clock.raised

    private val sender = MediatorSender(ackTracker, mediatorDidRepository, naviaManager, connection)

    private val drain = InboundDrain(wallClockMs)

    private val queues = InboundQueues(drain::onDelivery)

    private val decoder = FrameDecoder(
        naviaManager = naviaManager,
        ackTracker = ackTracker,
        controlCorrelator = controlCorrelator,
        lockDeadlineCheck = lockDeadlineCheck,
        queues = queues,
        drain = drain,
        connection = connection,
        events = connection,
        clockFault = clock,
        mediatorClockOffset = mediatorClockOffset,
        wallClockMs = wallClockMs,
        hasRatchet = ratchet != null,
    )

    private val inbound = InboundPipeline(coroutineScope, queues, decoder, connection, sender, drain, inboxJournalDao, keyGate, ratchet, wallClockMs, callFrames, blocked, lockDeadlineCheck, devices)

    private val handshake = MediatorHandshake(
        naviaManager = naviaManager,
        lockDeadlineCheck = lockDeadlineCheck,
        sender = sender,
        deviceEpoch = deviceEpoch,
        buildNumber = buildNumber,
        routeStore = routeStore,
        powSolver = powSolver,
    )

    private val updateGate = UpdateRequiredGate(
        scope = coroutineScope,
        userPreferences = userPreferences,
        naviaManager = naviaManager,
        mediatorOrigin = mediatorOrigin,
        buildNumber = buildNumber,
        isConnected = { _isConnected.value },
        isWanted = { !isIntentionallyDisconnected() },
        minClientOfSession = { synchronized(stateLock) { connectionAuth?.session?.minClient } },
        sendProbe = { sendRouted(listOf(it)) },
    )

    /** Why the mediator refuses this build's forwards, or null when it does not ([UpdateRequiredGate]). */
    val updateRequired: StateFlow<UpdateRequired?> = updateGate.state

    /** The newer build the mediator announces while it still takes this one, or null ([UpdateRequiredGate.softUpdate]). */
    val softUpdate: StateFlow<SoftUpdate?> = updateGate.softUpdate

    private val livenessProbe = LivenessProbe(
        mediatorDidRepository = mediatorDidRepository,
        naviaManager = naviaManager,
        sender = sender,
        isWanted = { !isIntentionallyDisconnected() },
        redial = { generation -> connection.forceReconnect(generation, "Liveness probe unanswered", cancelSocket = true) },
    )

    /**
     * True while the old phone's transfer holds the socket down ([SocketHold]). [connect] refuses
     * while it is set, and the disconnect before it left [intentionalDisconnect] true, so no
     * internal redial runs either.
     */
    @Volatile
    private var heldDown = false

    fun setHeldDown(held: Boolean) {
        heldDown = held
    }

    /**
     * Initialize WebSocket connection
     *
     * The superseded flag and the hold are read again under [stateLock], where the dial starts: a
     * 4001 close or a hold that lands after the first look would otherwise be followed by a dial
     * nothing stands down.
     */
    fun connect() {
        Logger.i(TAG, "🔌 WEBSOCKET CONNECT REQUESTED")
        if (refusesConnect()) return
        synchronized(stateLock) {
            if (refusesConnect()) return
            if (webSocket != null) {
                Logger.w(TAG, "WebSocket already connected or connecting")
                return
            }
            // A pending dial owns the next attempt. Without this guard a connect() during the
            // backoff window races that job and we end up authenticating two sockets, one of which
            // is orphaned while the mediator keeps delivering to it.
            if (reconnectJob?.isActive == true) {
                Logger.w(TAG, "Reconnect already scheduled, skipping duplicate connect")
                return
            }
            intentionalDisconnect = false

            Logger.i(TAG, "Starting WebSocket connection process...")
            // Tracked as reconnectJob like every other dial, so disconnect() can cancel it too.
            startDialLocked(0)
        }
    }

    /**
     * [connect] for a ring the person answered: the first dial of the onion route that fails is followed by the next one at once,
     * as a wait would come on top of another connection through Tor. The ones after it wait as always.
     */
    fun connectForRing() {
        synchronized(stateLock) { ringWaits = !_isConnected.value }
        connect()
    }

    /**
     * The account delete: the mediator ends this connection after the frame about to go out, so no
     * reconnect, liveness redial or network redial may follow it. Control frames still go out on the
     * open connection. With [expected] false (the frame failed) the mark is taken back and a fresh
     * socket is dialled, since the one that carried the frame may be half open.
     */
    fun expectClose(expected: Boolean) {
        synchronized(stateLock) {
            if (expected) {
                closeExpected = true
                intentionalDisconnect = true
                reconnectJob?.cancel()
                reconnectJob = null
            } else if (closeExpected) {
                closeExpected = false
                intentionalDisconnect = false
                if (webSocket == null) {
                    startDialLocked(0)
                } else {
                    forceReconnectLocked(connectionGeneration.get(), "The account close went unanswered", cancelSocket = true)
                }
            }
        }
    }

    /**
     * The person turned "Use Tor for all chats" on or off ([MediatorRouteStore]): the socket of the
     * old route is cancelled, with its waiting sends and requests failed as for any lost connection,
     * and the new route is dialled at once with the backoff reset. The route is read from the store at
     * the dial, so the caller has stored the choice before it calls this; the socket is gone before
     * the dial, so no clearnet socket is open beside an onion dial or the other way round. This is the
     * whole migration: the messages that waited stay queued in the outbox and go out on the new
     * connection, and what the mediator held for the account is delivered there. With no connection
     * wanted ([disconnect], or no [connect] yet) nothing happens; the next [connect] takes the route.
     */
    fun onRouteChanged() {
        synchronized(stateLock) {
            if (intentionalDisconnect) return
            powRedialed.set(false)
            forceReconnectLocked(connectionGeneration.get(), "The route changed", cancelSocket = true)
        }
    }

    /** The route the next dial takes: the person's choice, or the clearnet in a test with no store. */
    private fun currentRoute(): MediatorRoute = routeStore?.route ?: MediatorRoute.CLEARNET

    /**
     * Whether [connect] does nothing now, because the account moved to another phone, the socket
     * is held down, a close is expected or no privacy level is chosen yet; the reason is logged. The flags are read from memory, so the check is safe
     * under [stateLock]: no preferences or Keystore are read here.
     */
    private fun refusesConnect(): Boolean {
        if (supersededState?.isSuperseded?.value == true) {
            // The account moved to another phone: nothing here, a push wake included, may revive the socket.
            Logger.w(TAG, "Account superseded - not connecting")
            return true
        }
        if (heldDown) {
            // The old phone is streaming its archive: no push wake or redial may bring the socket back.
            Logger.w(TAG, "Socket held down - not connecting")
            return true
        }
        if (closeExpected) {
            // The account delete: the mediator ends this connection for good, and nothing may dial a new one behind it
            Logger.w(TAG, "Close expected - not connecting")
            return true
        }
        if (routeStore?.isLevelChosen == false) {
            // Onboarding has not asked for a privacy level yet: nothing leaves the phone before it does
            Logger.w(TAG, "No privacy level chosen - not connecting")
            return true
        }
        return false
    }

    /**
     * Disconnect WebSocket
     *
     * The default network goes back to unknown, as in a fresh process. WebSocketLivenessMonitor
     * stops reporting it when the session closes and reports it afresh at the next PIN, so a
     * network or a block on record from this session would only hold back, or force a redial of,
     * the next session's first socket.
     */
    fun disconnect() {
        Logger.w(TAG, "🔌 WEBSOCKET DISCONNECT REQUESTED - Closing connection...")
        synchronized(stateLock) {
            intentionalDisconnect = true
            closeExpected = false
            val endedGeneration = connectionGeneration.get()
            // Retire the current generation so the close we are about to trigger cannot tear down a
            // connection that a subsequent connect() has already established. Every generation up
            // to it is retired for the inbound stages as well: the frames that connection queued
            // are left unrecorded and unACKed, for the mediator to redeliver after login.
            retiredBelow = connectionGeneration.incrementAndGet()
            reconnectJob?.cancel()
            reconnectJob = null
            livenessJob?.cancel()
            livenessJob = null
            inbound.cancelPrune()
            reconnectAttempts = 0
            ringWaits = false
            _isDialling.value = false
            // The session is over: what the onion route held (Tor's hold, the isolated ports) goes with it
            dialer.endSession()

            DiagLog.event(DiagCode.WS_CLOSE, DiagKey.CLOSE to 1000, DiagKey.BY to 1)
            webSocket?.close(1000, "Client disconnect")
            webSocket = null
            network.reset()
            _isConnected.value = false
            _isSocketOpen.value = false
            updateGate.clear()
            clock.reset()
            ackTracker.failAll("WebSocket disconnected by client")
            connectionAuth = null
            controlCorrelator.onConnectionEnded(endedGeneration)
        }

        Logger.i(TAG, "✅ WebSocket disconnected cleanly")
    }

    /**
     * Suspends until no message is in the hands of the dispatch stage ([InboundPipeline.awaitIdle]).
     * Called after [disconnect], one return is enough: the session close lets a message whose
     * handlers were running when the socket went down finish on the Navia that is still open, and
     * only then shuts Navia. It waits as long as the handlers take; the caller sets the bound.
     */
    suspend fun awaitInboundIdle() {
        inbound.awaitIdle()
    }

    /**
     * Checks the connection when the app returns to the foreground. Returns at once; any work it
     * starts runs on the injected scope, so it is safe to call on the main thread.
     *
     * - No connection wanted ([disconnect], or no [connect] yet): nothing.
     * - No socket: see [dialNowLocked]. A reconnect waiting out its backoff, which the time away
     *   may have stretched to 30 s, dials at once, however short the absence; a dial that is
     *   already packing is left alone.
     * - A socket that is still opening or authenticating is left alone; the AUTH timeout
     *   ([AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS]) covers it.
     * - An authenticated socket is probed, unless a probe is already in flight or
     *   the app was away for less than [AppConstants.WebSocket.LIVENESS_PROBE_MIN_BACKGROUND_MS].
     *   The mediator logs each probe against the user. The constant spells out when a shorter
     *   absence can still have lost the socket, and what covers that and a network change in the
     *   meantime.
     *
     * @param backgroundForMs how long the app was in the background before this return, or null
     * when that is unknown, as on the first foregrounding of the process. Null probes, so a
     * caller that does not know always gets the check.
     */
    fun checkLiveness(backgroundForMs: Long? = null) {
        synchronized(stateLock) {
            if (intentionalDisconnect) return

            // Whatever the absence: a reconnect waiting out its backoff dials anyway once that
            // runs out, up to 30 s from now, and the user is looking at the app now.
            if (!_isConnected.value) {
                if (webSocket == null) dialNowLocked("Foreground with no socket")
                return
            }

            if (backgroundForMs != null && backgroundForMs < AppConstants.WebSocket.LIVENESS_PROBE_MIN_BACKGROUND_MS) {
                Logger.d(TAG, "Foreground after ${backgroundForMs / 1_000} s away - no liveness probe")
                return
            }

            if (livenessJob?.isActive == true) return

            val generation = connectionGeneration.get()
            val socket = webSocket
            val framesReceived = socketFramesReceived
            Logger.d(TAG, "Foreground liveness probe starting")
            livenessJob = coroutineScope.launch { livenessProbe.run(socket, generation, framesReceived) }
        }
    }

    /**
     * A control request written on the connection [connectionId] got no answer within its time
     * (`MediatorControlClient`): probes that connection as [checkLiveness] does, with no gate on
     * the time away, since the app is in the foreground and a request just went unanswered. A
     * socket that has gone half open (a transport that no longer carries frames, in a window OkHttp's
     * ping has not yet closed) is then redialled after [AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS],
     * and what waited for a connection (an attachment transfer) picks up the new one. Returns at
     * once; the probe runs on the injected scope.
     *
     * Nothing happens in the background (the dial loop pauses there too), when no connection is wanted, when [connectionId] is no longer the current
     * authenticated connection, or while another probe is in flight. A socket that received any
     * frame after the probe went out is kept ([LivenessProbe.run]), so a mediator that is only slow to answer
     * one request costs no redial.
     */
    internal fun probeAfterControlTimeout(connectionId: Int) {
        synchronized(stateLock) {
            if (intentionalDisconnect || connectionGeneration.get() != connectionId || !_isConnected.value) return
            if (!isInForeground()) return
            if (livenessJob?.isActive == true) return

            val socket = webSocket
            val framesReceived = socketFramesReceived
            Logger.d(TAG, "Control request unanswered - liveness probe starting")
            livenessJob = coroutineScope.launch { livenessProbe.run(socket, connectionId, framesReceived) }
        }
    }

    /**
     * Caller holds [stateLock], and there is no socket. Dials at once with the backoff reset,
     * unless a dial is already under way: only one waiting out its backoff is cut short, and one
     * that is packing its AUTH frame, or about to, is left to finish. Restarting that one would
     * throw its pack away and start another, which at login cancels Navia's first initialise.
     * The backoff is reset either way, so if that attempt fails the retry comes after the base
     * delay rather than the one a long outage built up. While no usable network is known, or the
     * app is in the background with no call engaged ([dialPauseLocked]), the dial started here
     * ends before its attempt; the report that makes the network usable again dials, and so does
     * the next foregrounding ([checkLiveness]).
     */
    private fun dialNowLocked(reason: String) {
        reconnectAttempts = 0
        if (reconnectJob?.isActive == true && !dialWaitingInBackoff) {
            Logger.d(TAG, "$reason - a dial is already under way")
            return
        }
        Logger.i(TAG, "$reason - dialling now")
        startDialLocked(0)
    }

    /** Reports the device's default network, or null once it is lost; see [DefaultNetworkTracker.onChanged]. */
    fun onDefaultNetworkChanged(handle: Long?) = network.onChanged(handle)

    /** Reports whether the system blocks this app's traffic on the default network; see [DefaultNetworkTracker.onBlockedChanged]. */
    fun onDefaultNetworkBlockedChanged(blocked: Boolean) = network.onBlockedChanged(blocked)

    /**
     * Caller holds [stateLock]. Why the dial loop may not attempt now, or null when it may. The
     * loop checks it before every attempt, and pauses:
     * - while the app is in the background with no call engaged (`docs/protocols/push.md`
     *   decision A): a socket lost in the background stays down until the next foregrounding,
     *   whose [checkLiveness] dials at once. The foreground is read here, at each attempt, so no
     *   state pushed in an earlier session can hold a dial back or let one through. An engaged call
     *   keeps the socket wanted in the background ([EngagedCallHook]);
     * - in the foreground, while a dial could not reach the mediator: the system blocks this app's
     *   traffic on the default network, or the default network was lost and no new one has been
     *   reported.
     *
     * The network state on record is current only in the foreground: WebSocketLivenessMonitor
     * reports the default network and its blocked status there, and in the background only
     * remembers them for the next foregrounding. In the background with a call engaged a loss or a
     * block reported before the app left the foreground may have cleared since, so it holds no
     * dial back there, and a dial that finds no network fails and backs off like any other.
     */
    private fun dialPauseLocked(): String? {
        val foreground = isInForeground()
        return when {
            !foreground && !engagedCallHook.isCallEngaged.value -> "App in the background - dial paused until it returns"
            foreground && network.isUnusable -> "No usable network - dial paused until one is reported"
            else -> null
        }
    }

    /** Whether [connect] is not wanted at the moment: the last end of a connection was asked for. */
    private fun isIntentionallyDisconnected(): Boolean = synchronized(stateLock) { intentionalDisconnect }

    /**
     * Writes [frame], a peer message packed by [NaviaManager.packRouted], without waiting for the
     * mediator's answer: for the courtesy frames a message handler sends from the ordered inbound
     * path. Requires an authenticated connection.
     *
     * @throws IllegalStateException when the socket is not authenticated or OkHttp refuses the frame
     * @throws FrameTooLargeException for a frame over the frame budget, which is not written
     */
    fun sendRoutedUnconfirmed(frame: RoutedFrame) = sender.sendRoutedUnconfirmed(frame)

    /**
     * Writes [frames] back to back, and waits for the
     * mediator's answer to each of [frames], for [timeoutMs] at most ([MediatorSender.sendRouted]).
     * A NACK of `update_required` raises [updateRequired], and any other answer clears it.
     *
     * @return the outcome of each of [frames], in order
     * @throws FrameTooLargeException when a frame is over the budget; nothing was written
     */
    suspend fun sendRouted(frames: List<RoutedFrame>, timeoutMs: Long = AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS): List<AckResult> = sender.sendRouted(frames, timeoutMs).also(updateGate::noteForwardOutcomes)

    /** Whether a send may go to the mediator now although [updateRequired] is set; see [UpdateRequiredGate.claimProbe]. */
    fun claimUpdateRequiredProbe(now: Long = System.currentTimeMillis()): Boolean = updateGate.claimProbe(now)

    /**
     * Registers a message handler under a unique [id]. Handlers run one at a time, in arrival
     * order ([InboundPipeline]).
     */
    fun addMessageHandler(id: String, handler: suspend (String) -> Unit) = inbound.addMessageHandler(id, handler)

    fun removeMessageHandler(id: String) = inbound.removeMessageHandler(id)

    /** Runs the handlers over every journal row a previous session left PENDING ([InboundPipeline.replayInbox]). */
    suspend fun replayInbox() = inbound.replayInbox()

    /** Whether the authenticated connection has brought everything the mediator took in before [moment] ([InboundDrain.isPast]). */
    fun hasReceivedAllBefore(moment: Long): Boolean = _isConnected.value && drain.isPast(moment)

    /** How long the queue of the authenticated connection has brought nothing more ([InboundDrain.quietMs]), 0 with no such connection. */
    fun queueQuietMs(): Long = if (_isConnected.value) drain.quietMs() else 0

    /**
     * Takes a queued delivery that a whistle link read from its own socket into the one inbound
     * pipeline the main socket's frames use, under the same budget. Journal, ratchet, allow-list,
     * ordering and handlers are the main pipeline's; only the ACK and the retire check are
     * [origin]'s. A false return means the pipeline has no room: the link drops the frame and
     * closes its socket, and the mediator redelivers.
     */
    override fun offer(frame: String, origin: InboundOrigin): Boolean = queues.offer(frame, origin)

    /** Queues a frame the listener received on the connection of [generation]; the default, the current one, serves the tests that feed frames without a socket. */
    @VisibleForTesting
    internal fun onInboundFrame(frame: String, generation: Int = connectionGeneration.get(), socket: WebSocket? = null) {
        queues.enqueue(frame, generation, socket)
    }

    /**
     * Writes [frame], a packed control frame, on the connection [connectionId] and on no other:
     * the frame carries that connection's nonce, and the mediator would refuse it on another as
     * `stale_session`. `MediatorControlClient` writes every control frame through here.
     *
     * The check and the write run under [stateLock], so no redial or [disconnect] lands between
     * them; OkHttp's send only enqueues. The write goes through [MediatorSender.write], like every frame the
     * app writes.
     *
     * @param connectionId the [connectionGeneration] of the connection the frame was built for, as
     *   the [ControlCorrelator] published it
     * @return what [WebSocket.send] returns; false, with nothing written, when [connectionId] is not
     *   the current connection, no connection is wanted, its socket is gone, or it is not
     *   authenticated
     * @throws FrameTooLargeException for a frame over the frame budget, which is not written and
     *   leaves the connection as it is
     */
    internal fun sendOnConnection(connectionId: Int, frame: String): Boolean {
        synchronized(stateLock) {
            val socket = webSocket
            if ((intentionalDisconnect && !closeExpected) || connectionGeneration.get() != connectionId || socket == null || !_isConnected.value) {
                Logger.d(TAG, "Control frame not written - its connection is gone")
                return false
            }
            return sender.write(socket, frame)
        }
    }

    /** How one turn of the dial loop ended. */
    private enum class DialAttempt { DONE, FAILED, ROUTE_NOT_READY }

    /**
     * Caller holds [stateLock]. Cancels any pending dial and starts one after [initialDelayMs],
     * retrying with backoff until a socket is handed to OkHttp or the connection is no longer
     * wanted. While the route is not up yet ([RouteNotReadyException]) no dial is made: the loop
     * asks again after the first delay, and the backoff does not move on.
     *
     * The loop is the only place a dial is retried. [performConnection] reports a failure by
     * returning it instead of scheduling a reconnect of its own: it runs inside this job, so a
     * reconnect it scheduled would find the job still active and be dropped, which would stop
     * reconnection for good after a single failed pack.
     *
     * The loop keeps [dialWaitingInBackoff] true exactly while it waits out a delay. It writes the
     * flag under the lock and only while still active: a job that is active under the lock is the
     * current [reconnectJob], because every cancel of it happens under the lock too.
     *
     * Before every attempt the loop checks [dialPauseLocked] and, while no usable network is known
     * or the app is in the background with no call engaged, ends without attempting. It clears
     * [reconnectJob] under the same lock, so the report or the foregrounding that ends the pause
     * finds no dial under way and starts one ([dialNowLocked]).
     */
    private fun startDialLocked(initialDelayMs: Long) {
        reconnectJob?.cancel()
        dialWaitingInBackoff = initialDelayMs > 0
        reconnectJob = coroutineScope.launch {
            var wait = initialDelayMs
            while (true) {
                if (wait > 0) {
                    delay(wait)
                    // A newer dial can cancel this one after the delay returned but before the
                    // lock was free. The flag is that dial's now, and so is the connection.
                    synchronized(stateLock) {
                        if (!isActive) return@launch
                        dialWaitingInBackoff = false
                    }
                }
                synchronized(stateLock) {
                    if (!isActive) return@launch
                    val pause = dialPauseLocked()
                    if (pause != null) {
                        Logger.i(TAG, pause)
                        dialWaitingInBackoff = false
                        reconnectJob = null
                        _isDialling.value = false
                        return@launch
                    }
                    _isDialling.value = true
                }
                val attempt = performConnection()
                if (attempt == DialAttempt.DONE) return@launch
                wait = synchronized(stateLock) {
                    // A newer dial can cancel this one between its failed attempt and this lock.
                    // It reset the backoff, and stepping it here would lengthen its first wait.
                    if (!isActive) return@launch
                    // A route that is not up yet has had its own wait and no dial: the backoff stays
                    val pause = if (attempt == DialAttempt.ROUTE_NOT_READY) BASE_RECONNECT_DELAY_MS else calculateReconnectDelay()
                    pause.also { dialWaitingInBackoff = it > 0 }
                }
                Logger.d(TAG, "No dial made or it failed - retrying in ${wait}ms")
            }
        }
    }

    /**
     * Makes one dial attempt: hands a socket to OkHttp. The AUTH is built on that socket, once the
     * mediator's hello has named the challenge it holds ([authenticate]).
     *
     * @return [DialAttempt.DONE] when the dial loop should stop, because a socket was handed to
     * OkHttp, the connection is no longer wanted, or the session is closing after a lock
     * ([LockDeadlineCheck]); otherwise why it goes on.
     */
    private suspend fun performConnection(): DialAttempt {
        try {
            // The app lock's deadline check, right before the attempt: after the backoff or the
            // network debounce, and before the mediator DID or the AUTH pack can use a key. A
            // session that is closing after a lock wants no connection, and its close disconnects.
            if (lockDeadlineCheck.lockIfDeadlinePassed()) {
                Logger.i(TAG, "Session locked - dial abandoned")
                return DialAttempt.DONE
            }

            // The dialer makes the dial ready before anything else: the clearnet one refuses a host no
            // pin names, the onion one waits for Tor. An attempt it cannot make is retried like any
            // other failed dial, on the same route.
            val dial = try {
                dialer.prepare(reconnectAttempts)
            } catch (e: RouteNotReadyException) {
                return DialAttempt.ROUTE_NOT_READY
            } ?: return DialAttempt.FAILED

            // Read again: the onion route may have waited for Tor, and the deadline passed meanwhile
            if (lockDeadlineCheck.lockIfDeadlinePassed()) {
                Logger.i(TAG, "Session locked - dial abandoned")
                return DialAttempt.DONE
            }

            val myDidForMediator = mediatorDidRepository.getOrCreateOwnMediatorDid()
            if (myDidForMediator.isNullOrEmpty()) {
                // Retry rather than giving up: without this the app sits disconnected until the
                // next auth-state transition, which for a logged-in user may never come.
                Logger.e(TAG, "Failed to get DID for mediator - will retry")
                return DialAttempt.FAILED
            }

            // A fresh id per attempt, deliberately not cached. AckTracker keys waiters by message
            // id and hands the same waiter to two registrations of the same id, so a reused AUTH id
            // across two in-flight sockets would let one ACK mark both authenticated.
            val authMessageId = UUID.randomUUID().toString()

            Logger.i(TAG, "🌐 ATTEMPTING WEBSOCKET CONNECTION")
            Logger.d(TAG, "🔐 DID for mediator: ${redact(myDidForMediator)}")

            // Read before the lock: a suspend call may not sit inside a synchronized block.
            val job = currentCoroutineContext()[Job]
            return synchronized(stateLock) {
                // A disconnect() that landed after the pack must not be undone by this dial, and a
                // newer dial that replaced this job owns the connection now.
                if (intentionalDisconnect || job?.isActive == false) {
                    Logger.i(TAG, "Connection no longer wanted - dial abandoned")
                    return@synchronized DialAttempt.DONE
                }
                // The person changed the route while the dial was made ready: the dial is not made
                // on the old one, and the route's change starts its own
                if (dial.route != currentRoute()) {
                    Logger.i(TAG, "The route changed - dial abandoned")
                    return@synchronized DialAttempt.DONE
                }
                Logger.i(TAG, "📡 Making WebSocket request to OkHttp (${dial.route.name.lowercase()} route)...")
                DiagLog.event(DiagCode.WS_DIAL, DiagKey.ROUTE to dial.route.ordinal)
                // Claim a generation before the socket exists, so the listener below can recognise
                // its own callbacks even if onOpen fires before the assignment lands. newWebSocket
                // only enqueues the call, so it is safe under the lock.
                val generation = connectionGeneration.incrementAndGet()
                mediatorClockOffset.reset()
                connectionAuth = ConnectionAuth(generation, authMessageId)
                val framesReceived = AtomicLong()
                webSocket = dial.open(
                    MediatorSocketListener(
                        generation, authMessageId, myDidForMediator, dial.route, framesReceived,
                        connection, socketHost, queues, mediatorClockOffset, clock, coroutineScope,
                    ),
                )
                network.onSocketDialled()
                socketFramesReceived = framesReceived
                // This dial is done once the socket is handed over, but its job stays active until
                // the coroutine returns. A socket that fails at once can reach scheduleReconnect()
                // in that gap, and must not mistake this job for a dial still pending.
                if (reconnectJob === job) reconnectJob = null
                DialAttempt.DONE
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Error during WebSocket connection: ${e.javaClass.simpleName}")
            return DialAttempt.FAILED
        }
    }

    /**
     * Wait for the mediator's hello, send the connection AUTH frame that echoes its challenge, and
     * wait for the mediator to ACK the AUTH's id.
     *
     * The challenge belongs to this socket alone, so every connection, a redial of the same DID
     * included, packs its own AUTH after its own hello: a captured AUTH names a challenge no other
     * socket has. A hello that does not come within [AppConstants.Mediator.HELLO_TIMEOUT_MS], and
     * an AUTH that cannot be packed, end the connection like an AUTH that is not ACKed.
     *
     * The connection only counts as usable once that ACK lands: until the mediator has stored our
     * DID, anything else we send is dropped on the floor.
     */
    private suspend fun authenticate(
        socket: WebSocket,
        generation: Int,
        authMessageId: String,
        authDid: String,
        hello: CompletableDeferred<String>,
        route: MediatorRoute,
        onAuthSending: () -> Unit,
    ) {
        val result = handshake.run(socket, authMessageId, authDid, hello, route, onAuthSending) {
            synchronized(stateLock) { connectionGeneration.get() == generation && webSocket === socket }
        }

        // The wait above can span a full disconnect()/connect() cycle or a redial, so re-check
        // ownership before touching any shared connection state, under the lock so that no
        // redial can slip in between the check and the write. The generation alone is not
        // enough: a socket that drops on its own keeps its generation and only loses the
        // [webSocket] field, so an ACK that landed just before the drop would otherwise mark a
        // connection with no socket as authenticated.
        synchronized(stateLock) {
            if (connectionGeneration.get() != generation || webSocket !== socket) {
                Logger.w(TAG, "AUTH result arrived for a superseded connection - discarding")
                socket.close(1000, "Superseded by a newer connection")
                return
            }

            when (result) {
                is AckResult.Acked -> {
                    // The session goes on record first, so whatever reacts to isConnected reads this
                    // connection's session, or none from a mediator before the mediator 1.2.8.
                    val session = connectionAuth?.takeIf { it.generation == generation }?.session
                    controlCorrelator.onAuthenticated(generation, session)
                    // This connection's session decides: a mediator that asks for a newer build
                    // than this one says so here, before the first forward is refused
                    updateGate.onAuthenticated(session?.minClient, session?.recommendedClient ?: 0, session?.latestClient ?: 0)
                    clock.onAuthenticated(generation)
                    drain.onAuthenticated(generation)
                    if (route == MediatorRoute.ONION) {
                        // The mediator took this account over the onion route: the next AUTH there
                        // offers the cheaper proof, until it asks for the dearer one again
                        routeStore?.setOnionEstablished(true)
                        powRedialed.set(false)
                        dialer.onAuthenticated()
                    }
                    _isConnected.value = true
                    reconnectAttempts = 0
                    ringWaits = false
                    Logger.i(TAG, "🎉 WEBSOCKET AUTHENTICATED - Ready to send and receive")
                    Logger.i(
                        TAG,
                        session?.let { "Mediator session lists ${it.features.size} feature(s)" }
                            ?: "No mediator session - no control frame on this connection",
                    )
                    inbound.schedulePrune(generation)
                }
                is AckResult.TimedOut, is AckResult.NotConnected, is AckResult.Failed, is AckResult.Nacked -> {
                    Logger.e(TAG, "❌ WEBSOCKET AUTH FAILED ($result) - dropping socket and retrying")
                    DiagLog.event(
                        DiagCode.WS_AUTH_REFUSED,
                        DiagKey.REASON to when (result) {
                            is AckResult.TimedOut -> 0
                            is AckResult.NotConnected -> 1
                            is AckResult.Failed -> 2
                            else -> 3
                        },
                    )
                    _isConnected.value = false
                    socket.close(1000, "Authentication not acknowledged")
                    // Drive the reconnect here rather than waiting for onClosed: a socket that never
                    // finished opening may never deliver that callback, which would strand the app
                    // with no connection and nothing scheduled.
                    handleDisconnection(generation)
                }
            }
        }
    }

    /**
     * The onion listener asked for a dearer proof of work than the one the AUTH of the connection of
     * [generation] carried: the account is no longer known to it as one it has seen. The mark that it
     * had accepted this account is cleared, and the first such answer redials at once, with the dearer
     * proof; a second one before a connection authenticates goes through the backoff like any failure.
     */
    private fun onPowRequired(socket: WebSocket, generation: Int) {
        synchronized(stateLock) {
            if (intentionalDisconnect || connectionGeneration.get() != generation) return
            routeStore?.setOnionEstablished(false)
            if (powRedialed.compareAndSet(false, true)) {
                forceReconnectLocked(generation, "The onion listener asked for a proof of work", cancelSocket = true)
            } else {
                socket.cancel()
                handleDisconnection(generation)
            }
        }
    }

    /**
     * The mediator closed the connection with 4001: the account moved to a phone with a newer
     * `device_epoch`. Records it, and stands every dial down for good: no backoff retry, no
     * liveness redial, no network redial, and [connect] refuses from now on. Idempotent; the
     * disconnection that follows finds the intentional flag and schedules nothing.
     */
    private fun onSuperseded() {
        Logger.w(TAG, "Account superseded by another phone - connection stopped for good")
        supersededState?.markSuperseded()
        synchronized(stateLock) {
            intentionalDisconnect = true
            _isDialling.value = false
            reconnectJob?.cancel()
            reconnectJob = null
            livenessJob?.cancel()
            livenessJob = null
            network.cancelRedial()
        }
    }

    /**
     * Handles the loss of the connection of [generation] and schedules a reconnect.
     *
     * The callers checked [generation] already, but a redial or a disconnect() can land between
     * that check and this lock, so it is checked again here: a socket that lost that race must not
     * null out the handle of the socket that replaced it.
     */
    private fun handleDisconnection(generation: Int) {
        synchronized(stateLock) {
            if (connectionGeneration.get() != generation) {
                Logger.i(TAG, "Disconnect of a superseded connection - ignored")
                return
            }
            webSocket = null
            network.onSocketEnded()
            _isConnected.value = false
            _isSocketOpen.value = false
            ackTracker.failAll("WebSocket disconnected")
            connectionAuth = null
            // An answer the mediator sent just before it ended the socket is still in the control lane: the waiters fail behind it
            controlCorrelator.onConnectionDropped(generation)
            if (!queues.endConnection(generation)) controlCorrelator.onConnectionEnded(generation)

            // A close we asked for still drives onClosed. Reconnecting here would resurrect the
            // socket moments after logout, leaving the device registered with the mediator.
            if (intentionalDisconnect) {
                Logger.i(TAG, "Disconnect was intentional - not scheduling a reconnect")
                return
            }
            scheduleReconnect()
        }
    }

    /**
     * Schedule reconnection with exponential backoff, unless no connection is wanted or a dial is
     * already pending.
     */
    private fun scheduleReconnect() {
        synchronized(stateLock) {
            if (intentionalDisconnect || reconnectJob?.isActive == true) return

            val delay = calculateReconnectDelay()
            Logger.d(TAG, "Scheduling reconnect in ${delay}ms")
            DiagLog.event(DiagCode.WS_RECONNECT, DiagKey.ATTEMPT to DiagLog.bucket(reconnectAttempts.toLong()))
            startDialLocked(delay)
        }
    }

    /**
     * Caller holds [stateLock]. Retires the socket of [expectedGeneration] and dials a new one at
     * once, with the backoff reset; nothing happens when no connection is wanted or that
     * connection has already been replaced.
     *
     * The generation is claimed before the old socket is touched, so the old socket's late
     * callbacks find themselves superseded and cannot tear down the new one.
     *
     * @param cancelSocket true to drop the old socket at once, for one that stopped answering and
     * would not complete a close handshake; false to close it gracefully, for one that may still
     * work but sits on a network that is no longer the default.
     */
    private fun forceReconnectLocked(expectedGeneration: Int, reason: String, cancelSocket: Boolean) {
        if (intentionalDisconnect || connectionGeneration.get() != expectedGeneration) {
            Logger.d(TAG, "Redial skipped: the connection was replaced or is no longer wanted")
            return
        }
        Logger.w(TAG, "Redialling: $reason")
        connectionGeneration.incrementAndGet()

        val old = webSocket
        webSocket = null
        network.onSocketEnded()
        _isConnected.value = false
        _isSocketOpen.value = false
        ackTracker.failAll("WebSocket redialled: $reason")
        connectionAuth = null
        controlCorrelator.onConnectionEnded(expectedGeneration)

        if (cancelSocket) old?.cancel() else old?.close(1000, reason)

        reconnectAttempts = 0
        startDialLocked(0)
    }

    /**
     * Calculate reconnect delay with exponential backoff and jitter ([reconnectDelayMs]), or none for the
     * first failed dial of an answered ring ([connectForRing]). Caller holds [stateLock].
     */
    private fun calculateReconnectDelay(): Long {
        val atOnce = ringWaits && currentRoute() == MediatorRoute.ONION
        ringWaits = false
        val delay = if (atOnce) 0 else reconnectDelayMs(reconnectAttempts, reconnectRandom())
        reconnectAttempts++
        return delay
    }

    /** Marks [generation] as the current, authenticated connection, as an accepted AUTH ACK does. For the tests. */
    @VisibleForTesting
    internal fun markAuthenticatedForTest(generation: Int = connectionGeneration.get()) {
        connectionGeneration.set(generation)
        clock.onAuthenticated(generation)
        drain.onAuthenticated(generation)
        _isConnected.value = true
    }

    /** What the inbound pipeline holds now: frames, and their characters. For the tests. */
    @VisibleForTesting
    internal fun inboundQueued(): Pair<Int, Long> = queues.queued()

    /** How many frames the budget has refused. For the tests. */
    @VisibleForTesting
    internal fun inboundDroppedCount(): Int = queues.droppedCount()

    /** How many frames Navia refused as expired or not yet valid. For the tests. */
    @VisibleForTesting
    internal fun timeDroppedCount(): Int = decoder.timeDroppedCount()
}
