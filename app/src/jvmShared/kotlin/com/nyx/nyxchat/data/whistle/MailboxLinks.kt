package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.call.CallControlTypes
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.ReceiveDidAttributesReader
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.websocket.InboundDeliveries
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.devices.ClosedRefusal
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.whistle.MailboxLinkState
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.model.WhistleLinkState
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** The mailbox [did] has had everything the mediator held for it when its link authenticated, at [since]. */
data class QuietMailbox(val did: String, val since: Long)

/**
 * The owner of the mailbox links (`docs/protocols/mailboxes.md`): one [WhistleLink] of kind
 * [LinkKind.MAILBOX] per mailbox DID, each on its own socket and its own Tor isolation key, made when
 * something first asks for it. Two mailboxes never share a socket, a circuit or a frame. Like
 * [WhistleLinks] it holds no reference to the main socket, and its only way out is the
 * [WhistleSocketFactory].
 *
 * It dials only for a reason: a send, a wake, a pin. Nothing here decides which mailboxes are worth
 * a dial; the scheduler that does is a caller of [wake], [pin] and [wakeAfter]. A link closes after
 * [AppConstants.Mailbox.LINK_IDLE_CLOSE_MS] with no traffic, and closes when the app leaves the foreground.
 *
 * A send into a link that is not authenticated packs nothing, wakes the link and answers
 * [AckResult.NotConnected]; it never falls back to the main socket. Each authentication is announced
 * on [authentications], so what waited for the link can be sent.
 */
@Singleton
class MailboxLinks internal constructor(
    private val tor: TorController,
    private val bridges: TorBridgeStore,
    private val sockets: WhistleSocketFactory,
    private val pow: PowSolver,
    private val navia: NaviaManager,
    private val deliveries: InboundDeliveries,
    private val visibility: AppVisibility,
    private val registry: MailboxRegistry,
    private val attributes: dagger.Lazy<ReceiveDidAttributesReader>,
    private val receipts: dagger.Lazy<DeliveredReceiptQueue>,
    private val lockDeadline: dagger.Lazy<LockDeadlineCheck>,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val random: Random,
    /** Whether the phone is at Maximum, where a [MailboxReach] binds what is written. */
    private val maximum: suspend () -> Boolean = { false },
    private val spreadLine: SpreadLine = SpreadLine(),
    private val closedRefusal: dagger.Lazy<ClosedRefusal>? = null,
) : WhistleWire,
    WhistleControl,
    MailboxLinkState {

    @Inject
    internal constructor(
        tor: TorController,
        bridges: TorBridgeStore,
        sockets: WhistleSocketFactory,
        pow: PowSolver,
        navia: NaviaManager,
        deliveries: InboundDeliveries,
        visibility: AppVisibility,
        registry: MailboxRegistry,
        attributes: dagger.Lazy<ReceiveDidAttributesReader>,
        receipts: dagger.Lazy<DeliveredReceiptQueue>,
        lockDeadline: dagger.Lazy<LockDeadlineCheck>,
        @WebSocketScope scope: CoroutineScope,
        mode: dagger.Lazy<MaxAnonymityMode>,
        spreadLine: SpreadLine,
        closedRefusal: dagger.Lazy<ClosedRefusal>,
    ) : this(
        tor, bridges, sockets, pow, navia, deliveries, visibility, registry, attributes, receipts, lockDeadline, scope,
        System::currentTimeMillis, Random.Default, { mode.get().let { it.isLevelChosen && it.isOn() } }, spreadLine, closedRefusal,
    )

    private val links = ConcurrentHashMap<String, WhistleLink>()

    private val marked = ConcurrentHashMap<String, Long>()

    private val callAuthLocks = ConcurrentHashMap<String, Mutex>()

    private val authenticated = MutableSharedFlow<String>(extraBufferCapacity = AUTHENTICATIONS_BUFFER)

    private val sessionOpen = MutableStateFlow(false)

    @Volatile private var sessionJob: Job? = null

    @Volatile private var torAsk: Job? = null

    /** The links a live call holds: they stay up in the background and are not closed with it. */
    private val callPins = ConcurrentHashMap.newKeySet<String>()

    /** The stay-connected service runs: a wake-log hit may dial in the background. */
    @Volatile var stayConnected = false

    private val sent = MutableSharedFlow<String>(extraBufferCapacity = AUTHENTICATIONS_BUFFER)

    private val frames = MutableSharedFlow<String>(extraBufferCapacity = TRAFFIC_BUFFER)

    /** The DID of each mailbox whose link has just authenticated, so what waited for the link can start again. */
    override val authentications: SharedFlow<String> get() = authenticated

    /** The DID of each mailbox a send is about to use, so the scheduler that keeps the links few counts it. */
    val sends: SharedFlow<String> get() = sent

    /** The DID of each mailbox that carried a frame, either way. */
    val traffic: SharedFlow<String> get() = frames

    private val quieted = MutableSharedFlow<QuietMailbox>(extraBufferCapacity = AUTHENTICATIONS_BUFFER)

    /** Each mailbox whose link closed because nothing more came on it. */
    val quiet: SharedFlow<QuietMailbox> get() = quieted

    // the session

    /** Starts following the app's visibility. */
    fun onSessionOpen() {
        sessionOpen.value = true
        sessionJob?.cancel()
        sessionJob = scope.launch {
            launch { visibility.starts.collect { onForeground() } }
            launch { visibility.stops.collect { onBackground() } }
        }
    }

    /** Every socket closes and the session's hold on Tor ends: the session ended (lock, logout). No new dial. */
    suspend fun onSessionClosed() {
        sessionOpen.value = false
        sessionJob?.cancel()
        sessionJob = null
        torAsk?.cancel()
        val ended = links.values.toList()
        links.clear()
        ended.forEach {
            it.shutDown()
            releasePorts(it.whistleDid)
        }
        // The wake stream's hold stays: with the app closed it is what the notifications run on
        withContext(NonCancellable) { tor.endSession() }
    }

    /** Each link dials again after a random 0 to 3 s of its own, so the links do not come up on one beat. */
    private fun onForeground() {
        links.values.forEach { link ->
            scope.launch {
                delay(jitter())
                if (visibility.isVisible()) link.resume()
            }
        }
    }

    private fun jitter(): Long = random.nextLong(TRANSITION_JITTER_MAX_MS + 1)

    /** Writes out the receipts and the frames the links hold, then closes every socket: a mailbox does not dial from the background. */
    private suspend fun onBackground() {
        try {
            withTimeoutOrNull(RECEIPT_FLUSH_WAIT_MS) { receipts.get().flushNow() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.d(TAG, "Delivered receipts not flushed (${e.javaClass.simpleName})")
        }
        withTimeoutOrNull(WRITES_WAIT_MS) {
            coroutineScope { links.values.forEach { launch { it.awaitWrites() } } }
        }
        if (visibility.isVisible()) return
        links.entries.filter { it.key !in callPins }.forEach { (did, link) ->
            scope.launch {
                delay(jitter())
                if (!visibility.isVisible() && did !in callPins) {
                    link.suspendForBackground()
                    // A call that pinned the link between the check and the suspend still holds it
                    if (did in callPins) link.resume()
                }
            }
        }
    }

    private fun askTor() {
        if (!sessionOpen.value || !(visibility.isVisible() || stayConnected || callPins.isNotEmpty())) return
        if (torAsk?.isActive == true) return
        torAsk = scope.launch {
            try {
                tor.start(bridges::choice, TorHold.MAILBOXES)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Tor could not be asked to start (${e.javaClass.simpleName})")
            }
        }
    }

    /** Whether Tor is up, so that a link can be dialled; it is asked to start when not. */
    fun torReady(): Boolean {
        if (tor.status.value == TorStatus.Ready) return true
        askTor()
        return false
    }

    /** Returns once [torReady]. */
    suspend fun awaitTor() {
        while (!torReady()) withTimeoutOrNull(AppConstants.Whistle.TOR_START_REPEAT_MS) { tor.status.first { it == TorStatus.Ready } }
    }

    /** Drops the [dial] that did not bring the link of [mailboxDid] up. What the link owes, as a send of the person's does, still dials it. */
    fun giveUp(mailboxDid: String) {
        links[mailboxDid]?.giveUp()
    }

    // links

    /** Hands [action] the link of [mailboxDid]; a link that ended idle a moment before is replaced once. */
    private fun withLink(mailboxDid: String, action: (WhistleLink) -> Unit) {
        // A mailbox closed on the mediator is re-admitted there as a new account when its link authenticates, with no row left to close it
        if (registry.isGone(mailboxDid)) return
        repeat(2) {
            val link = linkFor(mailboxDid)
            action(link)
            if (!link.endedIdle) return
        }
    }

    private fun linkFor(mailboxDid: String): WhistleLink = links.computeIfAbsent(mailboxDid) {
        val link = WhistleLink(
            whistleDid = mailboxDid,
            account = registry,
            sockets = sockets,
            pow = pow,
            navia = navia,
            deliveries = deliveries,
            torStatus = tor.status,
            requestTor = ::askTor,
            onAuthenticated = {
                authenticated.tryEmit(it)
                scope.launch { syncCallAuth(it) }
            },
            onDrained = ::onDrained,
            onTraffic = { did ->
                frames.tryEmit(did)
                val now = clock()
                // The table keeps when a mailbox last carried a frame, for the sweep's weekly or daily period: a write a minute is enough
                val last = marked[did]
                if (last == null || now - last >= MARK_EVERY_MS) {
                    marked[did] = now
                    scope.launch { registry.markTraffic(did, now) }
                }
            },
            onQuiet = { did, authenticatedAt -> quieted.tryEmit(QuietMailbox(did, authenticatedAt)) },
            scope = scope,
            clock = clock,
            random = random,
            spreadLine = spreadLine,
            onClosedRefusal = { scope.launch { closedRefusal?.get()?.take(mailboxDid, it) } },
        )
        if (!visibility.isVisible() && mailboxDid !in callPins) {
            link.suspendForBackground()
            if (mailboxDid in callPins) link.resume()
        }
        link
    }

    private fun onDrained(link: WhistleLink) {
        links.remove(link.whistleDid, link)
        releasePorts(link.whistleDid)
    }

    /** Gives back every Tor port a mailbox holds: its link's own and each key under its DID, such as the `/blob` key of its attachment bytes. */
    private fun releasePorts(mailboxDid: String) {
        PORT_KEY_SUFFIXES.forEach { sockets.release(mailboxDid + it) }
    }

    // WhistleWire

    override suspend fun carries(did: String): Boolean = navia.isMailboxDidIfOpen(did)

    suspend fun owns(did: String): Boolean = registry.isMailbox(did)

    /** Whether a frame from [did] that needs no pack must stay off the main socket: a mailbox DID, or one that cannot be told from it. */
    suspend fun mustStayOffMain(did: String): Boolean = registry.isMailboxOrUnknown(did)

    suspend fun hasAny(): Boolean = registry.hasAny()

    override fun isUp(whistleDid: String): Boolean = links[whistleDid]?.isAuthenticated == true

    /** What the mediator said of the link of [mailboxDid], or null while it is down. */
    fun session(mailboxDid: String): MediatorSession? = links[mailboxDid]?.mediatorSession

    fun open(): List<String> = links.filterValues { it.isAuthenticated }.keys.toList()

    override fun wake(whistleDid: String) = bringUp(whistleDid) { it.wake(onScreen = visibility.isVisible()) }

    private fun bringUp(whistleDid: String, ask: (WhistleLink) -> Unit) {
        if (!sessionOpen.value) return
        askTor()
        withLink(whistleDid, ask)
    }

    override suspend fun send(whistleDid: String, to: String, envelope: String, openNavia: Boolean, dial: Boolean): AckResult {
        val reach = reach()
        // Work that another mailbox caused, or none, writes nothing here
        if (reach != null && reach.mailbox != whistleDid) return AckResult.NotConnected
        val mayDial = dial && reach == null
        // A send that may not dial tells the scheduler nothing: a send it hears of dials
        if (mayDial) sent.tryEmit(whistleDid)
        val link = links[whistleDid]?.takeIf { it.isAuthenticated }
        if (link == null) {
            if (mayDial) wake(whistleDid)
            return AckResult.NotConnected
        }
        val packed = if (openNavia) navia.packWhistleRouted(envelope, whistleDid, to) else navia.packWhistleRoutedIfOpen(envelope, whistleDid, to)
        return link.send(packed, AppConstants.Whistle.SEND_CONFIRM_TIMEOUT_MS)
    }

    override suspend fun sendUnconfirmed(whistleDid: String, to: String, envelope: String, openNavia: Boolean): Boolean {
        if (excluded(whistleDid)) return false
        val link = links[whistleDid]?.takeIf { it.isAuthenticated } ?: return false
        val packed = if (openNavia) navia.packWhistleRouted(envelope, whistleDid, to) else navia.packWhistleRoutedIfOpen(envelope, whistleDid, to)
        return link.sendUnconfirmed(packed)
    }

    /**
     * Sends [frame], packed from a mailbox DID and sealed to its recipient, on the socket of
     * [mailboxDid]: a message, an invite or the rebind of a chat that moves onto a mailbox. The mediator
     * sees only that this mailbox forwards a sealed frame. The link is brought up first; when it does
     * not come up nothing is written and the answer is [AckResult.NotConnected]. The frame never goes on
     * another socket.
     */
    suspend fun sendVia(mailboxDid: String, frame: RoutedFrame, timeoutMs: Long = AppConstants.Whistle.SEND_CONFIRM_TIMEOUT_MS): AckResult {
        if (excluded(mailboxDid)) return AckResult.NotConnected
        if (reach() == null) sent.tryEmit(mailboxDid)
        if (!dial(mailboxDid)) return AckResult.NotConnected
        val link = links[mailboxDid]?.takeIf { it.isAuthenticated } ?: return AckResult.NotConnected
        return link.sendRouted(frame, timeoutMs)
    }

    override fun retire(whistleDid: String) {
        links[whistleDid]?.retire()
    }

    override fun holdFor(whistleDid: String, millis: Long) {
        if (sessionOpen.value) withLink(whistleDid) { it.holdFor(millis) }
    }

    override fun wakeAfter(whistleDid: String, millis: Long) {
        scope.launch {
            if (millis > 0L) delay(millis)
            if (isUp(whistleDid)) authenticated.tryEmit(whistleDid) else wake(whistleDid)
        }
    }

    // control and screens

    /**
     * Sends one control frame of [type] from the mailbox [whistleDid] on its own link and waits up to [timeoutMs]
     * for its answer, as [WhistleControl.request] does for a whistle. Never on another socket.
     */
    override suspend fun request(whistleDid: String, type: String, requires: Set<MediatorFeature>, members: JSONObject, timeoutMs: Long): ControlReply {
        val reach = reach()
        val link = links[whistleDid]?.takeIf { it.isAuthenticated && (reach == null || reach.mailbox == whistleDid) }
        if (link == null) {
            if (reach == null) wake(whistleDid)
            return ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), 0)
        }
        return link.request(type, requires, members, timeoutMs)
    }

    /**
     * Brings the link of [mailboxDid] up and returns once it is authenticated; false when it did not come up within [DIAL_WAIT_MS].
     * A wake-log hit ([forHit]) dials in the background too, while the stay-connected service runs; any other dial waits for the app to be on screen.
     */
    suspend fun dial(mailboxDid: String, forHit: Boolean = false): Boolean {
        // Work the person did not ask for brings no link up
        reach()?.let { return it.mailbox == mailboxDid && isUp(mailboxDid) }
        if (isUp(mailboxDid)) return true
        if (forHit && !visibility.isVisible()) {
            if (!stayConnected || !sessionOpen.value) return false
            // A key acts in the background only on a session whose lock deadline has not passed
            if (lockDeadline.get().lockIfDeadlinePassed()) return false
            askTor()
            withLink(mailboxDid) { it.dialAskedInBackground() }
            return withTimeoutOrNull(DIAL_WAIT_MS) { state(mailboxDid).first { it is WhistleLinkState.Authenticated } } != null
        }
        val up = withTimeoutOrNull(DIAL_WAIT_MS) {
            sessionOpen.first { it }
            bringUp(mailboxDid) { it.dialAsked() }
            state(mailboxDid).first { it is WhistleLinkState.Authenticated }
        } != null
        if (!up) links[mailboxDid]?.dialLeft()
        return up
    }

    /**
     * Gives the mediator the verifier of the ring token of [mailboxDid], or clears it, by `call-auth` on that mailbox's own link:
     * the verifier when its conversation is an ACTIVE DIRECT one that is not blocked, `null` otherwise
     * (`docs/protocols/calls.md`, "Mediator control plane"). It runs when the link authenticates and when the conversation
     * turns ACTIVE, is blocked or is unblocked. A link that is not up is not dialled for a verifier, as the next authentication
     * sends it; it is woken when the change clears the verifier (a block), so a ring token never outlives the block while the link is down.
     */
    suspend fun syncCallAuth(mailboxDid: String) {
        if (registry.isGone(mailboxDid) || excluded(mailboxDid)) return
        if (!isUp(mailboxDid)) {
            val clears = try {
                attributes.get().attributesFor(mailboxDid, AdvertiseRequest.Changed)?.call != true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                true
            }
            // The authentication that follows reads the same attributes and sends call-auth null
            if (clears && reach() == null) wake(mailboxDid)
            return
        }
        callAuthLocks.computeIfAbsent(mailboxDid) { Mutex() }.withLock {
            val verifier = try {
                val attrs = attributes.get().attributesFor(mailboxDid, AdvertiseRequest.Changed)
                attrs?.callPeer?.takeIf { attrs.call == true }?.let { Base64Url.encode(navia.callVerifierIfOpen(mailboxDid, it)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NaviaClosedException) {
                // Not an answer about the mailbox: clearing the verifier would end its calls, so nothing is sent and the next sync tries again
                Logger.d(TAG, "Call-auth of a mailbox not sent: Navia is closed")
                return@withLock
            } catch (e: Exception) {
                // Type only: a Room or pack error can quote a DID
                Logger.w(TAG, "No call verifier for a mailbox (${e.javaClass.simpleName}); clearing it")
                null
            }
            val members = JSONObject().put("call_auth", verifier ?: JSONObject.NULL)
            val reply = request(mailboxDid, CallControlTypes.CALL_AUTH, setOf(MediatorFeature.CALL), members, AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS)
            if (reply.result != ControlResult.Acked) {
                Logger.d(TAG, "The call-auth of a mailbox was not acknowledged: ${reply.result.javaClass.simpleName}")
            }
        }
    }

    private suspend fun reach(): MailboxReach? = MailboxReach.current()?.takeIf { maximum() }

    /** Whether the work in hand may not write [mailboxDid] ([MailboxReach]). */
    private suspend fun excluded(mailboxDid: String): Boolean = reach()?.let { it.mailbox != mailboxDid } == true

    /** Stops asking for the link of [mailboxDid]; it closes once idle. */
    fun hangUp(mailboxDid: String) {
        links[mailboxDid]?.release()
    }

    /** Takes the socket of [mailboxDid] away, a pinned one too: the link-up that follows is a new one ([WhistleLink.drop]). */
    fun drop(mailboxDid: String) {
        links[mailboxDid]?.drop()
    }

    /** Whether a call holds the link of [mailboxDid]. */
    fun isInCall(mailboxDid: String): Boolean = mailboxDid in callPins

    /** Where the link of [mailboxDid] stands. */
    fun state(mailboxDid: String): Flow<WhistleLinkState> = linkFor(mailboxDid).state

    /** Keeps the link of [mailboxDid] up while its chat is on screen. */
    fun pin(mailboxDid: String) {
        if (!sessionOpen.value) return
        askTor()
        withLink(mailboxDid) { it.pin() }
    }

    fun unpin(mailboxDid: String) {
        links[mailboxDid]?.unpin()
    }

    /** Holds the link of [mailboxDid] for the life of a call: it stays up, in the background too, until [unpinForCall]. */
    fun pinForCall(mailboxDid: String) {
        if (!sessionOpen.value || !callPins.add(mailboxDid)) return
        askTor()
        withLink(mailboxDid) {
            it.resume()
            it.pin()
        }
    }

    /** Releases the call's hold; a link left behind in the background without stay-connected goes back to sleep. */
    fun unpinForCall(mailboxDid: String) {
        if (!callPins.remove(mailboxDid)) return
        unpin(mailboxDid)
        if (!visibility.isVisible() && !stayConnected) links[mailboxDid]?.suspendForBackground()
    }

    private companion object {
        const val TAG = "MailboxLinks"
        const val AUTHENTICATIONS_BUFFER = 16
        const val TRAFFIC_BUFFER = 64
        const val MARK_EVERY_MS = 60_000L

        /** What follows a mailbox DID in the isolation key of each port it may hold. */
        val PORT_KEY_SUFFIXES = listOf("", "/blob")

        /** The most a link waits, at random, before it closes or dials on a change of the app's visibility. */
        const val TRANSITION_JITTER_MAX_MS = 3_000L
        const val RECEIPT_FLUSH_WAIT_MS = 3_000L
        const val WRITES_WAIT_MS = 1_000L
        const val DIAL_WAIT_MS = 90_000L
    }
}
