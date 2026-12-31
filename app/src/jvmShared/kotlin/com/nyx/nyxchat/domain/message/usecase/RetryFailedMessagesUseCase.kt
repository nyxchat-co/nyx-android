package com.nyx.nyxchat.domain.message.usecase

import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.pay.PayParking
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxRetries
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Replays the whole outbox: every message left in `FAILED`, oldest first, and every group message
 * that reached somebody but still owes a copy to a member whose copy failed (`docs/protocols/groups.md`,
 * E4.3), which goes again to those members only.
 *
 * The messages written while the socket was down and held `SENDING` for the connection
 * ([MessageRepository.heldOfflineMessages]) go in the same order beside them, sent from `SENDING`:
 * they never read `FAILED`.
 *
 * Runs when the socket comes back authenticated. Ordering is the order the user wrote the
 * messages, so a conversation written during a dead connection arrives in the shape the sender
 * saw it.
 *
 * ## Why the attempt budget lives here
 * A message can be undeliverable for good — a revoked DID, a peer that never comes back. Without
 * a budget every reconnect would push it at the socket again for the life of the install. The cap
 * is deliberately on the automatic sweep only: a user tapping retry goes straight to
 * [ResendMessageUseCase] and is always honoured.
 *
 * The budget is only charged for a message that failed *on its own merits*. If the connection
 * drops mid-pass, every message left in the queue would have failed for that one reason, so the
 * pass stops and nobody is charged — otherwise a single outage could exhaust the entire outbox's
 * budget in one go and permanently strand messages that were never actually undeliverable. A
 * sweep cancelled mid-send charges nobody either, because that is how a drop usually reaches it:
 * the caller's `collectLatest` cancels the sweep as soon as `isConnected` goes false.
 *
 * A replay that hands an attachment message to a transfer job ([ResendMessageUseCase.Outcome.IN_TRANSFER])
 * has not sent it yet: the job can still fail it for good, as when the mediator has no `blob/1` or
 * its source is gone, and it is back in the outbox. So its charge stands, also while the job still
 * holds it `SENDING`, until it is sent or deleted.
 *
 * The messages of a whistle whose open the mediator has not confirmed are left to the open's own
 * replay and to the user's resend ([ResendMessageUseCase.awaitsWhistleOpen]): they are not charged
 * and not counted.
 *
 * ## Attachment messages (`docs/protocols/attachments.md`, "Lifetimes")
 * Each failed message is first asked what its replay needs ([AttachmentTransferRepository.replayOf]):
 * - a text, or an attachment message whose items are all uploaded within their window, is
 *   replayed as it always was: its descriptor goes with the outbox, and no job is needed;
 * - one with an item still to prepare or upload needs a transfer job, which can be scheduled only
 *   while the app is visible. In the background it is left as it is, counted as [Result.deferred]
 *   and not charged; [replayDeferredUntilCancelled] replays it once the app is visible again;
 * - one past its window stays `FAILED`, its items expired before sending, counted as
 *   [Result.expired] and not charged. The outbox never sends it again: only the user's Resend
 *   does, as a new message.
 *
 * ## Mailboxes at Maximum
 * A sweep sends nothing from a held mailbox ([MailboxHold]): its failed messages are replayed by [fromMailbox], when that
 * mailbox's own link comes up, so that one connection does not dial the mailboxes of several chats.
 *
 * ## Why this is a singleton
 * A flapping connection can ask for a sweep several times in a few seconds. A request while a
 * sweep is running starts no second sweep; it makes the running one do one more pass when it
 * ends, however many asked, so a message that failed after the running pass read its list is not
 * left for the next reconnect. The budget is shared for the same reason. A replay of what was deferred and a sweep take turns on one lock, so neither drops
 * the other.
 */
@Singleton
class RetryFailedMessagesUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val resendMessageUseCase: ResendMessageUseCase,
    private val webSocketRepository: WebSocketRepository,
    private val transfers: AttachmentTransferRepository,
    private val visibility: AppVisibility,
    private val parking: PayParking = PayParking(),
    private val mailboxes: MailboxHold = MailboxHold.None,
) : MailboxRetries {

    companion object {
        private const val TAG = "CHAT_MESSAGE_FLOW"

        /** Automatic replays a single message gets per process before the sweep leaves it alone. */
        const val MAX_ATTEMPTS_PER_MESSAGE = 5

        /**
         * How long a row may sit in `SENDING` before the sweep decides nobody is sending it.
         *
         * Generous on purpose: a slow pack plus a slow socket is normal, and the in-flight guard
         * in the repository already covers sends this process is actually running. This bound is
         * for rows abandoned by a process death, where nothing is coming to settle them.
         */
        const val STALE_SENDING_TIMEOUT_MS = 60_000L

        /** The wait between a message ending `FAILED` and the sweep it starts, in milliseconds. */
        const val NEW_FAILURE_SETTLE_MS = 1_000L
    }

    /**
     * What one sweep did.
     *
     * @property attempted messages that still had budget left and were pushed at the socket
     * @property resent how many of those reached `SENT`, or, for a group message that had reached
     *   somebody, reached every member it still owed a copy to
     * @property skipped messages passed over because they had spent their budget
     * @property recovered rows found stranded in `SENDING` and settled back to `FAILED`
     * @property inTransfer how many of the attempted were handed to a transfer job, not sent yet
     * @property deferred attachment messages that need a transfer job, left for the app to be visible
     * @property expired attachment messages past their replay window, left `FAILED` for a Resend
     */
    data class Result(
        val attempted: Int,
        val resent: Int,
        val skipped: Int,
        val recovered: Int = 0,
        val inTransfer: Int = 0,
        val deferred: Int = 0,
        val expired: Int = 0,
    )

    /** One pass over the outbox at a time, a sweep or a replay of what was deferred. */
    private val sweepLock = Mutex()

    /**
     * True from the moment [releaseHeldUntilCancelled] saw the mediator refuse this build until
     * the pass that releases the held sends has claimed it. It outlives a connection, and the
     * collector with it.
     */
    private val holdSeen = AtomicBoolean(false)

    /**
     * Whether no sweep has run in this process yet. The first one settles a `SENDING` row whatever
     * its age: nothing in a fresh process is sending one, and a message held offline by the process
     * before it (its hold lived in memory) would otherwise wait for [STALE_SENDING_TIMEOUT_MS].
     */
    private val firstSweep = AtomicBoolean(true)

    /** The mailboxes whose link has been swept behind in this process: the first pass of each is [firstSweep] for its rows. */
    private val sweptLinks = ConcurrentHashMap.newKeySet<String>()

    /** A sweep is running or waiting for its turn: another request for one only asks it for a last pass. */
    private val sweepRequested = AtomicBoolean(false)

    /** A sweep was asked for while another ran; the running one makes one more pass. */
    private val rerunRequested = AtomicBoolean(false)

    /** messageId -> automatic replays already spent on it in this process. */
    private val attempts = ConcurrentHashMap<String, Int>()

    /** Messages whose last automatic replay handed them to a transfer job: their charge stands while they are still `SENDING`. */
    private val handedToTransfer = ConcurrentHashMap.newKeySet<String>()

    /** Messages the last pass left for the app to be visible, because their replay needs a transfer job. */
    private val deferred = ConcurrentHashMap.newKeySet<String>()

    /** Whether the sweep would still try [messageId], rather than pass over it. */
    fun hasBudgetLeft(messageId: String): Boolean = (attempts[messageId] ?: 0) < MAX_ATTEMPTS_PER_MESSAGE

    suspend operator fun invoke(): Result {
        if (!sweepRequested.compareAndSet(false, true)) {
            Logger.d(TAG, "Outbox sweep already in flight - it will pass once more")
            rerunRequested.set(true)
            return Result(attempted = 0, resent = 0, skipped = 0)
        }
        var result = sweepAndRelease()
        // A call that came after the last rerun check and before the flag was reset left a request
        // no running sweep will see; this call takes it up unless a newer sweep already has.
        while (rerunRequested.get() && sweepRequested.compareAndSet(false, true)) {
            result = sweepAndRelease()
        }
        return result
    }

    private suspend fun sweepAndRelease(): Result = try {
        sweepLock.withLock {
            val staleAfterMs = if (firstSweep.compareAndSet(true, false)) 0L else STALE_SENDING_TIMEOUT_MS
            var result = guarded { sweep(onlyDeferred = false, staleAfterMs = staleAfterMs) }
            while (rerunRequested.compareAndSet(true, false)) {
                result = guarded { sweep(onlyDeferred = false) }
            }
            result
        }
    } finally {
        sweepRequested.set(false)
    }

    /** Replays what failed from our mailbox [did], whose link has just come up, and settles the rows stranded there. */
    override suspend fun fromMailbox(did: String) {
        sweepLock.withLock {
            val staleAfterMs = if (sweptLinks.add(did)) 0L else STALE_SENDING_TIMEOUT_MS
            guarded { sweep(onlyDeferred = false, staleAfterMs = staleAfterMs, link = did) }
        }
    }

    /**
     * Replays what a pass left for the app to be visible ([Result.deferred]) each time the app
     * becomes visible, until cancelled: WebSocketInitializer runs it beside each connection's
     * sweep. A replay that finds nothing deferred reads nothing; one that comes while a sweep runs
     * waits for it.
     */
    suspend fun replayDeferredUntilCancelled() {
        visibility.starts.collect {
            if (deferred.isEmpty()) return@collect
            sweepLock.withLock { guarded { sweep(onlyDeferred = true) } }
        }
    }

    /**
     * Sweeps the outbox when a message ends in `FAILED` while the connection holds, until
     * cancelled: WebSocketInitializer runs it beside each connection's sweep. The connect-time
     * sweep only sees what failed before the connection; a send cut short in the middle (a chat
     * closed on it, a socket write refused) would wait for the next reconnect without this.
     *
     * Only a message not seen failed on this connection starts a sweep: the ones already failed
     * were swept when the connection came, and a message that fails again after its replay is
     * left to its budget and the next reconnect, so nothing here can loop on an undeliverable one.
     */
    suspend fun sweepOnNewFailuresUntilCancelled() = coroutineScope {
        // A send parked for want of a token goes again when its peer, or a group member, writes
        launch {
            parking.retries.collect {
                delay(NEW_FAILURE_SETTLE_MS)
                Logger.d(TAG, "A parked send may be funded now - replaying the outbox")
                invoke()
            }
        }
        val seen = HashSet<String>()
        var first = true
        messageRepository.observeFailedMessageIds().collect { ids ->
            val fresh = ids.any { it !in seen }
            seen += ids
            if (first) {
                first = false
                return@collect
            }
            if (!fresh) return@collect
            // Let the send that just failed finish its own bookkeeping first
            delay(NEW_FAILURE_SETTLE_MS)
            Logger.d(TAG, "A message failed while connected - replaying the outbox")
            invoke()
        }
    }

    /**
     * Releases the sends held for an update each time the mediator stops asking for one, until
     * cancelled: WebSocketInitializer runs it beside each connection's sweep. A send made while
     * the mediator refuses this build stays `SENDING` ([MessageRepository.failStaleSendingMessages]
     * leaves it alone), and nothing else would move it before a later reconnect's sweep, which
     * settles only rows older than [STALE_SENDING_TIMEOUT_MS]. When [WebSocketRepository.updateRequired]
     * goes from set to null, a pass settles every `SENDING` row nothing is sending, whatever its
     * age, and replays the outbox, one pass at a time with the sweeps.
     *
     * The hold is remembered beyond this connection ([holdSeen]): a reconnect that clears it
     * authenticates before this runs again, so the first read here is already null, and the rows
     * held under the old connection are still released, young or old.
     *
     * A null counts only on an authenticated connection. A disconnect lowers
     * [WebSocketRepository.isConnected] and then clears [WebSocketRepository.updateRequired],
     * which says nothing of the mediator, and a pass run on it would settle every held row to
     * `FAILED` on each app lock.
     */
    suspend fun releaseHeldUntilCancelled() {
        webSocketRepository.updateRequired.collect { required ->
            if (required != null) {
                holdSeen.set(true)
                return@collect
            }
            // A disconnect clears the state too, after it lowered isConnected: not a release
            if (!webSocketRepository.isConnected.value) return@collect
            // Only the pass that wins the flag runs, so two connections cannot both replay
            if (!holdSeen.compareAndSet(true, false)) return@collect
            Logger.d(TAG, "The mediator takes this build again - releasing the held sends")
            try {
                sweepLock.withLock { guarded { sweep(onlyDeferred = false, staleAfterMs = 0L) } }
            } catch (e: CancellationException) {
                // The connection dropped under the pass: the next connection's collector runs it
                holdSeen.set(true)
                throw e
            }
        }
    }

    /** Runs [block], swallowing a failure other than a cancellation: a broken outbox must not break reconnection. */
    private suspend fun guarded(block: suspend () -> Result): Result = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Outbox sweep failed: ${e.javaClass.simpleName}")
        Result(attempted = 0, resent = 0, skipped = 0)
    }

    /**
     * One pass over the outbox; with [onlyDeferred], over the messages the last pass left for the app to be visible; with
     * [link], over what failed from that mailbox. A row counts as stranded in `SENDING` once it is [staleAfterMs] old.
     */
    private suspend fun sweep(onlyDeferred: Boolean, staleAfterMs: Long = STALE_SENDING_TIMEOUT_MS, link: String? = null): Result {
        // First, rows nothing is going to settle. They are not FAILED, so the outbox cannot see
        // them, and they show a spinner in the chat forever. Done before the read below so they
        // join this pass rather than waiting for the next reconnect.
        // Guarded separately: a reconcile that cannot run is a reason to log, not a reason to
        // leave every genuinely failed message sitting in the outbox for another reconnect.
        // The pass of a mailbox link does it too: an account whose DIDs are all mailboxes has no other, and a group copy
        // that a killed process left in SENDING would stay there
        val recovered = if (onlyDeferred) {
            0
        } else {
            try {
                val olderThan = System.currentTimeMillis() - staleAfterMs
                // Behind one mailbox's link only its rows: the waiting messages of other chats are not turned red for it
                if (link == null) messageRepository.failStaleSendingMessages(olderThan) else messageRepository.failStaleSendingMessagesOf(link, olderThan)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Could not reconcile rows stranded in SENDING: ${e.javaClass.simpleName}")
                0
            }
        }

        val failed = messageRepository.getFailedMessages()
        val failedIds = failed.mapTo(mutableSetOf()) { it.id }
        // The messages written offline wait in SENDING for this connection and are replayed from
        // there, beside the failed ones in the order they were written: they never read FAILED
        val held = messageRepository.heldOfflineMessages()
        val heldIds = held.mapTo(mutableSetOf()) { it.id }

        // A message a transfer job still holds keeps its charge; one back in the outbox keeps it
        // as a failed one, and one sent or deleted since lets it go.
        for (messageId in handedToTransfer.toList()) {
            if (messageId in failedIds || messageRepository.getMessage(messageId)?.status != MessageStatus.SENDING) {
                handedToTransfer.remove(messageId)
            }
        }

        // Anything no longer failing — sent since, or deleted with its conversation — drops out of
        // the ledger, so it neither grows forever nor punishes a message that recovers and fails
        // again much later.
        attempts.keys.retainAll(failedIds + handedToTransfer)
        deferred.retainAll(failedIds + heldIds)
        val outbox = (if (link == null) failed + held else failed).filter { mailboxes.takes(it.senderId, link) }.sortedBy { it.timestamp }
        var replaying = if (onlyDeferred) outbox.filter { it.id in deferred } else outbox

        if (replaying.isEmpty()) {
            return Result(attempted = 0, resent = 0, skipped = 0, recovered = recovered)
        }

        var attempted = 0
        var resent = 0
        var skipped = 0
        var inTransfer = 0
        var deferring = 0
        var expired = 0

        val tried = HashSet<String>()
        // A conversation whose replay failed sends nothing more in this pass: a later message of it
        // that went out would reach the recipient ahead of the one written before it. The failed
        // one and those behind it go in a later pass, in order; once it has spent its budget it is
        // passed over and holds nobody back.
        val stalled = HashSet<String>()
        pass@ while (true) {
            for (message in replaying) {
                tried += message.id
                val spent = attempts[message.id] ?: 0
                if (spent >= MAX_ATTEMPTS_PER_MESSAGE) {
                    skipped++
                    continue
                }
                if (message.conversationId in stalled) {
                    // A held one settles FAILED: left held, it would hold every new message of its chat,
                    // and its failure starts the next pass
                    if (message.status == MessageStatus.SENDING) messageRepository.failHeld(message.id)
                    continue
                }

                if (resendMessageUseCase.awaitsWhistleOpen(message.conversationId)) {
                    // The open of its whistle is not confirmed: the open's own replay and the user's
                    // resend send it, a sweep sending it again would run past its bound
                    continue
                }

                when (transfers.replayOf(message.id)) {
                    OutboxReplay.SEND -> Unit
                    OutboxReplay.TRANSFER -> if (!visibility.isVisible()) {
                        // A transfer job can be scheduled only while the app is visible: left
                        // as it is, uncharged, for the next time it is
                        deferred += message.id
                        deferring++
                        continue
                    }
                    OutboxReplay.EXPIRED -> {
                        // Its blob is past its window: only the user's Resend sends it, as a new message
                        deferred -= message.id
                        expired++
                        continue
                    }
                }
                deferred -= message.id
                attempts[message.id] = spent + 1

                attempted++
                val outcome = try {
                    if (message.status == MessageStatus.SENDING) resendMessageUseCase.resendHeld(message.id) else resendMessageUseCase.replay(message.id)
                } catch (e: CancellationException) {
                    // The sweep is being torn down, most often because the connection dropped and
                    // WebSocketInitializer's collectLatest cancelled it. The send was interrupted,
                    // not refused, so the charge is rolled back before the cancellation carries on.
                    restoreBudget(message.id, spent)
                    throw e
                }
                when (outcome.getOrNull()) {
                    ResendMessageUseCase.Outcome.SENT -> {
                        resent++
                        attempts.remove(message.id)
                        continue
                    }
                    ResendMessageUseCase.Outcome.IN_TRANSFER -> {
                        // Not sent yet: the charge stands until it is
                        inTransfer++
                        handedToTransfer += message.id
                        continue
                    }
                    // Still FAILED: not one that another send took first
                    null -> if (messageRepository.getMessage(message.id)?.status == MessageStatus.FAILED) stalled += message.conversationId
                }

                if (link == null && !webSocketRepository.isConnected.value) {
                    // The connection went away underneath this pass. This message and every one after
                    // it failed for that reason rather than their own, so the charge is rolled back
                    // and the rest are left untouched for the next reconnect.
                    restoreBudget(message.id, spent)
                    Logger.i(TAG, "Outbox sweep stopped early - connection lost mid-pass")
                    break@pass
                }
            }

            // A message held after the first read of them, while the pass ran, is replayed in this
            // pass too: the sweep that follows its hold may be this one, or none
            if (onlyDeferred || link != null) break
            replaying = messageRepository.heldOfflineMessages().filter { it.id !in tried && mailboxes.takes(it.senderId, null) }
            if (replaying.isEmpty()) break
        }

        // Counts only: conversation ids and message bodies are the metadata this app protects.
        Logger.i(
            TAG,
            "Outbox sweep: $resent of $attempted resent, $inTransfer handed to a transfer job, " +
                "$deferring left for the foreground, $expired past their window, " +
                "$skipped past the retry limit, $recovered recovered from SENDING",
        )
        return Result(
            attempted = attempted,
            resent = resent,
            skipped = skipped,
            recovered = recovered,
            inTransfer = inTransfer,
            deferred = deferring,
            expired = expired,
        )
    }

    private fun restoreBudget(messageId: String, spent: Int) {
        if (spent == 0) {
            attempts.remove(messageId)
        } else {
            attempts[messageId] = spent
        }
    }
}
