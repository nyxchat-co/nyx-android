package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.websocket.InboundDeliveries
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.whistle.WhistleDids
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.WhistleTransport
import com.nyx.nyxchat.domain.whistle.model.LinkedWhistle
import com.nyx.nyxchat.domain.whistle.model.WhistleLinkState
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * The owner of the whistle links (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): one [WhistleLink]
 * per whistle account, made when something first asks for it. It is the whistle side of the app's
 * network: it is [WhistleWire] for the data layer and [WhistleTransport] for the screens, and it
 * holds no reference to the main socket, its repository, its control client, the advertise writer
 * or the app's shared HTTP client. Its only way out is the [WhistleSocketFactory].
 *
 * **Lifecycle.** The links live with the session: [onSessionOpen] starts watching the app's
 * visibility and [onSessionClosed] (lock, logout) retires every origin, closes every socket and
 * ends the session's hold on Tor. On each return to the foreground, when the user has whistles that are not closed, Tor is
 * asked to start and awake, and each link polls once, in random order: the first after a random
 * [AppConstants.Whistle.POLL_FIRST_MIN_MS]..[AppConstants.Whistle.POLL_FIRST_MAX_MS], each next one a random
 * [AppConstants.Whistle.POLL_GAP_MIN_MS]..[AppConstants.Whistle.POLL_GAP_MAX_MS] after the one before. With no
 * whistle, Tor is never started here. In the background the links close and Tor sleeps, once the
 * `delivered` receipts held for them have been written and the sockets have taken them (for a second
 * at most). There is no push and no background work for a whistle.
 *
 * **Sends never wait on their caller.** A send into a link that is not authenticated packs nothing,
 * wakes the link and answers [AckResult.NotConnected]; the row stays queued and the link, once
 * authenticated, hands the owed work to [WhistleRepository.onLinkUp].
 *
 * [retire] ends a whistle's link after it has drained and gives its Tor port back, once.
 */
@Singleton
class WhistleLinks internal constructor(
    private val tor: TorController,
    private val bridges: TorBridgeStore,
    private val sockets: WhistleSocketFactory,
    private val pow: PowSolver,
    private val navia: NaviaManager,
    private val deliveries: InboundDeliveries,
    private val visibility: AppVisibility,
    private val whistles: dagger.Lazy<WhistleRepository>,
    private val receipts: dagger.Lazy<DeliveredReceiptQueue>,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val random: Random,
    private val spreadLine: SpreadLine = SpreadLine(),
) : WhistleWire,
    WhistleControl,
    WhistleTransport,
    WhistleSession,
    WhistleDids {

    @Inject
    constructor(
        tor: TorController,
        bridges: TorBridgeStore,
        sockets: WhistleSocketFactory,
        pow: PowSolver,
        navia: NaviaManager,
        deliveries: InboundDeliveries,
        visibility: AppVisibility,
        whistles: dagger.Lazy<WhistleRepository>,
        receipts: dagger.Lazy<DeliveredReceiptQueue>,
        @WebSocketScope scope: CoroutineScope,
        spreadLine: SpreadLine,
    ) : this(
        tor, bridges, sockets, pow, navia, deliveries, visibility, whistles, receipts, scope,
        { System.nanoTime() / 1_000_000 }, Random.Default, spreadLine,
    )

    private val links = ConcurrentHashMap<String, WhistleLink>()

    private val authenticated = MutableSharedFlow<String>(extraBufferCapacity = AUTHENTICATIONS_BUFFER)

    @Volatile private var sessionOpen = false

    @Volatile private var sessionJob: Job? = null

    @Volatile private var pollJob: Job? = null

    @Volatile private var torAsk: Job? = null

    // the session

    /** Starts following the app's visibility. Called once the session's handlers are registered. */
    override fun onSessionOpen() {
        sessionOpen = true
        sessionJob?.cancel()
        sessionJob = scope.launch {
            launch { visibility.starts.collect { onForeground() } }
            launch { visibility.stops.collect { onBackground() } }
        }
    }

    /**
     * Ends the links with the session: every origin is retired first (so a frame still in the pipeline
     * gets no handler and no ACK), the sockets close, and Tor stops. Returns once Tor has stopped.
     * Called before the message handlers are removed.
     */
    override suspend fun onSessionClosed() {
        sessionOpen = false
        sessionJob?.cancel()
        sessionJob = null
        pollJob?.cancel()
        torAsk?.cancel()
        val ended = links.values.toList()
        links.clear()
        ended.forEach { it.shutDown() }
        withContext(NonCancellable) { tor.endSession() }
    }

    private suspend fun onForeground() {
        // The flag follows the app's visibility, whistles or not: a client started later (the Tor settings, the directory) must not inherit a sleep from an earlier background
        tor.setDormant(false)
        val linked = try {
            linked()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The whistles could not be listed (${e.javaClass.simpleName})")
            return
        }
        if (linked.isEmpty()) return
        askTor()
        // The links stopped by the background dial again for what they hold a reason for: a thread on
        // screen reconnects at once. Every other link polls once, in random order
        val ordered = linked.shuffled(random)
        pollJob?.cancel()
        links.values.forEach { it.resume() }
        pollJob = scope.launch {
            for ((index, entry) in ordered.withIndex()) {
                val wait = if (index == 0) {
                    random.nextLong(AppConstants.Whistle.POLL_FIRST_MIN_MS, AppConstants.Whistle.POLL_FIRST_MAX_MS + 1)
                } else {
                    random.nextLong(AppConstants.Whistle.POLL_GAP_MIN_MS, AppConstants.Whistle.POLL_GAP_MAX_MS + 1)
                }
                delay(wait)
                linkFor(entry.whistleDid).poll()
            }
        }
        for (entry in ordered) links[entry.whistleDid]?.takeIf { it.hasPin }?.wake()
    }

    private suspend fun onBackground() {
        pollJob?.cancel()
        flushReceipts()
        awaitWrites()
        // The app came back while the receipts went out: its foreground has run, and these links are wanted
        if (visibility.isVisible()) return
        links.values.forEach { it.suspendForBackground() }
        tor.setDormant(true)
    }

    /**
     * Sends the `delivered` receipts still held, before the links close: a whistle's receipt is
     * written on its link, and a link that has been stopped drops it, so the flush goes first and
     * the links wait for it, for at most [RECEIPT_FLUSH_WAIT_MS].
     */
    private suspend fun flushReceipts() {
        try {
            withTimeoutOrNull(RECEIPT_FLUSH_WAIT_MS) { receipts.get().flushNow() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.d(TAG, "Delivered receipts not flushed (${e.javaClass.simpleName})")
        }
    }

    /** Gives every link up to [WRITES_WAIT_MS] to write out what it holds: a socket that is stopped first loses its queue. */
    private suspend fun awaitWrites() {
        withTimeoutOrNull(WRITES_WAIT_MS) {
            coroutineScope { links.values.forEach { launch { it.awaitWrites() } } }
        }
    }

    /** Asks Tor to start, unless the app is in the background, where nothing of a whistle runs. */
    private fun askTor() {
        if (!sessionOpen || !visibility.isVisible()) return
        if (torAsk?.isActive == true) return
        // The whistles' own hold, kept until the session ends: the Tor screen's release never stops what a whistle needs
        torAsk = scope.launch {
            try {
                tor.start(bridges::choice, TorHold.WHISTLES)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Tor could not be asked to start (${e.javaClass.simpleName})")
            }
        }
    }

    // links

    private fun linkFor(whistleDid: String): WhistleLink = links.computeIfAbsent(whistleDid) {
        val link = WhistleLink(
            whistleDid = whistleDid,
            account = WhistleAccount(navia),
            sockets = sockets,
            pow = pow,
            navia = navia,
            deliveries = deliveries,
            torStatus = tor.status,
            requestTor = ::askTor,
            onAuthenticated = ::onAuthenticated,
            onDrained = ::onDrained,
            scope = scope,
            clock = clock,
            random = random,
            spreadLine = spreadLine,
        )
        // A link made while the app is in the background keeps what it is asked for until the foreground
        if (!visibility.isVisible()) link.suspendForBackground()
        link
    }

    private suspend fun onAuthenticated(whistleDid: String) {
        authenticated.tryEmit(whistleDid)
        // The control outbox is the main account's and is never flushed here: whistle threads have
        // no row in it, and a flush at this instant would tie the main socket's sends to a whistle's AUTH
        whistles.get().onLinkUp(whistleDid)
    }

    private fun onDrained(link: WhistleLink) {
        links.remove(link.whistleDid, link)
        sockets.release(link.whistleDid)
    }

    private suspend fun linked(): List<LinkedWhistle> = whistles.get().linkedWhistles()

    // WhistleWire

    override suspend fun carries(did: String): Boolean = navia.isWhistleDidIfOpen(did)

    override suspend fun isWhistleOrUnknown(did: String): Boolean = try {
        navia.isWhistleDidIfOpen(did)
    } catch (e: NaviaClosedException) {
        true
    }

    override fun isUp(whistleDid: String): Boolean = links[whistleDid]?.isAuthenticated == true

    override fun wake(whistleDid: String) {
        if (!sessionOpen) return
        askTor()
        linkFor(whistleDid).wake(onScreen = visibility.isVisible())
    }

    override suspend fun send(whistleDid: String, to: String, envelope: String, openNavia: Boolean, dial: Boolean): AckResult {
        val link = links[whistleDid]?.takeIf { it.isAuthenticated }
        if (link == null) {
            if (dial) wake(whistleDid)
            return AckResult.NotConnected
        }
        val packed = if (openNavia) navia.packWhistleRouted(envelope, whistleDid, to) else navia.packWhistleRoutedIfOpen(envelope, whistleDid, to)
        return link.send(packed, AppConstants.Whistle.SEND_CONFIRM_TIMEOUT_MS)
    }

    override suspend fun sendUnconfirmed(whistleDid: String, to: String, envelope: String, openNavia: Boolean): Boolean {
        // A frame sent this way is dropped when the link is down, so it leaves no demand behind: a
        // link that retired between the check and the write would otherwise dial at once on the next foreground
        val link = links[whistleDid]?.takeIf { it.isAuthenticated } ?: return false
        val packed = if (openNavia) navia.packWhistleRouted(envelope, whistleDid, to) else navia.packWhistleRoutedIfOpen(envelope, whistleDid, to)
        return link.sendUnconfirmed(packed)
    }

    /**
     * Brings the link of [whistleDid] up and returns once it is authenticated; false when it did not come up within
     * [DIAL_WAIT_MS], or no session is open.
     */
    suspend fun dial(whistleDid: String): Boolean {
        if (isUp(whistleDid)) return true
        if (!sessionOpen) return false
        val up = withTimeoutOrNull(DIAL_WAIT_MS) {
            askTor()
            linkFor(whistleDid).also { it.dialAsked() }.state.first { it is WhistleLinkState.Authenticated }
        } != null
        if (!up) links[whistleDid]?.dialLeft()
        return up
    }

    /** Drops the [dial] that did not bring the link of [whistleDid] up. What the link owes, as a send of the person's does, still dials it. */
    fun giveUp(whistleDid: String) {
        links[whistleDid]?.giveUp()
    }

    override fun retire(whistleDid: String) {
        links[whistleDid]?.retire()
    }

    override fun holdFor(whistleDid: String, millis: Long) {
        if (sessionOpen) linkFor(whistleDid).holdFor(millis)
    }

    override fun wakeAfter(whistleDid: String, millis: Long) {
        scope.launch {
            if (millis > 0L) delay(millis)
            if (isUp(whistleDid)) {
                try {
                    whistles.get().onLinkUp(whistleDid)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "A whistle link could not send what it owed (${e.javaClass.simpleName})")
                }
            } else {
                wake(whistleDid)
            }
        }
    }

    // WhistleControl

    override val authentications: SharedFlow<String> get() = authenticated

    override suspend fun request(whistleDid: String, type: String, requires: Set<MediatorFeature>, members: JSONObject, timeoutMs: Long): ControlReply {
        val link = links[whistleDid]?.takeIf { it.isAuthenticated }
        if (link == null) {
            wake(whistleDid)
            return ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), 0)
        }
        return link.request(type, requires, members, timeoutMs)
    }

    // WhistleTransport

    override fun state(conversationId: String): Flow<WhistleLinkState> = flow {
        val did = whistleDidOf(conversationId)
        if (did == null) {
            emitAll(flowOf(WhistleLinkState.Idle))
        } else {
            emitAll(linkFor(did).state)
        }
    }

    override fun pin(conversationId: String) {
        scope.launch {
            val did = whistleDidOf(conversationId) ?: return@launch
            if (!sessionOpen) return@launch
            askTor()
            linkFor(did).pin()
        }
    }

    override fun unpin(conversationId: String) {
        scope.launch {
            val did = whistleDidOf(conversationId) ?: return@launch
            links[did]?.unpin()
        }
    }

    override fun warmUp() {
        askTor()
    }

    private suspend fun whistleDidOf(conversationId: String): String? = try {
        linked().firstOrNull { it.conversationId == conversationId }?.whistleDid
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val TAG = "WhistleLinks"

        /** The authentications a slow collector may fall behind by; a link authenticates once in many seconds. */
        const val AUTHENTICATIONS_BUFFER = 16

        /** The longest the receipts still held may keep the links open when the app leaves the foreground. */
        const val RECEIPT_FLUSH_WAIT_MS = 3_000L

        /** The longest the sockets may take to write out what they hold before the links close. */
        const val WRITES_WAIT_MS = 1_000L
        const val DIAL_WAIT_MS = 90_000L
    }
}
