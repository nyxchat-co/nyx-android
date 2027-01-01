package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * A closing held for a DID of a linked device: [via] is the DID of ours whose socket hands it to the mediator, [account] marks the
 * device's account DID. It is presented when [dueAt] has come, and not at all while that is null.
 */
class HeldClosing(val did: String, val ownDeviceId: String, val via: String, val closing: ByteArray, val account: Boolean, val dueAt: Long?) {
    override fun toString() = "HeldClosing([REDACTED])"
}

/** The closings the main device holds for the DIDs of its linked devices. */
interface ClosingBook {

    /** Every closing of [ownDeviceId]. */
    suspend fun of(ownDeviceId: String): List<HeldClosing>

    /** Every closing of each device of which at least one is owed. */
    suspend fun owed(): List<HeldClosing>

    suspend fun dueAt(dids: List<String>, at: Long)

    suspend fun drop(did: String)

    /** Asks each linked device for the closings that are missing, at most once a day. */
    suspend fun ask()
}

/** What the mediator did with one closing. */
enum class CloseResult { OK, INVALID, LATER }

/** What one `did-close` frame came to. */
sealed interface CloseAnswer {
    /** One result for each closing of the frame, in order. */
    class Answered(val results: List<CloseResult>, val retryAfterSeconds: Long?) : CloseAnswer

    class RateLimited(val retryAfterSeconds: Long?) : CloseAnswer

    class Unavailable(val retryAfterSeconds: Long?) : CloseAnswer

    /** Nothing is known to have been done: no connection, no `close/1` or no answer. */
    data object NotTaken : CloseAnswer
}

/** The mediator's `did-close`. */
fun interface DidCloser {
    /** Presents [closings] on the link of [mailbox], or on the main connection when it is null. */
    suspend fun close(closings: List<ByteArray>, mailbox: String?): CloseAnswer
}

/**
 * Closes the DIDs of a removed device at the mediator with the closings the device signed (protocol 7.6, "Removing a device").
 *
 * Each closing goes only on the socket that already forwards to its DID: on the main connection, or on a mailbox's own link. The account DID goes after every other DID of its device, and never alone. A closing the mediator took
 * is kept and presented again about a week later, since a mediator restored from an older copy would have forgotten it.
 */
@Singleton
class OwedCloses internal constructor(
    private val book: ClosingBook,
    private val wire: DidCloser,
    private val mailboxes: MailboxHold,
    private val mode: MaxAnonymityMode,
    private val now: () -> Long,
    private val again: () -> Long,
) : UnlinkRetry {

    @Inject
    constructor(book: ClosingBook, wire: DidCloser, mailboxes: MailboxHold, mode: MaxAnonymityMode, clock: StorageClock) :
        this(book, wire, mailboxes, mode, clock::nowMillis, { Random.nextLong(AGAIN_MIN_MS, AGAIN_MAX_MS) })

    private val lock = Mutex()
    private var batch = LinkItems.MAX_CLOSINGS
    private var unavailable = false

    /** Owes the closings of the removed device [ownDeviceId]. [atOnce] is what the person chose at the removal. */
    suspend fun owe(ownDeviceId: String, atOnce: Boolean = false) {
        val dids = book.of(ownDeviceId).filter { it.dueAt == null && (atOnce || !mailboxes.isMailbox(it.via)) }.map { it.did }
        if (dids.isNotEmpty()) book.dueAt(dids, now())
    }

    /** The mailboxes of ours on which a closing waits to be presented. */
    suspend fun dueMailboxes(): Set<String> {
        val at = now()
        return book.owed().filter { it.isDue(at) && mailboxes.isMailbox(it.via) }.mapTo(HashSet()) { it.via }
    }

    override suspend fun run(up: String?) {
        try {
            lock.withLock { present(up) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // What was not presented stays owed. The type only: a message can quote a DID
            Logger.w(TAG, "Closings were not presented (${e.javaClass.simpleName})")
        }
    }

    private suspend fun present(up: String?) {
        if (up == null) {
            book.ask()
            if (mode.isOn()) return
        }
        var left = due(up)
        val next = now() + again()
        while (left.isNotEmpty()) {
            val frame = left.take(batch)
            when (val answer = wire.close(frame.map { it.closing }, up)) {
                is CloseAnswer.Answered -> {
                    unavailable = false
                    settle(frame, answer, next)
                }
                is CloseAnswer.RateLimited -> return later(left, answer.retryAfterSeconds ?: RATE_LIMITED_S)
                is CloseAnswer.Unavailable -> {
                    // A frame the store could not take in time goes again under a new id, and smaller when that keeps happening
                    if (unavailable) batch = (frame.size / 2).coerceAtLeast(1)
                    unavailable = true
                    return later(left, answer.retryAfterSeconds ?: UNAVAILABLE_S)
                }
                CloseAnswer.NotTaken -> return
            }
            left = left.drop(frame.size)
        }
    }

    private suspend fun due(up: String?): List<HeldClosing> {
        val at = now()
        val held = book.owed()
        val (accounts, others) = held.filter { it.isDue(at) && if (up == null) !mailboxes.isMailbox(it.via) else it.via == up }.partition { it.account }
        val sending = others.mapTo(HashSet()) { it.did }
        // Every other DID of the device has been presented or goes ahead of it
        val last = accounts.filter { account ->
            val rest = held.filter { it.ownDeviceId == account.ownDeviceId && !it.account }
            rest.isNotEmpty() && rest.all { it.did in sending || (it.dueAt ?: 0) > at }
        }
        return others + last
    }

    private suspend fun settle(frame: List<HeldClosing>, answer: CloseAnswer.Answered, next: Long) {
        val results = frame.zip(answer.results)
        val taken = results.filter { it.second == CloseResult.OK }.map { it.first.did }
        if (taken.isNotEmpty()) book.dueAt(taken, next)
        later(results.filter { it.second == CloseResult.LATER }.map { it.first }, answer.retryAfterSeconds ?: RATE_LIMITED_S)
        // Presenting it again would not change the answer
        results.filter { it.second == CloseResult.INVALID }.forEach { book.drop(it.first.did) }
    }

    private suspend fun later(closings: List<HeldClosing>, seconds: Long) {
        if (closings.isNotEmpty()) book.dueAt(closings.map { it.did }, now() + seconds * MILLIS)
    }

    private fun HeldClosing.isDue(at: Long) = dueAt != null && dueAt <= at

    internal companion object {
        private const val TAG = "DEVICE_LINK"
        private const val MILLIS = 1000L
        private const val RATE_LIMITED_S = 3600L
        private const val UNAVAILABLE_S = 60L
        const val AGAIN_MIN_MS = 5L * 24 * 60 * 60 * 1000
        const val AGAIN_MAX_MS = 9L * 24 * 60 * 60 * 1000
    }
}
