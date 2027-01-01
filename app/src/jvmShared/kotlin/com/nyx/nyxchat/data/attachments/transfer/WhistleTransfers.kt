package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.data.whistle.WhistleLinks
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlin.coroutines.EmptyCoroutineContext

/** The [TransferRunner] of the whistle lane ([TransferLane.WHISTLE]), beside the main account's. */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class WhistleLaneRunner

/** What the manager asks of the whistle lane's transfers: a pass over its queue, the stop of one message's, and the stop of all. */
interface WhistleTransferDriver {
    /**
     * Work for [conversationId] arrived: its passes run if the app is in the foreground, and at the next
     * foregrounding if not. A chat that is not of the whistle lane has none. [asked] when the person sent in that chat
     * just now, so that what is queued there goes at once and its link may be dialled; false for anything else, which
     * at Maximum waits its turn.
     */
    fun kick(conversationId: String, asked: Boolean = true)

    /** The person tapped a download in [conversationId]: it runs at once, and nothing else queued there goes with it. */
    fun kickDownload(conversationId: String) = kick(conversationId)

    /** [kick] for a chat whose turn of an act on several chats has come: at Maximum its upload waits for the chats before it. */
    fun kickInTurn(conversationId: String) = kick(conversationId)

    /** Stops the pass working on [messageId], or the pass in flight when it is null. */
    fun cancelRunning(messageId: String? = null)

    /** Stops the lane: the app lock or a logout. Nothing runs until [resume]. */
    fun stop()

    /** The PIN: the lane runs again, over what is stored. */
    fun resume()
}

/** No whistle lane: the transfer layer of a test that has no whistles. */
internal object NoWhistleTransfers : WhistleTransferDriver {
    override fun kick(conversationId: String, asked: Boolean) = Unit
    override fun cancelRunning(messageId: String?) = Unit
    override fun stop() = Unit
    override fun resume() = Unit
}

/** The links of the accounts that have transfers of their own, as a turn uses them. */
internal class AccountLinks(
    /** Wakes the link of an account and returns once it is authenticated; false when it did not come up in time. */
    val dial: suspend (BlobAccount) -> Boolean,
    /** Drops the dial of a link that did not come up; what the account owes stays queued. */
    val giveUp: (BlobAccount) -> Unit,
    /** Whether the link of an account is authenticated now. */
    val isUp: (BlobAccount) -> Boolean,
    /** Whether an account is a mailbox that writes nothing yet ([NewMailboxWait]). */
    val writesNothingYet: suspend (BlobAccount) -> Boolean = { false },
)

/**
 * Runs the transfers of the whistle threads (`docs/protocols/attachments.md`): the preparation,
 * the upload and the descriptor of an attachment message, and the download a tap started, through
 * a [TransferRunner] that reads the whistle lane's queue ([TransferLane.WHISTLE]) alone. The chats on a mailbox are in that
 * lane too: their blobs go on the mailbox's own link, which dials in the foreground only.
 *
 * - **Foreground only.** A pass runs while the app is visible. When the app leaves the foreground
 *   the pass in flight is cancelled (what landed is stored, and the grant and the offset resume
 *   it), and the next foregrounding starts it again. No platform job, notification or background
 *   work is made for a whistle item: the platform scheduler is never asked, so a whistle's
 *   transfer outlives neither the foreground nor the process.
 * - **Three loops for each account.** The preparation, what sends (the upload and the descriptor) and
 *   what a tap started (the download) run as passes of their own, as the main account's jobs do, so
 *   a tap does not wait behind an upload that takes minutes, and a source that was just picked is read
 *   while its read grant lasts. An account has two places on the onion relay, an upload and a
 *   download, and the two loops that use the network are what use both. Each whistle thread's
 *   account has its own three, made when [TransferRunner.conversationsWithWork] first names its conversation, so one
 *   account's long upload holds nothing of another's, and an account never has more than its two
 *   places at work.
 * - **The preparation takes no turn**, since it uses no network. It is announced to the runner before it is woken
 *   ([TransferRunner.expectPreparation]), and asks for its chat's upload when it ends.
 * - **What goes at once.** What the person just did in one chat: a send there, until it has left, and a tapped download.
 *   Below Maximum a mailbox chat's passes always do.
 * - **Everything else waits its turn** ([DialTurns]): a PIN, a foregrounding, an authentication, a retry, a replay, a
 *   scheduled send, an act on several chats ([kickInTurn]), and a whistle account at every level. One chat has its turn at
 *   a time, and the next follows a gap of 2 to 30 s after it ended. A turn starts only for a chat with something ready
 *   for the network, which a message that waits only for its peer is not; it dials the account's link and waits for it,
 *   then runs its passes to the end of their network work, bringing the link up again if it closed under them.
 *   A mailbox that writes nothing yet ([NewMailboxWait]) has no pass, no dial and no turn: its chat comes again later.
 *   A link that does not come up, and work a pass left, pause the whole line ([DialTurns]), and the chat comes again
 *   after a wait drawn from one that doubles from 30 s to 5 min, or at that link's next authentication. What is queued
 *   is found again from what is stored, so an app that closed between two turns takes the rest the same way at the next
 *   PIN.
 * - **The main account first.** A mailbox chat's turn waits while the main lane still has something to send, and then
 *   one gap more, so the two halves of an act on several chats do not go side by side. An upload of the main lane that
 *   has just ended, and Tor becoming ready, when the main account connects, are each followed by a gap too.
 * - **A mailbox chat's link is dialled by its turn, or by what the person just did there.** A turn's passes are under a
 *   [MailboxReach] of its DID, so no other link is woken.
 * - **One account's event runs that account's passes alone.** [kick] names the chat the work is in, and an
 *   authentication of a whistle link or a mailbox link wakes, or queues, the loops of the conversations of that DID.
 * - **A retry** of a pass that asked for one waits for its delay and for Tor to be ready, while the app is in the
 *   foreground: a timer alone would spend the passes of an upload on an offline period.
 * - **The app lock and a logout** ([stop]) cancel the pass and hold the lane until the PIN
 *   ([resume]).
 */
@Singleton
class WhistleTransfers internal constructor(
    private val runner: Lazy<TransferRunner>,
    private val session: SessionUsableCheck,
    private val visibility: AppVisibility,
    private val authentications: Flow<String>,
    private val torStatus: StateFlow<TorStatus>,
    private val scope: CoroutineScope,
    private val lanes: Lazy<WhistleBlobLanes>,
    private val spacing: ChatSpacing,
    private val links: AccountLinks,
    private val turns: DialTurns = DialTurns(spacing),
    private val mainSends: suspend () -> Boolean = { false },
) : WhistleTransferDriver {

    @Inject
    constructor(
        @WhistleLaneRunner runner: Lazy<TransferRunner>,
        session: SessionUsableCheck,
        visibility: AppVisibility,
        control: WhistleControl,
        mailboxes: Lazy<MailboxLinks>,
        whistles: Lazy<WhistleLinks>,
        tor: TorController,
        @WebSocketScope scope: CoroutineScope,
        lanes: Lazy<WhistleBlobLanes>,
        spacing: ChatSpacing,
        turns: DialTurns,
        main: Lazy<TransferRunner>,
        waits: Lazy<NewMailboxWait>,
    ) : this(
        runner,
        session,
        visibility,
        merge(control.authentications, flow { emitAll(mailboxes.get().authentications) }),
        tor.status,
        scope,
        lanes,
        spacing,
        AccountLinks(
            dial = { if (it.mailbox) mailboxes.get().dial(it.did) else whistles.get().dial(it.did) },
            giveUp = { if (it.mailbox) mailboxes.get().giveUp(it.did) else whistles.get().giveUp(it.did) },
            isUp = { if (it.mailbox) mailboxes.get().isUp(it.did) else whistles.get().isUp(it.did) },
            writesNothingYet = { it.mailbox && waits.get().holdsSealing(it.did) },
        ),
        turns,
        { main.get().hasSends() },
    )

    /** One loop of passes over [phases] of the conversation [conversationId]: conflated, so one look at the queue answers any number of kicks that came before it. */
    private inner class Loop(val conversationId: String, val phases: Set<TransferPhase>) {
        val wakeUps = Channel<Unit>(Channel.CONFLATED)

        val prepares = TransferPhase.PREPARE in phases

        /** The runner was told of a preparation that the next pass of this loop is. */
        val announced = AtomicBoolean(false)

        /** The person did something in this chat that has not left yet: it goes at once. */
        val byHand = AtomicBoolean(false)

        /** The wait before the next try. */
        @Volatile private var retry: Job? = null

        /** How long a turn that left work waits before it comes again; 0 when the last one left none. */
        @Volatile private var comeAgainMs = 0L

        /** One pass. A turn's runs under the reach of its mailbox, whose link it has brought up, so it wakes no other. */
        suspend fun pass(account: BlobAccount?, inTurn: Boolean): TransferPassResult {
            // A preparation uses no network
            if (!prepares) passing.merge(conversationId, 1, Int::plus)
            val reach = account?.takeIf { it.mailbox && inTurn }?.let { MailboxReach(it.did) }
            return try {
                withContext(reach ?: EmptyCoroutineContext) {
                    // A turn holds no preparation: it sends what is ready, and the preparation asks for another
                    if (inTurn) runner.get().runInTurn(phases, conversationId) else runner.get().run(phases, conversationId = conversationId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only; the next kick starts from what is stored
                Logger.e(TAG, "Whistle transfer pass failed: ${e.javaClass.simpleName}")
                TransferPassResult.Retry(RETRY_AFTER_ERROR_MS)
            } finally {
                if (!prepares) passing.computeIfPresent(conversationId) { _, count -> (count - 1).takeIf { it > 0 } }
            }
        }

        /** A pass now, outside the turns: a preparation, or what goes at once. */
        suspend fun runNow(account: BlobAccount?) {
            // A preparation was announced and is ended by the runner, which checks the session itself
            if (!prepares && !session.checkSessionUsable()) return
            if (!prepares && account != null && writesNothingYet(account)) return comeAgain(0)
            val result = pass(account, inTurn = false)
            if (result is TransferPassResult.Retry) later(result.afterMs.coerceIn(MIN_RETRY_MS, MAX_RETRY_MS))
            if (prepares) {
                sendInTurn(conversationId)
            } else if (byHand.get() && nothingQueued(this)) {
                byHand.set(false)
            }
        }

        /** Comes again once [millis] have passed and Tor is ready: one wait at a time, the later replacing the one before. */
        private fun later(millis: Long) {
            retry?.cancel()
            retry = scope.launch {
                delay(turns.drawReturn(millis))
                if (prepares) {
                    wake(this@Loop)
                } else {
                    // Not before Tor is ready: a retry that ran while it was not would spend the item's passes on the outage
                    if (torStatus.value != TorStatus.Ready) {
                        torStatus.first { it == TorStatus.Ready }
                        // The main account connects the moment Tor is ready
                        turns.owe()
                    }
                    offer(conversationId, listOf(this@Loop))
                }
            }
        }

        /** A turn left work of this loop: it comes again, no sooner than [atLeast]. */
        fun comeAgain(atLeast: Long) {
            comeAgainMs = (comeAgainMs * 2).coerceIn(COME_AGAIN_MS, MAX_RETRY_MS)
            later(maxOf(comeAgainMs, atLeast.coerceAtMost(MAX_RETRY_MS)))
        }

        fun settled() {
            comeAgainMs = 0
        }
    }

    /** How many passes that use the network run now, by conversation id. */
    private val passing = ConcurrentHashMap<String, Int>()

    /** Whether an upload or a download of a chat on the account of [did] runs now. */
    internal suspend fun isTransferring(did: String): Boolean = passing.keys.any { accountOf(it)?.did == did }

    /** The loops of each conversation that had work, by conversation id, the preparation's first. */
    private val loops = ConcurrentHashMap<String, List<Loop>>()

    /** The loops whose conversation waits for its turn, oldest first. */
    private val due = LinkedHashSet<Loop>()

    private val waitingTurns = Channel<Unit>(Channel.CONFLATED)

    /** The turn under way, which [pause] stops. */
    @Volatile private var turnUnderWay: Job? = null

    /** A turn has waited for the main lane as long as it may: none waits for it again until it has been idle. */
    @Volatile private var mainStuck = false

    private val enabled = AtomicBoolean(true)
    private val started = AtomicBoolean(false)

    override fun kick(conversationId: String, asked: Boolean) {
        start()
        scope.launch {
            if (conversationId !in working()) return@launch
            // A send takes nothing with it that a tap would fetch
            val sends = loopsOf(conversationId).filter { it.phases != DOWNLOAD_PHASES }
            if (asked && goesByHand(conversationId)) sends.forEach { it.byHand.set(true) }
            offer(conversationId, sends)
        }
    }

    override fun kickDownload(conversationId: String) {
        start()
        scope.launch {
            if (conversationId !in working()) return@launch
            val fetches = loopsOf(conversationId).filter { it.phases == DOWNLOAD_PHASES }
            if (goesByHand(conversationId)) fetches.forEach { it.byHand.set(true) }
            offer(conversationId, fetches)
        }
    }

    /**
     * Whether what the person does in [conversationId] can go at once. A chat that waits for a mailbox that writes keeps no such
     * mark: several that get their DIDs together would all dial at once.
     */
    private suspend fun goesByHand(conversationId: String): Boolean = accountOf(conversationId)?.let { !writesNothingYet(it) } == true

    override fun kickInTurn(conversationId: String) {
        if (!spacing.isMaximum) return kick(conversationId)
        start()
        scope.launch {
            if (conversationId !in working()) return@launch
            val (preparing, sending) = loopsOf(conversationId).filter { it.phases != DOWNLOAD_PHASES }.partition { it.prepares }
            preparing.forEach(::wake)
            takeInTurn(*sending.toTypedArray())
        }
    }

    override fun cancelRunning(messageId: String?) {
        if (started.get()) runner.get().cancelRunning(messageId)
    }

    override fun stop() {
        enabled.set(false)
        pause()
    }

    override fun resume() {
        enabled.set(true)
        start()
        takeAll()
    }

    /** The conversations of the lane with work, or none when nothing may run or the queue cannot be read. */
    private suspend fun working(): Set<String> {
        if (!enabled.get() || !session.checkSessionUsable()) return emptySet()
        return try {
            runner.get().conversationsWithWork()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only; the next event reads the queue again
            Logger.e(TAG, "Whistle transfers not listed: ${e.javaClass.simpleName}")
            emptySet()
        }
    }

    private suspend fun accountOf(conversationId: String): BlobAccount? = try {
        lanes.get().accountOf(conversationId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Whistle account not read: ${e.javaClass.simpleName}")
        null
    }

    /** A wait that cannot be read holds, as a link-up of the mailbox does. */
    private suspend fun writesNothingYet(account: BlobAccount): Boolean = try {
        links.writesNothingYet(account)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "The wait of a new mailbox could not be read: ${e.javaClass.simpleName}")
        true
    }

    /** Offers every conversation with work: the PIN and a foregrounding, which also connect the main account. */
    private fun takeAll() {
        turns.owe()
        scope.launch {
            for (conversationId in working()) offer(conversationId, loopsOf(conversationId))
        }
    }

    /**
     * Gives each of [waiting], the loops of [conversationId], its pass: now for a preparation, for what the person just did
     * and, below Maximum, for a mailbox chat; in its turn for every other.
     */
    private suspend fun offer(conversationId: String, waiting: List<Loop>) {
        val free = !spacing.isMaximum && accountOf(conversationId)?.mailbox == true
        val (atOnce, inTurn) = waiting.partition { it.prepares || it.byHand.get() || free }
        atOnce.forEach(::wake)
        if (inTurn.isNotEmpty()) takeInTurn(*inTurn.toTypedArray())
    }

    /** Wakes [loop] now. A preparation is announced first, so an upload woken after it waits for what it makes. */
    private fun wake(loop: Loop) {
        if (loop.prepares && loop.announced.compareAndSet(false, true)) runner.get().expectPreparation(loop.conversationId)
        loop.wakeUps.trySend(Unit)
    }

    /** Offers the upload of [conversationId], for what a preparation has just made. */
    private suspend fun sendInTurn(conversationId: String) = offer(conversationId, loopsOf(conversationId).filter { it.phases == SEND_PHASES })

    private fun takeInTurn(vararg waiting: Loop) {
        synchronized(due) { due += waiting }
        waitingTurns.trySend(Unit)
    }

    /** The loops of the conversation that has waited longest, taken out of the turns. */
    private fun nextTurn(): List<Loop> = synchronized(due) {
        val first = due.firstOrNull() ?: return emptyList()
        due.filter { it.conversationId == first.conversationId }.also { due.removeAll(it.toSet()) }
    }

    private suspend fun mayRun(): Boolean = enabled.get() && visibility.isVisible() && session.checkSessionUsable()

    private suspend fun nothingQueued(loop: Loop): Boolean = try {
        session.checkSessionUsable() && !runner.get().hasQueued(loop.conversationId, loop.phases)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only; a lock closed the storage meanwhile, and the stop forgets what the person did
        Logger.e(TAG, "Whistle transfer queue not read: ${e.javaClass.simpleName}")
        false
    }

    private suspend fun hasNetworkWork(loop: Loop): Boolean = runner.get().hasNetworkWork(loop.conversationId, loop.phases)

    /** Runs the passes of one conversation to their end, once its turn has come and its link is up. */
    private suspend fun takeTurn(waiting: List<Loop>) {
        if (!mayRun()) return
        // Nothing for the network, such as a source still being prepared or what has left already: no turn is used
        val ready = waiting.filter { hasNetworkWork(it) }
        waiting.filterNot { it in ready }.forEach { it.settled() }
        if (ready.isEmpty()) return
        val conversationId = ready.first().conversationId
        val account = accountOf(conversationId) ?: return
        if (writesNothingYet(account)) return ready.forEach { it.comeAgain(0) }
        if (account.mailbox) afterMainLane()
        val phases = ready.flatMapTo(HashSet()) { it.phases }
        var retryAfterMs = 0L
        var failed = false
        turns.take {
            if (!mayRun()) return@take TurnEnd.UNUSED
            // The wait may have been long: what left meanwhile needs no link
            val work = runner.get().workAtHand(conversationId, phases)
            if (work.isEmpty()) return@take TurnEnd.UNUSED
            if (!links.dial(account)) {
                // Links left dialling through an outage would all come up in the second Tor returned
                if (torStatus.value != TorStatus.Ready) links.giveUp(account)
                failed = true
                return@take TurnEnd.FAILED
            }
            val results = passesInTurn(conversationId, phases, ready, account)
            retryAfterMs = results.filterIsInstance<TransferPassResult.Retry>().maxOfOrNull { it.afterMs } ?: 0L
            when {
                results.any { it == TransferPassResult.Stopped || it == TransferPassResult.NoSession } -> TurnEnd.STOPPED
                results.any { it is TransferPassResult.Retry || it == TransferPassResult.WaitForConnection } || runner.get().leftBehind(conversationId, phases, work) -> {
                    failed = true
                    TurnEnd.FAILED
                }
                else -> TurnEnd.MOVED
            }
        }
        // It comes again after its own wait, and not before the chats that waited behind it
        if (failed) synchronized(due) { due -= ready.toSet() }
        if (!mayRun()) return
        ready.forEach { if (hasNetworkWork(it)) it.comeAgain(retryAfterMs) else it.settled() }
    }

    /**
     * The passes of one turn. An upload can outlast the link's idle time, and what is left then, such as the descriptor,
     * brings the link up again here: left for later, its dial would come in the middle of another chat's turn.
     */
    private suspend fun passesInTurn(conversationId: String, phases: Set<TransferPhase>, ready: List<Loop>, account: BlobAccount): List<TransferPassResult> {
        var redials = 0
        while (true) {
            val results = coroutineScope { ready.map { async { it.pass(account, inTurn = true) } }.awaitAll() }
            val again = results.none { it is TransferPassResult.Retry } &&
                !links.isUp(account) &&
                redials++ < MAX_REDIALS &&
                runner.get().workAtHand(conversationId, phases).isNotEmpty() &&
                links.dial(account)
            if (!again) return results
        }
    }

    /** Waits while the main lane has something to send, at most [MAIN_WAIT_MS], and then has the turn wait a gap. */
    private suspend fun afterMainLane() {
        if (!mainSends()) {
            mainStuck = false
            return
        }
        if (mainStuck) return
        // Drawn between half of it and all, so that how long it held says nothing
        if (withTimeoutOrNull(turns.drawReturn(MAIN_WAIT_MS / 2)) { while (mainSends()) delay(MAIN_POLL_MS) } == null) mainStuck = true
        turns.owe()
    }

    /** Offers the loops of the conversations spoken from [did], whose link has just authenticated. */
    private fun wakeAccount(did: String) {
        scope.launch {
            for (conversationId in working()) {
                if (accountOf(conversationId)?.did == did) offer(conversationId, loopsOf(conversationId))
            }
        }
    }

    /** The loops of [conversationId], started when first asked for. */
    private fun loopsOf(conversationId: String): List<Loop> = synchronized(loops) {
        loops.getOrPut(conversationId) {
            listOf(Loop(conversationId, PREPARE_PHASES), Loop(conversationId, SEND_PHASES), Loop(conversationId, DOWNLOAD_PHASES)).onEach { loop ->
                scope.launch {
                    for (signal in loop.wakeUps) {
                        val announced = loop.announced.getAndSet(false)
                        if (!enabled.get() || !visibility.isVisible()) {
                            if (announced) runner.get().preparationNotStarted(conversationId)
                            continue
                        }
                        loop.runNow(accountOf(conversationId))
                    }
                }
            }
        }
    }

    /** Starts the events that wake the loops, once. */
    private fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch { visibility.starts.collect { takeAll() } }
        scope.launch { authentications.collect { wakeAccount(it) } }
        // The main account connects the moment Tor is ready, so no turn's dial goes with it
        scope.launch { torStatus.map { it == TorStatus.Ready }.distinctUntilChanged().drop(1).filter { it }.collect { turns.owe() } }
        scope.launch { visibility.stops.collect { pause() } }
        scope.launch {
            for (signal in waitingTurns) {
                var next = nextTurn()
                while (next.isNotEmpty()) {
                    val turn = next
                    val job = launch {
                        try {
                            takeTurn(turn)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // The type only; the next event reads the queue again
                            Logger.e(TAG, "Whistle transfer turn failed: ${e.javaClass.simpleName}")
                        }
                    }
                    turnUnderWay = job
                    job.join()
                    next = nextTurn()
                }
            }
        }
    }

    /** Stops what runs and forgets what waited for a turn or to dial: the next foregrounding reads the queue again. */
    private fun pause() {
        synchronized(due) { due.clear() }
        turnUnderWay?.cancel()
        loops.values.forEach { ofChat -> ofChat.forEach { it.byHand.set(false) } }
        if (started.get()) runner.get().cancelRunning()
    }

    private companion object {
        const val TAG = "WhistleTransfers"

        val PREPARE_PHASES = setOf(TransferPhase.PREPARE)
        val SEND_PHASES = setOf(TransferPhase.UPLOAD)
        val DOWNLOAD_PHASES = setOf(TransferPhase.DOWNLOAD)

        const val RETRY_AFTER_ERROR_MS = 30_000L
        const val MIN_RETRY_MS = 5_000L
        const val MAX_RETRY_MS = 300_000L

        /** The first wait before a chat whose turn left work has another. */
        const val COME_AGAIN_MS = 30_000L

        /** How often a turn brings its link up again for what a closed link left. */
        const val MAX_REDIALS = 5

        /** How long a mailbox chat's turn waits for the main lane to have nothing left to send, and how often it looks. */
        const val MAIN_WAIT_MS = 10L * 60 * 1000
        const val MAIN_POLL_MS = 1_000L
    }
}
