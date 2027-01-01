package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the ring key of each of our group DIDs current while a session is open (`docs/protocols/group-calls.md`, "Ring wake"), so
 * a member who starts a call can ring this phone while the app is closed.
 *
 * A change to a roster or to a member's devices reconciles every group, the first look included, and a new ratchet session with a
 * DID owes it the key again, as the frames before it may never have been read. So does the first key of a member's
 * own: the app it had before may have dropped ours. No later one does. Only the main
 * device has keys: a linked one joins a call but is not rung by a push. A group on a mailbox has none. At Maximum our keys are taken back and
 * each group DID is advertised once more, now as not callable; the way back down makes new ones.
 */
@Singleton
class GroupRingKeys @Inject internal constructor(
    private val keys: dagger.Lazy<GroupRingKeyDao>,
    private val members: dagger.Lazy<GroupMemberDao>,
    private val outbox: dagger.Lazy<ControlOutboxRepository>,
    private val advertiser: dagger.Lazy<MediatorAuthAdvertiser>,
    private val ratchet: dagger.Lazy<RatchetService>,
    private val mailboxes: MailboxDids,
    private val roots: dagger.Lazy<RootAccess>,
    private val route: MediatorRouteStore,
    @WebSocketScope private val scope: CoroutineScope,
) {
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            guarded {
                if (!roots.get().isMain()) return@guarded
                route.level.map { it.maxAnonymity }.distinctUntilChanged().collectLatest { maximum -> if (maximum) withdraw() else follow() }
            }
        }
    }

    /** The session ended; the lock closes the database under the watches. */
    fun stop() {
        job?.cancel()
        job = null
    }

    @OptIn(FlowPreview::class)
    private suspend fun follow() = coroutineScope {
        launch {
            // A pair released after a call was marked as owed when its session was made
            // A quiet session writes nothing by itself, this included
            ratchet.get().sessionReady.filterNot { it.quiet }.collect { ready -> guarded { if (keys.get().clearSent(ready.peerDid) > 0 || ready.wasHeld) reconcileAll() } }
        }
        launch {
            keys.get().observeOwedAgain().distinctUntilChanged().endOnLock().collect { owed -> if (owed.isNotEmpty()) guarded { reconcileAll() } }
        }
        keys.get().observeRosters().distinctUntilChanged().endOnLock().debounce(ROSTER_SETTLE_MS).collect { guarded { reconcileAll() } }
    }

    private suspend fun reconcileAll() {
        for (groupId in members.get().getOurGroups()) {
            val ours = members.get().getOurGroupDid(groupId) ?: continue
            if (mailboxes.isMailboxOrUnknown(ours)) continue
            if (outbox.get().reconcileGroupRingKey(groupId)) advertiser.get().advertiseLater(ours)
        }
    }

    private suspend fun withdraw() {
        if (keys.get().withdraw() == 0) return
        // A mailbox is skipped here as in the pass above: advertising them together would tie them in time
        for (ours in members.get().getAllOurGroupDids()) {
            if (!mailboxes.isMailboxOrUnknown(ours)) advertiser.get().advertiseLater(ours)
        }
    }

    private suspend fun guarded(work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a Room error can quote the query and its arguments
            Logger.w(TAG, "Ring keys not brought up to date (${e.javaClass.simpleName})")
        }
    }

    private companion object {
        const val TAG = "GroupRing"

        /** A group being joined writes its roster row by row. */
        const val ROSTER_SETTLE_MS = 1_000L
    }
}
