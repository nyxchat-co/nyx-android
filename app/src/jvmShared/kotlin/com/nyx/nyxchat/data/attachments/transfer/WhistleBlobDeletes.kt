package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobRetry
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.data.whistle.WhistleLinks
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether an item's blob is still to delete on the mediator, `attachments.peer_delete_state`
 * (`docs/protocols/attachments.md`, "Lifetimes"). The column holds the name, or null for [NONE].
 */
enum class PeerDeleteState {
    /** Nothing is owed: every item but a whistle source's fetched one. */
    NONE,

    /** The thread's gateway reported the item `fetched`; its `blob-delete` has not been answered yet. */
    PENDING,

    /** The mediator deleted the blob, or answered that there is nothing to delete. */
    DONE,
}

/**
 * The early deletion of a whistle source's blobs (`docs/protocols/attachments.md`, "Lifetimes"): once the thread's
 * gateway reports an item `fetched`, its blob is deleted on the mediator, so the copy there lives
 * seconds or minutes instead of R.
 *
 * - **What it deletes.** Each item marked `PENDING` ([TransferStore.pendingBlobDeletes]), which the
 *   fetch-status write marks; one `navia/1.0/blob-delete` per item, on the whistle account's own link
 *   ([WhistleBlobLanes]), oldest message first. Nothing of it goes on the main socket.
 * - **What an answer does.** `blob-deleted`, and the refusals that leave nothing to do (`gone`: the
 *   blob is gone already; `forbidden`: this account cannot delete it; a request or an answer that
 *   breaks the attachments protocol for good), make it `DONE`. Anything that may pass keeps it `PENDING` for the next
 *   pass: a refusal to try again later, a request with no answer, and a connection that is gone or
 *   lacks `blob/1`, which also passes over the rest of that thread's items for this pass: the pass goes
 *   on with the other whistle accounts', each of which has a link of its own. A whistle that is
 *   closed, or gone, has nothing asked of its link ([WhistleBlobControl]) and its item is `DONE`.
 * - **When.** A pass over every account runs on [wake], the PIN, and goes over each once; a wake during a pass makes it go
 *   once more. A fetch report ([fetched]) and a link that authenticates have a pass for that one account. Each pass, and
 *   each item in it, first checks that the session is usable.
 * - **One account at a time.** An account whose link is up is asked at once, before any turn, and waits for no other
 *   account's answer. One whose link is down has a turn of the queue the whistle transfers dial in ([DialTurns]): a gap
 *   after the one before it, and a pause after one that failed, so that accounts of one device are not dialled together. The
 *   turn brings the link up and asks once it is authenticated, and is taken only while the app is in the foreground. When the
 *   app leaves the foreground, what is being asked ends, turn or not.
 * - **What stays.** The item's row and this device's encrypted copy of it: the source still sees
 *   what it sent.
 *
 * Built after a PIN only: by the fetch-status write or the PIN's reschedule. No blob id reaches a log.
 */
@Singleton
class WhistleBlobDeletes internal constructor(
    private val session: SessionUsableCheck,
    private val store: Lazy<TransferStore>,
    private val whistleLanes: Lazy<WhistleBlobLanes>,
    private val authentications: Flow<String>,
    private val scope: CoroutineScope,
    private val links: AccountLinks,
    private val visibility: AppVisibility,
    private val torStatus: StateFlow<TorStatus>,
    private val turns: DialTurns,
) {
    @Inject
    constructor(
        session: SessionUsableCheck,
        store: Lazy<TransferStore>,
        whistleLanes: Lazy<WhistleBlobLanes>,
        control: WhistleControl,
        @WebSocketScope scope: CoroutineScope,
        whistles: Lazy<WhistleLinks>,
        visibility: AppVisibility,
        tor: TorController,
        turns: DialTurns,
    ) : this(
        session = session,
        store = store,
        whistleLanes = whistleLanes,
        // Each authentication of a whistle link: the account whose link is up can send what it owes
        authentications = control.authentications,
        scope = scope,
        links = AccountLinks(
            dial = { whistles.get().dial(it.did) },
            giveUp = { whistles.get().giveUp(it.did) },
            isUp = { whistles.get().isUp(it.did) },
        ),
        visibility = visibility,
        torStatus = tor.status,
        turns = turns,
    )

    /** Asks for a pass; a request that comes during one is taken once it ends. */
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)

    private val started = AtomicBoolean(false)

    /**
     * One account's deletes are asked at a time, by conversation, so that no item is asked for twice. No account waits for
     * another's: the end of one answer would set off the next.
     */
    private val asking = ConcurrentHashMap<String, Mutex>()

    /** The asks under way, which end when the app leaves the foreground. */
    private val underWay = ConcurrentHashMap.newKeySet<Job>()

    /** Something may be owed: a PIN made the session usable. Only asks for a pass over every account. */
    fun wake() {
        start()
        wakeUps.trySend(Unit)
    }

    /** The gateway reported an item of [messageId] fetched: a pass over the account of that message's thread alone. */
    fun fetched(messageId: String) {
        start()
        scope.launch {
            logged {
                if (!session.checkSessionUsable()) return@logged
                val conversationId = store.get().pendingBlobDeletes().firstOrNull { it.messageId == messageId }?.conversationId ?: return@logged
                ask(conversationId, whistleLanes.get().accountOf(conversationId))
            }
        }
    }

    private fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch { authentications.collect { did -> launch { logged { pass(did) } } } }
        scope.launch { visibility.stops.collect { underWay.forEach { it.cancel() } } }
        scope.launch {
            for (wakeUp in wakeUps) logged { pass() }
        }
    }

    private suspend fun logged(run: suspend () -> Unit) {
        try {
            run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A storage failure: the next wake tries again. The type only.
            Logger.e(TAG, "Blob deletes not run: ${e.javaClass.simpleName}")
        }
    }

    /** One pass over what is owed, by every account or by that of [did] alone; returns how many items it settled. */
    internal suspend fun pass(did: String? = null): Int {
        if (!session.checkSessionUsable()) return 0
        val owing = store.get().pendingBlobDeletes().map { it.conversationId }.distinct()
            .map { it to whistleLanes.get().accountOf(it) }
            .filter { (_, account) -> did == null || account?.did == did }
        // What needs no turn is asked before any turn is taken, and never right after one
        val (atOnce, inTurn) = owing.partition { (_, account) -> account == null || links.isUp(account) }
        val settled = AtomicInteger()
        coroutineScope {
            atOnce.forEach { (conversationId, account) -> launch { settled.addAndGet(ask(conversationId, account)) } }
            inTurn.forEach { (conversationId, account) -> settled.addAndGet(ask(conversationId, account)) }
        }
        // A count only: blob ids are the metadata this app keeps out of logs
        if (settled.get() > 0) Logger.d(TAG, "Deleted ${settled.get()} fetched blob(s)")
        return settled.get()
    }

    /**
     * Asks for what [conversationId] owes: at once on a link that is up, or with no account left to dial, and in a turn
     * otherwise. It ends when the app leaves the foreground; what is left is asked again at the account's next authentication.
     */
    private suspend fun ask(conversationId: String, account: BlobAccount?): Int = coroutineScope {
        var settled = 0
        val job = launch {
            if (account == null || links.isUp(account)) {
                settled = oneAtATime(conversationId)
            } else if (visibility.isVisible()) {
                turns.take {
                    if (!visibility.isVisible() || !session.checkSessionUsable()) return@take TurnEnd.UNUSED
                    // The wait may have been long: what was asked for meanwhile needs no link
                    if (!owes(conversationId)) return@take TurnEnd.UNUSED
                    if (!links.dial(account)) {
                        // Links left dialling through an outage would all come up in the second Tor returned
                        if (torStatus.value != TorStatus.Ready) links.giveUp(account)
                        return@take TurnEnd.FAILED
                    }
                    settled = oneAtATime(conversationId)
                    if (owes(conversationId)) TurnEnd.FAILED else TurnEnd.MOVED
                }
            }
        }
        underWay += job
        try {
            job.join()
        } finally {
            underWay -= job
        }
        settled
    }

    private suspend fun oneAtATime(conversationId: String): Int = asking.computeIfAbsent(conversationId) { Mutex() }.withLock { deletesOf(conversationId) }

    private suspend fun owes(conversationId: String): Boolean = store.get().pendingBlobDeletes().any { it.conversationId == conversationId }

    /** Asks for what the thread [conversationId] owes, until its account has no connection to ask on. */
    private suspend fun deletesOf(conversationId: String): Int {
        if (!session.checkSessionUsable()) return 0
        var settled = 0
        for (item in store.get().pendingBlobDeletes().filter { it.conversationId == conversationId }) {
            if (!session.checkSessionUsable()) break
            when (delete(item)) {
                Outcome.DONE -> if (store.get().blobDeleteDone(item.id)) settled++
                Outcome.LATER -> Unit
                Outcome.NEXT_CONNECTION -> break
            }
        }
        return settled
    }

    private enum class Outcome { DONE, LATER, NEXT_CONNECTION }

    private suspend fun delete(item: AttachmentEntity): Outcome {
        // A row that never got a blob has nothing to delete
        val blobId = item.blobId ?: return Outcome.DONE
        // The blob is the whistle account's own: its delete goes on that account's link, never the main socket
        val lane = whistleLanes.get().laneOf(item.conversationId) ?: return Outcome.DONE
        val result = try {
            lane.grants.delete(blobId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Blob delete failed: ${e.javaClass.simpleName}")
            return Outcome.LATER
        }
        return when (result) {
            is BlobControlResult.Success -> Outcome.DONE
            is BlobControlResult.Failed -> outcomeOf(result.failure)
        }
    }

    private fun outcomeOf(failure: BlobControlFailure): Outcome = when {
        failure is BlobControlFailure.Refused && (failure.code == NackCode.GONE || failure.code == NackCode.FORBIDDEN) -> Outcome.DONE
        failure is BlobControlFailure.Refused && failure.code == NackCode.INVALID -> Outcome.DONE
        failure is BlobControlFailure.InvalidRequest -> Outcome.DONE
        // A connection that lacks blob/1, even on the second in a row: a rollback can bring it back
        failure is BlobControlFailure.FeatureMissing -> Outcome.NEXT_CONNECTION
        failure.retry == BlobRetry.NEXT_CONNECTION -> Outcome.NEXT_CONNECTION
        else -> Outcome.LATER
    }

    private companion object {
        const val TAG = "WhistleBlobDeletes"
    }
}
