package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.WhistleControl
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
     * Work for [conversationId] arrived: its passes run now if the app is in the foreground, and at the next
     * foregrounding if not. A chat that is not of the whistle lane has none. [asked] when the person did it in that chat,
     * so that its link may be dialled; false when something that arrived on that chat's link did.
     */
    fun kick(conversationId: String, asked: Boolean = true)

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
 *   ([TransferRunner.expectPreparation]), so an upload that runs meanwhile waits for what it makes.
 * - **One account's event runs that account's passes alone.** [kick] names the chat the work is in, and an
 *   authentication of a whistle link or a mailbox link, which is what a descriptor, a grant or a delete that found
 *   no link was waiting for, wakes the loops of the conversations of that DID. One pass at a
 *   time in each loop: a kick during a pass makes it go over the queue once more.
 * - **The PIN, a foregrounding, a retry and an act on several chats ([kickInTurn]) take the conversations in turn**
 *   ([ChatSpacing], at Maximum): one runs its network passes to their end, and the next that can use the network follows a gap of
 *   2 to 30 s. So no two of those chats upload at the same time, however long one takes or whenever their source was
 *   prepared. It is found again from what is stored: an app that closed between two turns takes the rest the same way at
 *   the next PIN. A whistle account takes that gap at every level.
 * - **A mailbox chat's link is dialled only for what the person did in that chat.** Every other pass of it is under a
 *   [MailboxReach] of its DID, so its grant is asked on a link that is up and no link is woken; the sweep dials the
 *   mailbox that still owes something, and its authentication runs the passes. A whistle account's pass wakes its link,
 *   one at a time, since nothing else would.
 * - **A retry** of a pass that asked for one waits for its delay and for Tor to be ready, while the app is in the
 *   foreground: a timer alone would spend the passes of an upload on an offline period. A message
 *   whose account has no link up is passed over by the runner: the pass goes on with the rest of its conversation,
 *   and the link's authentication starts the next pass.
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
    private val isUp: (String) -> Boolean,
) : WhistleTransferDriver {

    @Inject
    constructor(
        @WhistleLaneRunner runner: Lazy<TransferRunner>,
        session: SessionUsableCheck,
        visibility: AppVisibility,
        control: WhistleControl,
        mailboxes: Lazy<MailboxLinks>,
        tor: TorController,
        @WebSocketScope scope: CoroutineScope,
        lanes: Lazy<WhistleBlobLanes>,
        spacing: ChatSpacing,
    ) : this(
        runner,
        session,
        visibility,
        merge(control.authentications, flow { emitAll(mailboxes.get().authentications) }),
        tor.status,
        scope,
        lanes,
        spacing,
        { did -> mailboxes.get().isUp(did) },
    )

    /** One loop of passes over [phases] of the conversation [conversationId]: conflated, so one look at the queue answers any number of kicks that came before it. */
    private inner class Loop(val conversationId: String, val phases: Set<TransferPhase>) {
        val wakeUps = Channel<Unit>(Channel.CONFLATED)

        val prepares = TransferPhase.PREPARE in phases

        /** The runner was told of a preparation that the next pass of this loop is. */
        val announced = AtomicBoolean(false)

        /** The person did something in this chat since the last pass began. */
        val asked = AtomicBoolean(false)

        /** The wait before the retry a pass asked for. */
        @Volatile private var retry: Job? = null

        suspend fun runPass(account: BlobAccount?) {
            // A preparation was announced and is ended by the runner, which checks the session itself
            if (!prepares && !session.checkSessionUsable()) return
            // What the person did not ask for wakes no mailbox
            val reach = account?.takeIf { !asked.getAndSet(false) && it.mailbox }?.let { MailboxReach(it.did) }
            // An upload waits for a preparation no longer than this, and then ends without its item
            val outlasting = if (prepares) scope.launch { delay(TransferRunner.PREPARATION_WAIT_MS) } else null
            val result = try {
                withContext(reach ?: EmptyCoroutineContext) { runner.get().run(phases, conversationId = conversationId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only; the next kick starts from what is stored
                Logger.e(TAG, "Whistle transfer pass failed: ${e.javaClass.simpleName}")
                TransferPassResult.Retry(RETRY_AFTER_ERROR_MS)
            }
            if (outlasting?.isCompleted == true) sendInTurn(conversationId)
            outlasting?.cancel()
            if (result is TransferPassResult.Retry) {
                // One wait at a time: a pass that ends asking again replaces the one before
                retry?.cancel()
                retry = scope.launch {
                    delay(result.afterMs.coerceIn(MIN_RETRY_MS, MAX_RETRY_MS))
                    if (prepares) {
                        wake(this@Loop)
                        sendInTurn(conversationId)
                    } else {
                        // Not before Tor is ready: a retry that ran while it was not would spend the item's passes on the outage
                        torStatus.first { it == TorStatus.Ready }
                        takeInTurn(this@Loop)
                    }
                }
            }
        }
    }

    /** The loops of each conversation that had work, by conversation id, the preparation's first. */
    private val loops = ConcurrentHashMap<String, List<Loop>>()

    /** The loops whose conversation waits for its turn, oldest first. */
    private val due = LinkedHashSet<Loop>()

    private val turns = Channel<Unit>(Channel.CONFLATED)

    /** A turn used the network, or the main account is connecting: the next turn that would dial waits a gap first. */
    private val gapOwed = AtomicBoolean(false)

    private val enabled = AtomicBoolean(true)
    private val started = AtomicBoolean(false)

    override fun kick(conversationId: String, asked: Boolean) {
        start()
        scope.launch {
            if (conversationId !in working()) return@launch
            for (loop in loopsOf(conversationId)) {
                if (asked) loop.asked.set(true)
                wake(loop)
            }
        }
    }

    override fun kickInTurn(conversationId: String) {
        if (!spacing.isMaximum) return kick(conversationId)
        start()
        scope.launch {
            if (conversationId !in working()) return@launch
            val (preparing, sending) = loopsOf(conversationId).filter { it.phases != DOWNLOAD_PHASES }.partition { it.prepares }
            preparing.forEach(::wake)
            // The person shared to this chat, so its turn may dial its mailbox
            sending.forEach { it.asked.set(true) }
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

    /** Puts every conversation with work in the turns: the PIN and a foregrounding, which also connect the main account. */
    private fun takeAll() {
        scope.launch {
            val working = working()
            if (working.isEmpty()) return@launch
            val (preparing, onNetwork) = working.flatMap { loopsOf(it) }.partition { it.prepares }
            preparing.forEach(::wake)
            gapOwed.set(true)
            takeInTurn(*onNetwork.toTypedArray())
        }
    }

    /** Wakes [loop] now. A preparation is announced first, so an upload woken after it waits for what it makes. */
    private fun wake(loop: Loop) {
        if (loop.prepares && loop.announced.compareAndSet(false, true)) runner.get().expectPreparation()
        loop.wakeUps.trySend(Unit)
    }

    /** Puts the upload of [conversationId] in the turns, for what a preparation made after its last pass had ended. */
    private fun sendInTurn(conversationId: String) = takeInTurn(*loopsOf(conversationId).filter { it.phases == SEND_PHASES }.toTypedArray())

    private fun takeInTurn(vararg waiting: Loop) {
        synchronized(due) { due += waiting }
        turns.trySend(Unit)
    }

    /** The loops of the conversation that has waited longest, taken out of the turns. */
    private fun nextTurn(): List<Loop> = synchronized(due) {
        val first = due.firstOrNull() ?: return emptyList()
        due.filter { it.conversationId == first.conversationId }.also { due.removeAll(it.toSet()) }
    }

    /** Runs the passes of one conversation to their end, after the gap the turn before it owes. */
    private suspend fun takeTurn(waiting: List<Loop>) {
        val account = accountOf(waiting.first().conversationId)
        // A mailbox whose link is down is not dialled, so its turn needs no gap and owes none
        val onNetwork = account != null && (!account.mailbox || isUp(account.did) || waiting.any { it.asked.get() })
        if (onNetwork && gapOwed.getAndSet(false)) {
            if (account.mailbox) spacing.next() else spacing.gap()
        }
        if (!enabled.get() || !visibility.isVisible()) return
        coroutineScope { waiting.forEach { launch { it.runPass(account) } } }
        if (onNetwork) gapOwed.set(true)
    }

    /** Wakes the loops of the conversations spoken from [did], whose link has just authenticated. */
    private fun wakeAccount(did: String) {
        scope.launch {
            for (conversationId in working()) {
                if (accountOf(conversationId)?.did == did) loopsOf(conversationId).forEach(::wake)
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
                            if (announced) runner.get().preparationNotStarted()
                            continue
                        }
                        loop.runPass(accountOf(conversationId))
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
        scope.launch { visibility.stops.collect { pause() } }
        scope.launch {
            for (turn in turns) {
                var next = nextTurn()
                while (next.isNotEmpty()) {
                    takeTurn(next)
                    next = nextTurn()
                }
            }
        }
    }

    /** Stops what runs and forgets what waited for a turn or to dial: the next foregrounding reads the queue again. */
    private fun pause() {
        synchronized(due) { due.clear() }
        loops.values.forEach { ofChat -> ofChat.forEach { it.asked.set(false) } }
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
    }
}
