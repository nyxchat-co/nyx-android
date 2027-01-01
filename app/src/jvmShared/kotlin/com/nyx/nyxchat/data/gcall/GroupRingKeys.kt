package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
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
 * own: the app it had before may have dropped ours. No later one does. A linked device has keys of its own, for the DIDs it speaks
 * as, where its platform has push at all: a desktop has none, so it makes none. A DID on a mailbox has none. At Maximum our keys
 * are taken back and each group DID is advertised once more, now as not callable; the way back down makes new ones.
 */
@Singleton
class GroupRingKeys @Inject internal constructor(
    private val keys: dagger.Lazy<GroupRingKeyDao>,
    private val members: dagger.Lazy<GroupMemberDao>,
    private val outbox: dagger.Lazy<ControlOutboxRepository>,
    private val advertiser: dagger.Lazy<MediatorAuthAdvertiser>,
    private val ratchet: dagger.Lazy<RatchetService>,
    private val mailboxes: MailboxDids,
    private val devices: dagger.Lazy<CallDevices>,
    private val push: dagger.Lazy<PushRegistrationRepository>,
    private val route: MediatorRouteStore,
    @WebSocketScope private val scope: CoroutineScope,
) {
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            guarded {
                if (!push.get().isAvailable) return@guarded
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
        val seats = LinkedHashMap<String, String>()
        for (groupId in members.get().getOurGroups()) {
            val ours = seatOf(members.get().getOurGroupDid(groupId) ?: continue) ?: continue
            if (!mailboxes.isMailboxOrUnknown(ours)) seats[groupId] = ours
        }
        // The outbox picks the one whose number is raised among all that this pass reconciles
        val among = seats.keys.toList()
        for ((groupId, ours) in seats) {
            if (outbox.get().reconcileGroupRingKey(groupId, among)) advertiser.get().advertiseLater(ours)
        }
    }

    private suspend fun withdraw() {
        if (keys.get().withdraw() == 0) return
        // A mailbox is skipped here as in the pass above: advertising them together would tie them in time
        for (root in members.get().getAllOurGroupDids()) {
            val ours = seatOf(root) ?: continue
            if (!mailboxes.isMailboxOrUnknown(ours)) advertiser.get().advertiseLater(ours)
        }
    }

    /**
     * The DID this install is rung under where the group names our [root], which a mailbox and an advertise go by: the root on the main
     * device, its own DID on a linked one, and null on a linked one that has none there yet.
     */
    private suspend fun seatOf(root: String): String? = devices.get().ownDevice(root)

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
