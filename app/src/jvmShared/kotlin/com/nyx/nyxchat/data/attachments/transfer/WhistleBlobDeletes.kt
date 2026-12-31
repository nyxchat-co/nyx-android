package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobRetry
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.WhistleDids
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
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
 * - **When.** A pass runs on [wake] (the fetch-status write and the PIN), and goes over every account once; a wake
 *   during a pass makes it go once more. A whistle link that authenticates has a pass for its own account alone. Each
 *   pass, and each item in it, first checks that the session is usable. A request is written only on an account's link
 *   that is up; with none it wakes the link, which dials only while the app is in the foreground, and the next
 *   authentication asks again.
 * - **One account at a time.** A pass over every account wakes a link that is down as a turn of the queue the whistle
 *   transfers dial in ([DialTurns]): a gap after the one before it, and at a PIN after the main account's connection, so
 *   that accounts of one device are not dialled together.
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
    private val spacing: ChatSpacing,
    private val isUp: (String) -> Boolean,
    private val turns: DialTurns = DialTurns(spacing),
) {
    @Inject
    constructor(
        session: SessionUsableCheck,
        store: Lazy<TransferStore>,
        whistleLanes: Lazy<WhistleBlobLanes>,
        control: WhistleControl,
        @WebSocketScope scope: CoroutineScope,
        spacing: ChatSpacing,
        whistles: Lazy<WhistleDids>,
        turns: DialTurns,
    ) : this(
        session = session,
        store = store,
        whistleLanes = whistleLanes,
        // Each authentication of a whistle link: the account whose link is up can send what it owes
        authentications = control.authentications,
        scope = scope,
        spacing = spacing,
        isUp = { did -> whistles.get().isUp(did) },
        turns = turns,
    )

    /** Asks for a pass; a request that comes during one is taken once it ends. */
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)

    private val started = AtomicBoolean(false)

    /** One account's deletes are asked at a time, so that no item is asked for twice. */
    private val asking = Mutex()

    /** Something may be owed: an item was marked, or a PIN made the session usable. Only asks for a pass. */
    fun wake() {
        start()
        wakeUps.trySend(Unit)
    }

    private fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch { authentications.collect { did -> launch { logged { pass(did) } } } }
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
        var settled = 0
        for (conversationId in store.get().pendingBlobDeletes().map { it.conversationId }.distinct()) {
            val account = whistleLanes.get().accountOf(conversationId)?.did
            if (did != null && account != did) continue
            if (did == null && account != null && !isUp(account)) {
                turns.take {
                    settled += asking.withLock { deletesOf(conversationId) }
                    true
                }
            } else {
                settled += asking.withLock { deletesOf(conversationId) }
            }
        }
        // A count only: blob ids are the metadata this app keeps out of logs
        if (settled > 0) Logger.d(TAG, "Deleted $settled fetched blob(s)")
        return settled
    }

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
