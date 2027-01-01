package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.MailboxWakeRow
import com.nyx.nyxchat.data.sync.PairDials
import com.nyx.nyxchat.data.wake.DailyMainDial
import com.nyx.nyxchat.data.wake.MailboxScheduler
import com.nyx.nyxchat.data.wake.WakeKey
import com.nyx.nyxchat.data.wake.WakeLogFollower
import com.nyx.nyxchat.data.wake.WakeLogScheduler
import com.nyx.nyxchat.data.wake.WakeSlot
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.data.wake.WakeTags
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.firstOrRefusal
import com.nyx.nyxchat.domain.devices.OwedCloses
import com.nyx.nyxchat.domain.devices.UnlinkRetry
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.ratchet.RatchetSessions
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.wake.repository.StayConnectedRepository
import com.nyx.nyxchat.domain.whistle.MailboxOutbox
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.MailboxRetries
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What ties the mailbox links to the rest of the open app for one session (`docs/protocols/mailboxes.md`,
 * "Connection strategy"):
 * - a link that authenticates sends what its chat queued while it was down;
 * - a link that ends quiet drops the invite of its mailbox once nobody can answer it any more;
 * - a send, a frame and a wake-log hit tell the [MailboxScheduler], which decides which links are up;
 * - the wake stream is followed while the app is open, and the slots that hit dial their mailboxes;
 * - what only waits on the main socket gets its one connection a day ([DailyMainDial]);
 * - the stay-connected service runs exactly while the level is Maximum, whatever an earlier run left;
 * - the closed app's wake store is kept equal to the `mailboxes` table and the chats' mutes, from the
 *   session's start on and after every change, so a restore or a mute reaches it.
 */
@Singleton
class MailboxSessionWiring @Inject internal constructor(
    private val links: MailboxLinks,
    private val registry: MailboxRegistry,
    private val scheduler: MailboxScheduler,
    private val follower: WakeLogFollower,
    private val store: WakeTagStore,
    private val maxAnonymity: MaxAnonymityMode,
    private val stayConnected: StayConnectedRepository,
    private val wakeJob: WakeLogScheduler,
    private val accountDao: dagger.Lazy<AccountDao>,
    private val messages: dagger.Lazy<MessageRepository>,
    private val unlinks: dagger.Lazy<UnlinkRetry>,
    private val invites: dagger.Lazy<InviteRepository>,
    private val outbox: dagger.Lazy<MailboxOutbox>,
    private val mainDial: DailyMainDial,
    @WebSocketScope private val scope: CoroutineScope,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val retries: dagger.Lazy<MailboxRetries>,
    private val ratchet: dagger.Lazy<RatchetSessions>,
    private val clock: StorageClock,
    private val dials: PairDials = PairDials(),
    private val waits: dagger.Lazy<NewMailboxWait>? = null,
    private val closes: dagger.Lazy<OwedCloses>? = null,
) {
    private var jobs: List<Job> = emptyList()

    fun start() {
        if (jobs.any { it.isActive }) return
        jobs = listOf(
            scope.launch {
                // One chat's queue at a time, and each mailbox's outbox behind its own queue
                val queue = Mutex()
                links.authentications.collect { did ->
                    val at = clock.nowMillis()
                    // Read as the link comes up: a dial made after this is not the one it answers
                    val swept = dials.take(did)
                    val opened = dials.opened(did)
                    launch {
                        val byWake = settleHit(did)
                        if (holds(did, asked = (opened || swept) && !byWake)) return@launch
                        queue.withLock { flushQueue(did) }
                        flushOutbox(did, at, reports = swept && !byWake)
                    }
                }
            },
            // A session can arrive on a mailbox with no main socket up, which is what the other collector of sessions runs under
            scope.launch { attempt { ratchet.get().serveHeldSessions { (our, peer) -> attempt { outbox.get().sessionArrived(our, peer) } } } },
            // A mailbox the person asked for is served as soon as a list names it, not at a turn of the sweep
            scope.launch { serveAskedFor() },
            scope.launch { links.quiet.collect { mailbox -> dropUnansweredInvite(mailbox) } },
            scope.launch { links.sends.collect { did -> launch { scheduler.send(did) } } },
            scope.launch { links.traffic.collect { did -> scheduler.touch(did) } },
            scope.launch { registry.observeWake().collect { rows -> syncWake(rows) } },
            scope.launch { follower.hits.collect { keys -> dialHits(keys) } },
            scope.launch { runMainDial() },
            scope.launch {
                keepServiceToLevel()
                dialHits(emptySet())
                follow()
            },
        )
    }

    /** Stops every watcher and lets the follower give its hold on Tor back, before the session's own hold ends. */
    suspend fun stop() {
        val ended = jobs
        jobs = emptyList()
        ended.forEach { it.cancelAndJoin() }
        // A dial of a session that is over marks no link-up of the next one
        dials.forget()
        withContext(io) { store.forgetKeys() }
    }

    private suspend fun serveAskedFor() {
        var served = emptySet<String>()
        waits?.get()?.due()?.collect { due ->
            (due - served).forEach { did -> scope.launch { scheduler.serve(did) } }
            served = due
        }
    }

    private suspend fun follow() {
        while (scope.isActive) {
            follower.follow()
            delay(FOLLOW_RETRY_MS)
        }
    }

    private suspend fun keepServiceToLevel() {
        try {
            val on = maxAnonymity.isLevelChosen && maxAnonymity.isOn()
            links.stayConnected = on
            stayConnected.set(on)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The stay-connected service was not matched to the level (${e.javaClass.simpleName})")
        }
    }

    /**
     * The hit of [did] is served: its link came up, and what waited there arrives on it. True when a hit was waiting, or when that could not
     * be read: what a wake had dialled is then taken for one.
     */
    private suspend fun settleHit(did: String): Boolean = try {
        val key = registry.wakeKeyOf(did)
        key != null &&
            withContext(io) {
                val slot = WakeSlot.id(key)
                (slot in store.read().pending).also { store.settle(slot) }
            }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "A wake hit could not be settled (${e.javaClass.simpleName})")
        true
    }

    /** Dials the mailboxes of [hit] and of the slots that hit before and have not been up since, which the store keeps. */
    private suspend fun dialHits(hit: Set<String>) {
        val ids = hit + withContext(io) { store.read().pending }
        if (ids.isEmpty()) return
        val keys = registry.observeWake().firstOrRefusal().map { it.wakeKey }.filter { WakeSlot.id(it) in ids }.toSet()
        if (keys.isNotEmpty()) scheduler.onHits(keys)
    }

    /** What no pass over every chat sends for [did] (`MailboxHold`): its sessions, then its messages, oldest first. */
    private suspend fun flushQueue(did: String) = withContext(MailboxReach(did)) {
        // The sessions first, so that what follows can be sealed
        attempt { ratchet.get().announceRestored(did) }
        attempt { ratchet.get().serveAccount(did) }
        attempt {
            val conversation = registry.conversationOf(did)
            if (conversation == null) {
                // A mailbox that is no chat's is a link pair's: a device removed while it was out of reach is told to leave when its pair connects
                unlinks.get().run(did)
            } else {
                retries.get().fromMailbox(did)
                messages.get().flushMailboxQueue(conversation, did)
                // A removed device's DID under this chat's root is closed on this mailbox and no other socket
                closes?.get()?.run(did)
            }
        }
    }

    private suspend fun attempt(send: suspend () -> Unit) {
        try {
            send()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A mailbox link could not send what it owed (${e.javaClass.simpleName})")
        }
    }

    /** Whether a mailbox just made writes nothing yet ([NewMailboxWait]); it writes nothing either when that cannot be read. */
    private suspend fun holds(did: String, asked: Boolean): Boolean = try {
        waits?.get()?.holds(did, asked) == true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "The wait of a new mailbox could not be read (${e.javaClass.simpleName})")
        true
    }

    private suspend fun flushOutbox(did: String, queuedBy: Long, reports: Boolean) {
        try {
            outbox.get().flush(did, queuedBy, reports)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The outbox of a mailbox was not replayed (${e.javaClass.simpleName})")
        }
    }

    private suspend fun dropUnansweredInvite(mailbox: QuietMailbox) {
        try {
            invites.get().dropUnansweredInvites(mailbox.since) { it == mailbox.did }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The invite of a mailbox was not checked (${e.javaClass.simpleName})")
        }
    }

    private suspend fun runMainDial() {
        try {
            mainDial.run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The daily main connection stopped for this session (${e.javaClass.simpleName})")
        }
    }

    private suspend fun syncWake(rows: List<MailboxWakeRow>) = withContext(io) {
        try {
            // A mailbox that is being closed no longer raises a notification, though its row stays until the mediator has closed it
            store.sync(rows.filter { it.state != MailboxState.CLOSING.name }.map { WakeKey(it.wakeKey, it.muteUntilMs) }, padSeed())
            wakeJob.sync()
        } catch (e: IOException) {
            Logger.w(TAG, "The wake store was not kept equal to the mailboxes (${e.javaClass.simpleName})")
        }
    }

    /** The seed of the wake padding: made at the first sync and kept in the account row, behind the PIN. */
    private suspend fun padSeed(): ByteArray {
        val dao = accountDao.get()
        val stored = dao.wakePadSeed() ?: run {
            dao.createWakePadSeed(Base64Url.encode(ByteArray(WakeTags.KEY_BYTES).also(SecureRandom()::nextBytes)))
            checkNotNull(dao.wakePadSeed())
        }
        return checkNotNull(Base64Url.decode(stored, WakeTags.KEY_BYTES)) { "The wake padding seed is damaged" }
    }

    private companion object {
        const val TAG = "MailboxSessionWiring"
        const val FOLLOW_RETRY_MS = 30_000L
    }
}
