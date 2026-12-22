package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton

/** The [TransferRunner] of the whistle lane ([TransferLane.WHISTLE]), beside the main account's. */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class WhistleLaneRunner

/** What the manager asks of the whistle lane's transfers: a pass over its queue, the stop of one message's, and the stop of all. */
interface WhistleTransferDriver {
    /** Work for the whistle lane arrived: a pass runs over its queue now if the app is in the foreground, and at the next foregrounding if not. */
    fun kick()

    /** Stops the pass working on [messageId], or the pass in flight when it is null. */
    fun cancelRunning(messageId: String? = null)

    /** Stops the lane: the app lock or a logout. Nothing runs until [resume]. */
    fun stop()

    /** The PIN: the lane runs again, over what is stored. */
    fun resume()
}

/** No whistle lane: the transfer layer of a test that has no whistles. */
internal object NoWhistleTransfers : WhistleTransferDriver {
    override fun kick() = Unit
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
 * - **Two loops for each account.** What sends (the preparation, the upload and the descriptor) and
 *   what a tap started (the download) run as passes of their own, as the main account's jobs do, so
 *   a tap does not wait behind an upload that takes minutes. An account has two places on the onion
 *   relay, an upload and a download, and the two loops are what use both. Each whistle thread's
 *   account has its own pair, made when [TransferRunner.conversationsWithWork] first names its conversation, so one
 *   account's long upload holds nothing of another's, and an account never has more than its two
 *   places at work.
 * - **When a pass runs.** On [kick] (work arrived), on each foregrounding, and on each
 *   authentication of a whistle link or a mailbox link, which is what a descriptor, a grant or a delete that found
 *   no link was waiting for: each starts the loops of the conversations that have work. One pass at a
 *   time in each loop: a kick during a pass makes it go over the queue once more. A pass that ended
 *   asking for a retry runs again after that wait once Tor is ready, while the app is in the
 *   foreground: a timer alone would spend the passes of an upload on an offline period. A message
 *   whose account has no link up is passed over by the runner, which has woken that link: the pass
 *   goes on with the rest of its conversation, and the link's authentication starts the next pass.
 * - **The app lock and a logout** ([stop]) cancel the pass and hold the lane until the PIN
 *   ([resume]).
 */
@Singleton
class WhistleTransfers internal constructor(
    private val runner: Lazy<TransferRunner>,
    private val session: SessionUsableCheck,
    private val visibility: AppVisibility,
    private val authentications: Flow<Unit>,
    private val torStatus: StateFlow<TorStatus>,
    private val scope: CoroutineScope,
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
    ) : this(runner, session, visibility, merge(control.authentications, flow { emitAll(mailboxes.get().authentications) }).map { }, tor.status, scope)

    /** One loop of passes over [phases] of the conversation [conversationId]: conflated, so one look at the queue answers any number of kicks that came before it. */
    private inner class Loop(val conversationId: String, val phases: Set<TransferPhase>) {
        val wakeUps = Channel<Unit>(Channel.CONFLATED)

        /** The wait before the retry a pass asked for. */
        @Volatile private var retry: Job? = null

        suspend fun runPass() {
            if (!session.checkSessionUsable()) return
            val result = try {
                runner.get().run(phases, conversationId = conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only; the next kick starts from what is stored
                Logger.e(TAG, "Whistle transfer pass failed: ${e.javaClass.simpleName}")
                TransferPassResult.Retry(RETRY_AFTER_ERROR_MS)
            }
            if (result is TransferPassResult.Retry) {
                // One wait at a time: a pass that ends asking again replaces the one before
                retry?.cancel()
                retry = scope.launch {
                    delay(result.afterMs.coerceIn(MIN_RETRY_MS, MAX_RETRY_MS))
                    // Not before Tor is ready: a retry that ran while it was not would spend the item's passes on the outage
                    torStatus.first { it == TorStatus.Ready }
                    wakeUps.trySend(Unit)
                }
            }
        }
    }

    /** The two loops of each conversation that had work, by conversation id. */
    private val loops = ConcurrentHashMap<String, List<Loop>>()

    private val enabled = AtomicBoolean(true)
    private val started = AtomicBoolean(false)

    override fun kick() {
        start()
        wakeWorking()
    }

    override fun cancelRunning(messageId: String?) {
        if (started.get()) runner.get().cancelRunning(messageId)
    }

    override fun stop() {
        enabled.set(false)
        cancelPass()
    }

    override fun resume() {
        enabled.set(true)
        kick()
    }

    /** Wakes the loops of every conversation that has work, making a pair for one that has none yet. */
    private fun wakeWorking() {
        scope.launch {
            if (!enabled.get() || !session.checkSessionUsable()) return@launch
            val working = try {
                runner.get().conversationsWithWork()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only; the next kick reads the queue again
                Logger.e(TAG, "Whistle transfers not listed: ${e.javaClass.simpleName}")
                return@launch
            }
            for (conversationId in working) loopsOf(conversationId).forEach { it.wakeUps.trySend(Unit) }
        }
    }

    /** The two loops of [conversationId], started when first asked for. */
    private fun loopsOf(conversationId: String): List<Loop> = synchronized(loops) {
        loops.getOrPut(conversationId) {
            listOf(Loop(conversationId, SEND_PHASES), Loop(conversationId, DOWNLOAD_PHASES)).onEach { loop ->
                scope.launch {
                    for (wake in loop.wakeUps) {
                        if (!enabled.get() || !visibility.isVisible()) continue
                        loop.runPass()
                    }
                }
            }
        }
    }

    /** Starts the events that wake the loops, once. */
    private fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            merge(visibility.starts, authentications).collect { wakeWorking() }
        }
        scope.launch { visibility.stops.collect { cancelPass() } }
    }

    private fun cancelPass() {
        if (started.get()) runner.get().cancelRunning()
    }

    private companion object {
        const val TAG = "WhistleTransfers"

        val SEND_PHASES = setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)
        val DOWNLOAD_PHASES = setOf(TransferPhase.DOWNLOAD)

        const val RETRY_AFTER_ERROR_MS = 30_000L
        const val MIN_RETRY_MS = 5_000L
        const val MAX_RETRY_MS = 300_000L
    }
}
