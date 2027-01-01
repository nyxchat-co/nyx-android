package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.ReceiveDidSource
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.random.Random

/**
 * Advertises every DID this device receives on to the mediator again, once per authenticated
 * connect (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"), and once more each time background delivery is turned on
 * again while that connection lists `push/1`, and again each [AppConstants.Mediator.READVERTISE_INTERVAL_MS]
 * (a day, plus up to an hour at random) while that connection stays up ([readvertiseUntilCancelled]).
 *
 * **A safety net, not a routine need.** The mediator keeps its DID-to-account map (`DIDS_MAP`) in
 * its Postgres-backed store, so a mapping survives restarts, and advertising a DID that is already
 * mapped to this account is a no-op. This pass restores a route in the cases that still lose one:
 * a store reset or migration, a mapping rebound to another account, and an insert that lost a race
 * on the mediator (it relies on the client advertising again on its next reconnect).
 *
 * **Daily pass.** The mediator ends a DID's binding 90 days after its last advertise, so a socket
 * that outlives that would stop receiving with nothing on the wire to say so. A connection that
 * stays authenticated repeats the whole pass once a day, with the same frames as the connect-time
 * one, and ends with the connection. A whistle link needs no such pass: it closes after 10 s without
 * traffic unless pinned, and every dial authenticates as its own DID, which is its advertise.
 *
 * **Order**, most costly to lose first:
 * 1. the pairwise DID of every unexpired invite this device offered: QR codes a scanner may still
 *    answer;
 * 2. our DID on every direct conversation that can still receive, then our group DID in every
 *    group.
 * A whistle account or a mailbox is not listed: its link authenticates as it, over Tor, and the
 * mediator learns it there (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). A DID that appears in two sources is
 * advertised once, at its first position, and as the source that listed it there: an invite wins
 * (`docs/protocols/push.md`, "Advertise attributes and hints").
 *
 * **Attributes.** Each DID goes to the advertise writer with the source that listed it
 * ([AdvertiseRequest.Listed]). On a connection whose session lists `push/1` the writer reads that
 * source's inputs (mute, the conversation's state) when it writes the advertise, not when this pass
 * gathered the DIDs, so a change made while the pass runs is not overtaken by it; on any other
 * connection it advertises the binding alone.
 *
 * **Closing advertises** (`docs/protocols/push.md`, "Advertise attributes and hints"), on a connection whose session lists
 * `push/1` only; on any other the pass is exactly the three sources above. An invite that expired
 * and a PENDING DIRECT row that aged out count as deleted, and nothing else notices either:
 * - the pass first sweeps expired invites ([InviteRepository.sweepExpiredInvites]), whose closing
 *   advertises go out on the advertise writer's own scope;
 * - last in its order, after every DID that still receives, it advertises our DID on each
 *   PENDING DIRECT row that aged out ([MediatorRoutingRepository.agedOutPendingDids]) as a change
 *   ([AdvertiseRequest.Changed]), which the writer sends as the closing advertise. A DID another
 *   source lists keeps that source.
 *
 * **At most [MAX_IN_FLIGHT] advertises in flight.** The mediator processes one socket's frames one
 * at a time and queues at most 100 ACKs per socket, dropping any ACK past that. Four keeps the
 * pipeline busy while staying far from that queue. Each advertise waits up to 30 s for its ACK, so
 * the worst case is ceil(N / 4) × 30 s, and only while a connected mediator stalls: a disconnect
 * fails every in-flight wait at once, and the caller's `collectLatest` abandons the whole pass. The
 * permit is taken before each launch, so advertises are launched in list order: none is launched
 * until every DID ahead of it has been. On the multi-threaded IO dispatcher the ones in flight may
 * begin in any order among themselves, so the order above holds window by window: a DID can begin
 * ahead of at most three earlier DIDs, the ones still in flight when it is launched. Starting each
 * child undispatched would not tighten this, because Navia's pack suspends before the socket write.
 * Once the connection reports down, no new advertise starts; the next connect runs a fresh pass.
 *
 * **Never throws**, except to propagate cancellation of the pass. Each source read, and the sweep,
 * is caught on its own on purpose: one unreadable store (a Navia secure-store error, a Room
 * failure) must not cost the other sources their routes. The initializer that calls this keeps its
 * own catch as a backstop. A failed or throwing advertise is counted and the others carry on.
 *
 * Logs counts only. Which DIDs one device receives on is exactly the linkage no log may carry.
 */
class ReadvertiseReceiveDidsUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
    private val mediatorRoutingRepository: MediatorRoutingRepository,
    private val webSocketRepository: WebSocketRepository,
    private val backgroundDeliverySetting: BackgroundDeliverySettingRepository,
    private val mailboxDids: MailboxDids,
    private val settleMainSocket: dagger.Lazy<MainSocketSettler>,
    private val deviceDids: DeviceReceiveDids = DeviceReceiveDids.None,
    private val mainLevel: dagger.Lazy<MainDeviceLevel>? = null,
) {
    /**
     * Outcome of one pass.
     *
     * @property total distinct DIDs gathered from every readable source
     * @property failed advertises that did not end in the mediator's ACK
     * @property skipped DIDs left unadvertised because the connection went down first
     */
    data class Summary(val total: Int, val failed: Int, val skipped: Int)

    suspend operator fun invoke(): Summary {
        // Closing advertises exist only where advertises carry attributes (see the class KDoc)
        val withAttributes = mediatorRoutingRepository.advertisesAttributes()
        if (withAttributes) sweepExpiredInvites()

        // First source wins: an invite's DID is advertised as one, whatever else lists it
        // (`docs/protocols/push.md`, "Advertise attributes and hints"). Whistle accounts are in no source: they are never advertised.
        val dids = LinkedHashMap<String, AdvertiseRequest>()
        val listed = listOf(
            ReceiveDidSource.INVITE to source(SOURCE_INVITE) { inviteRepository.pendingInviteDids() },
            ReceiveDidSource.CONVERSATION to source(SOURCE_CONVERSATION) { deviceDids.speakingAs(mediatorRoutingRepository.conversationReceiveDids()) + mailboxDids.movingBack() },
        )
        for ((listedBy, sourceDids) in listed) {
            mailboxDids.withoutMailboxes(sourceDids.filter { it.isNotBlank() }).forEach { did -> dids.putIfAbsent(did, AdvertiseRequest.Listed(listedBy)) }
        }
        // The pair this device talks to its other devices over: advertised with no wake, so nothing a device of ours says wakes another
        mailboxDids.withoutMailboxes(source(SOURCE_LINK) { deviceDids.linkDids() }.filter { it.isNotBlank() }).forEach { did -> dids.putIfAbsent(did, AdvertiseRequest.Link) }
        if (withAttributes) {
            mailboxDids.withoutMailboxes(source(SOURCE_AGED_OUT) { mediatorRoutingRepository.agedOutPendingDids() }.filter { it.isNotBlank() })
                .forEach { did -> dids.putIfAbsent(did, AdvertiseRequest.Changed) }
        }
        if (dids.isEmpty()) return Summary(total = 0, failed = 0, skipped = 0)

        val gate = Semaphore(MAX_IN_FLIGHT)
        val failed = AtomicInteger()
        var started = 0
        coroutineScope {
            for ((did, request) in dids) {
                // The permit comes before the launch, so DIDs launch in list order and the priority
                // holds window by window (see the class KDoc).
                gate.acquire()
                if (!webSocketRepository.isConnected.value) {
                    gate.release()
                    break
                }
                started++
                launch {
                    try {
                        if (!advertise(did, request)) failed.incrementAndGet()
                    } finally {
                        gate.release()
                    }
                }
            }
        }

        val summary = Summary(total = dids.size, failed = failed.get(), skipped = dids.size - started)
        val message = "Re-advertised ${started - summary.failed}/${summary.total} receive DID(s), " +
            "${summary.failed} failed, ${summary.skipped} skipped"
        if (summary.failed == 0 && summary.skipped == 0) Logger.d(TAG, message) else Logger.w(TAG, message)
        return summary
    }

    /**
     * A pass now, then one more each time background delivery is turned on again
     * ([BackgroundDeliverySettingRepository.turnedOn]) while the connection's session lists
     * `push/1`, until the caller cancels it. Meant to run for the life of one authenticated
     * connection: while the switch was off every advertise carried `wake: []`, and the pass gives
     * each DID its wake types back without waiting for the next connection
     * (`docs/protocols/push.md`, "Advertise attributes and hints"). On a connection without `push/1` no advertise carries a
     * `wake`, so turning the switch on there runs nothing. The same pass follows a level the main device told that moves what a linked
     * device takes calls on ([MainDeviceLevel.moves]).
     *
     * The cues are collected from before the first pass, so a switch turned on while that pass runs
     * gets a pass of its own after it: the first pass may have written some DIDs before the switch
     * moved. Passes never overlap, and cues that arrive during one are merged into one more.
     *
     * The daily pass is timed by the coroutine clock, which does not run while the device sleeps
     * deeply; a socket does not outlive that sleep either, and the next connection runs a pass.
     */
    suspend fun readvertiseUntilCancelled() {
        coroutineScope {
            val turnedOn = Channel<Unit>(Channel.CONFLATED)
            // The daily pass and the switch's pass never run beside each other
            val passes = Mutex()
            launch(start = CoroutineStart.UNDISPATCHED) {
                backgroundDeliverySetting.turnedOn.collect { turnedOn.trySend(Unit) }
            }
            // Which DIDs are to ring follows the main device's level too
            mainLevel?.let { told -> launch(start = CoroutineStart.UNDISPATCHED) { told.get().moves.collect { turnedOn.trySend(Unit) } } }
            // A chat that starts or stops ringing (mute, hide, a timed mute running out) sends its DID again
            launch {
                mediatorRoutingRepository.ringChanges().collect { did -> advertise(did, AdvertiseRequest.Changed) }
            }
            launch {
                while (true) {
                    delay(AppConstants.Mediator.READVERTISE_INTERVAL_MS + Random.nextLong(AppConstants.Mediator.READVERTISE_JITTER_MS))
                    passes.withLock { invoke() }
                }
            }
            launch { dropUnansweredInvites() }
            passes.withLock { invoke() }
            turnedOn.consumeEach {
                if (mediatorRoutingRepository.advertisesAttributes()) passes.withLock { invoke() }
            }
        }
    }

    /**
     * Drops the invites on this connection that nobody answered in time, closes their DIDs and lets the main socket
     * go if they were all that held it ([InviteRepository.dropUnansweredInvites]). An invite is judged by a moment the
     * connection had been up for, once all that waited at the mediator then has come
     * ([WebSocketRepository.hasReceivedAllBefore]). Runs until the caller cancels it.
     */
    private suspend fun dropUnansweredInvites() {
        while (true) {
            val since = System.currentTimeMillis()
            delay(AppConstants.Invite.DRAIN_SETTLE_MS)
            while (!webSocketRepository.hasReceivedAllBefore(since)) delay(DRAIN_RECHECK_MS)
            val dropped = source(SOURCE_UNANSWERED) {
                inviteRepository.dropUnansweredInvites(since) { did -> mailboxDids.withoutMailboxes(listOf(did)).isNotEmpty() }
            }
            dropped.forEach { advertise(it, AdvertiseRequest.Changed) }
            // Every time: a DID that is left may have come to only wait. The disconnect cancels this pass, and must not be cut short by that
            withContext(NonCancellable) { settleMainSocket.get()() }
            delay(UNANSWERED_INTERVAL_MS)
        }
    }

    /**
     * One advertise, reported as ACKed or not. Anything it throws counts as not ACKed, so one
     * advertise cannot cancel its siblings. A cancellation is rethrown when this pass is being
     * cancelled; a stray one, such as a timeout leaking out of the advertiser, counts as a failure.
     */
    private suspend fun advertise(did: String, request: AdvertiseRequest): Boolean = try {
        mediatorRoutingRepository.advertise(did, request) is Result.Success
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (e: Exception) {
        false
    }

    /** [InviteRepository.sweepExpiredInvites], caught as a source read is ([source]). */
    private suspend fun sweepExpiredInvites() {
        try {
            inviteRepository.sweepExpiredInvites()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            Logger.w(TAG, "Could not sweep expired invites: ${e.javaClass.simpleName}")
        } catch (e: Exception) {
            Logger.w(TAG, "Could not sweep expired invites: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Reads one source of DIDs; an unreadable source contributes none and the others carry on.
     * Cancellation follows the same rule as [advertise]. The log names the exception type only.
     */
    private suspend fun source(name: String, read: suspend () -> List<String>): List<String> = try {
        read()
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        Logger.w(TAG, "Could not read $name receive DIDs: ${e.javaClass.simpleName}")
        emptyList()
    } catch (e: Exception) {
        Logger.w(TAG, "Could not read $name receive DIDs: ${e.javaClass.simpleName}")
        emptyList()
    }

    private companion object {
        const val TAG = "MediatorReadvertise"

        /** See the class KDoc: the mediator handles one socket's frames serially. */
        const val MAX_IN_FLIGHT = 4

        const val SOURCE_INVITE = "invite"
        const val SOURCE_CONVERSATION = "conversation"
        const val SOURCE_AGED_OUT = "aged-out pending"
        const val SOURCE_LINK = "link"
        const val SOURCE_UNANSWERED = "unanswered invite"

        const val UNANSWERED_INTERVAL_MS = 60L * 60 * 1_000

        const val DRAIN_RECHECK_MS = 15_000L
    }
}
