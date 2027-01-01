package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * A closing held for a DID of a linked device: [via] is the DID of ours whose socket hands it to the mediator, [account] marks the
 * device's account DID and [link] its DID of our link pair. It is presented when [dueAt] has come, and not at all while that is null,
 * which it is while the device is on the account. The greatest value holds one of a removed device: it is due below Maximum only.
 */
class HeldClosing(val did: String, val ownDeviceId: String, val via: String, val closing: ByteArray, val account: Boolean, val dueAt: Long?, val link: Boolean = false) {
    override fun toString() = "HeldClosing([REDACTED])"
}

/** The time of a held closing of a removed device ([HeldClosing]): it has none yet. */
const val HELD_BACK = Long.MAX_VALUE

/** The closings the main device holds for the DIDs of its linked devices. */
interface ClosingBook {

    /** Every closing of [ownDeviceId]. */
    suspend fun of(ownDeviceId: String): List<HeldClosing>

    /** Every closing of each device of which at least one is owed. */
    suspend fun owed(): List<HeldClosing>

    suspend fun dueAt(dids: List<String>, at: Long)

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
 * Each closing goes only on the socket that already forwards to its DID: on the main connection, or on a mailbox's own link.
 * One of a mailbox goes at Maximum by the person's choice alone. A level lowered and raised again changes nothing of what is still
 * held; what was presented in between stays presented. A closing whose mailbox of ours is closed, as that of a deleted chat, can
 * go on no link: it is neither dialled for nor waited for. Below Maximum that of a link pair that is a mailbox goes on the main
 * connection, as the pair never leaves its mailbox.
 *
 * The account DID goes after every other owed DID of its device, and never alone; at Maximum only where one of those goes on the
 * main connection too, so a device whose DIDs are all on mailboxes keeps its account DID held. A closing the mediator answered with
 * `ok` or `invalid` is kept and presented again about a week later: a mediator restored from an older copy would have forgotten it,
 * and `invalid` is also what a DID it could not resolve gets. A held closing the mediator did not take stays held, and its wait is
 * kept in memory: a new process tries it at once.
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

    /** When a held closing the mediator did not take may go again below Maximum. */
    private val notBefore = ConcurrentHashMap<String, Long>()

    /** Owes the closings of the removed device [ownDeviceId]. [atOnce] is what the person chose at the removal. */
    suspend fun owe(ownDeviceId: String, atOnce: Boolean = false) {
        val unsent = book.of(ownDeviceId).filter { it.dueAt == null || it.dueAt == HELD_BACK }
        val (free, held) = unsent.partition { atOnce || !mailboxes.isMailbox(it.via) }
        if (free.isNotEmpty()) book.dueAt(free.map { it.did }, now())
        // The mark is how the book knows the device as removed
        if (held.isNotEmpty()) book.dueAt(held.map { it.did }, HELD_BACK)
    }

    /** The person says a removed device was lost or stolen: what is held for the removed ones is due now. */
    suspend fun hurry() {
        val held = book.owed().filter { it.dueAt == HELD_BACK }.map { it.did }
        if (held.isNotEmpty()) book.dueAt(held, now())
    }

    /** The mailboxes of ours on which a closing waits to be presented. */
    suspend fun dueMailboxes(): Set<String> {
        val at = now()
        val maximum = mode.isOn()
        return reachable(maximum).filter { it.isDue(at, maximum) }.mapNotNullTo(HashSet()) { it.mailbox(maximum) }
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
        if (up == null) book.ask()
        val maximum = mode.isOn()
        var left = due(up, maximum)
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

    private suspend fun due(up: String?, maximum: Boolean): List<HeldClosing> {
        val at = now()
        val held = reachable(maximum)
        val (accounts, others) = held.filter { it.isDue(at, maximum) && it.mailbox(maximum) == up }.partition { it.account }
        val sending = others.mapTo(HashSet()) { it.did }
        // Every other owed DID of the device has been presented or goes ahead of it; one with no time is not waited for
        val last = accounts.filter { account ->
            val rest = held.filter { it.ownDeviceId == account.ownDeviceId && !it.account && it.dueAt != null && !(maximum && it.dueAt == HELD_BACK) }
            val beside = if (maximum) rest.any { it.mailbox(maximum) == null } else rest.isNotEmpty()
            beside && rest.all { it.did in sending || !it.isDue(at, maximum) }
        }
        return others + last
    }

    private suspend fun settle(frame: List<HeldClosing>, answer: CloseAnswer.Answered, next: Long) {
        val results = frame.zip(answer.results)
        val taken = results.filter { it.second != CloseResult.LATER }.map { it.first.did }
        if (taken.isNotEmpty()) book.dueAt(taken, next)
        later(results.filter { it.second == CloseResult.LATER }.map { it.first }, answer.retryAfterSeconds ?: RATE_LIMITED_S)
    }

    /** What the mediator did not take goes again in [seconds]. A held closing stays held, so that at Maximum it waits for the person's choice as before. */
    private suspend fun later(closings: List<HeldClosing>, seconds: Long) {
        val at = now() + seconds * MILLIS
        val (held, timed) = closings.partition { it.dueAt == HELD_BACK }
        held.forEach { notBefore[it.did] = at }
        if (timed.isNotEmpty()) book.dueAt(timed.map { it.did }, at)
    }

    /** The owed closings without those whose mailbox is closed. */
    private suspend fun reachable(maximum: Boolean): List<HeldClosing> = book.owed().filterNot { closing -> closing.mailbox(maximum)?.let { mailboxes.isClosedMailbox(it) } == true }

    private fun HeldClosing.isDue(at: Long, maximum: Boolean) = when (dueAt) {
        null -> false
        HELD_BACK -> !maximum && (notBefore[did] ?: at) <= at
        else -> dueAt <= at
    }

    /** The mailbox on whose link this closing goes, null for the main connection. */
    private suspend fun HeldClosing.mailbox(maximum: Boolean): String? = via.takeIf { (maximum || !link) && mailboxes.isMailbox(it) }

    internal companion object {
        private const val TAG = "DEVICE_LINK"
        private const val MILLIS = 1000L
        private const val RATE_LIMITED_S = 3600L
        private const val UNAVAILABLE_S = 60L
        const val AGAIN_MIN_MS = 5L * 24 * 60 * 60 * 1000
        const val AGAIN_MAX_MS = 9L * 24 * 60 * 60 * 1000
    }
}
