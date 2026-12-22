package com.nyx.nyxchat.data.receipts

import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Holds the `delivered` receipts the handlers owe (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet") and
 * sends them right behind the user's next frame to the same sender, at most [MAX_IDS_PER_FRAME] ids to a
 * frame, through [MessageRepository.sendDeliveredReceipt]. An automatic frame never travels alone,
 * so the mediator cannot tell that a message arrived from the receipt that answers it. Receipts for
 * different conversations, or for different senders of one conversation, are never put in one frame:
 * the frame goes to one DID, and a group member must not learn what another member's messages this
 * device stored.
 *
 * A whistle thread keeps the older rule: the first receipt owed to the thread starts a hold of a
 * uniform random [MIN_HOLD_MS] to [MAX_HOLD_MS], and every id that arrives meanwhile goes out with
 * it. That hold does not outlast the app's visit to the foreground: [flushNow] runs when the app
 * leaves it (the whistle links wait for it before they close, as a whistle's receipt goes on its
 * link), and before the socket is taken down on purpose ([com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase],
 * the old phone's hold on the socket).
 *
 * The queue is in memory only and bounded by [MAX_PAIRS] pairs and [MAX_IDS_PER_PAIR] ids to a pair, so a receipt owed
 * when the process dies, or one that the user's silence never releases, is lost. A repeat of a stored message is answered
 * again (`IncomingChatMessageHandler`, the replayed case), through this queue like any other receipt. An id leaves the
 * queue when its frame is taken in hand, so a send that fails is not retried: one attempt, and no failure reaches the handler.
 *
 * The queue holds sender DIDs, so the app lock empties it ([onLocked]): the receipts of a session
 * that ended are not sent behind the login screen, and the timers stop. Nothing here is logged but
 * fixed text.
 */
@Singleton
class DeliveredReceiptBatcher internal constructor(
    private val messages: Lazy<MessageRepository>,
    private val visibility: AppVisibility,
    private val scope: CoroutineScope,
    private val random: Random,
) : DeliveredReceiptQueue,
    AppLockCleanup {

    @Inject
    constructor(
        messages: Lazy<MessageRepository>,
        visibility: AppVisibility,
        @WebSocketScope scope: CoroutineScope,
    ) : this(messages, visibility, scope, Random.Default)

    /** One (conversation, sender) pair; the sender DID stays out of every log line. */
    private data class Key(val conversationId: String, val senderDid: String) {
        override fun toString(): String = "Key(redacted)"
    }

    /** The ids owed to one pair, until the user's next frame or [timer] sends them. Compared by identity, so a stale timer never sends a newer hold. */
    private class Held(val key: Key) {
        val ids = LinkedHashSet<String>()

        @Volatile var timer: Job? = null
    }

    private val lock = Any()

    /** The pairs that have a hold, in the order their holds began. Guarded by [lock]. */
    private val held = LinkedHashMap<Key, Held>()

    /**
     * One send of owed receipts at a time, the take included. A [flushNow] that finds the map empty
     * because a hold's timer or an earlier flush has taken its ids therefore returns only after
     * those ids have been handed to the repository: whoever waits for a flush (the whistle links,
     * before they close) waits for every receipt owed when it asked.
     */
    private val sending = Mutex()

    private val followingVisibility = AtomicBoolean(false)

    override fun enqueue(conversationId: String, senderDid: String, id: String) {
        if (id.isEmpty() || senderDid.isBlank()) return
        followVisibility()

        val key = Key(conversationId, senderDid)
        val started = synchronized(lock) {
            val existing = held[key]
            if (existing != null) {
                if (existing.ids.size < MAX_IDS_PER_PAIR) existing.ids.add(id)
                null
            } else {
                if (held.size >= MAX_PAIRS) held.keys.firstOrNull()?.let { held.remove(it)?.timer?.cancel() }
                Held(key).also {
                    it.ids.add(id)
                    held[key] = it
                }
            }
        } ?: return
        scope.launch { if (isWhistleThread(conversationId)) startHold(started) }
    }

    /** A whistle thread's receipts leave after a short random hold instead of waiting for a frame of the user. */
    private fun startHold(started: Held) {
        val holdMs = random.nextLong(MIN_HOLD_MS, MAX_HOLD_MS + 1)
        started.timer = scope.launch {
            delay(holdMs)
            sending.withLock {
                val ids = takeIds(started) ?: return@withLock
                send(started.key, ids)
            }
        }
    }

    private suspend fun isWhistleThread(conversationId: String): Boolean = try {
        messages.get().getConversationById(conversationId)?.type == ConversationType.WHISTLE
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.d(TAG, "Could not read a conversation to hold a receipt: ${e.javaClass.simpleName}")
        false
    }

    override fun releaseBehind(conversationId: String, peerDid: String) {
        if (synchronized(lock) { held[Key(conversationId, peerDid)] } == null) return
        scope.launch { release(conversationId, peerDid) }
    }

    /** Sends what is owed to [peerDid] in [conversationId] and returns once it is handed to the repository. */
    internal suspend fun release(conversationId: String, peerDid: String) {
        val key = Key(conversationId, peerDid)
        sending.withLock {
            val entry = synchronized(lock) { held[key] } ?: return@withLock
            val ids = takeIds(entry) ?: return@withLock
            entry.timer?.cancel()
            send(key, ids)
        }
    }

    override suspend fun flushNow() {
        sending.withLock {
            val owed = synchronized(lock) {
                held.values.filter { it.timer != null }.also { running -> running.forEach { held.remove(it.key) } }
            }
            owed.forEach { it.timer?.cancel() }
            for (entry in owed) send(entry.key, entry.ids.toList())
        }
    }

    /** Drops every owed receipt and stops its timer; the lock calls it before the session closes. */
    private fun clear() {
        val dropped = synchronized(lock) {
            held.values.toList().also { held.clear() }
        }
        dropped.forEach { it.timer?.cancel() }
    }

    override suspend fun onLocked() = clear()

    /** The ids of [entry] when it still has its hold, and then it has none: [flushNow] or [clear] may have taken it. */
    private fun takeIds(entry: Held): List<String>? = synchronized(lock) {
        if (held[entry.key] !== entry) return@synchronized null
        held.remove(entry.key)
        entry.ids.toList()
    }

    /** One frame per [MAX_IDS_PER_FRAME] ids; the repository swallows its own failures, so only a cancellation ends the loop. */
    private suspend fun send(key: Key, ids: List<String>) {
        for (batch in ids.chunked(MAX_IDS_PER_FRAME)) {
            try {
                messages.get().sendDeliveredReceipt(conversationId = key.conversationId, senderDid = key.senderDid, ids = batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.d(TAG, "Could not send a batch of delivered receipts: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Flushes when the app leaves the foreground, from the first receipt on: nothing is owed
     * before one, so there is nothing to flush earlier.
     */
    private fun followVisibility() {
        if (!followingVisibility.compareAndSet(false, true)) return
        scope.launch { visibility.stops.collect { flushNow() } }
    }

    companion object {
        private const val TAG = "DeliveredReceiptBatcher"

        /** The most pairs with receipts owed; the oldest is dropped past it. */
        const val MAX_PAIRS = 512

        /** The most ids owed to one pair. */
        const val MAX_IDS_PER_PAIR = 1_024

        /** The shortest hold of a whistle thread's receipts. */
        const val MIN_HOLD_MS = 2_000L

        /**
         * The longest hold of a whistle thread's receipts. Under `AppConstants.Whistle.LINK_IDLE_CLOSE_MS`: the
         * whistle link that delivered a message is still up when its receipt goes out, if nothing else
         * moves on it.
         */
        const val MAX_HOLD_MS = 8_000L

        /** The most ids in one frame; the receiver reads 256. */
        const val MAX_IDS_PER_FRAME = 64
    }
}
