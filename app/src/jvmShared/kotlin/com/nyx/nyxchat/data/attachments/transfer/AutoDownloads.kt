package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadRule
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** What automatic downloads wait on (`docs/protocols/attachments.md`, "On the device"): the app in the foreground, and a network. */
interface DownloadConditions {
    /** True while the app is in the foreground. */
    val foreground: StateFlow<Boolean>

    /** The network a download would run on now. */
    val network: StateFlow<DownloadNetwork>
}

/**
 * The automatic downloads (`docs/protocols/attachments.md`, "On the device"): the received items
 * that download with no tap.
 *
 * - **What comes in.** [enqueue] takes the id of a message whose descriptor was just stored, and
 *   only records it: the inbound handler that calls it returns at once. Each of its items is
 *   then decided once by [AutoDownloadPolicy]: downloaded now, held until the network allows it, or
 *   left to a tap. A download that was started and did not finish, in this process or in one that
 *   died ([resumeAfterPin]), is resumed with no new decision and no new count, on the network its
 *   rule allows: an item held to unmetered networks waits for one, any other goes on over whatever
 *   network there is.
 * - **When.** In this process, never in a job, two items at a time, and only while the app is in
 *   the foreground, has a network ([DownloadConditions]) and a usable session. They need no
 *   foreground service. When the app leaves the foreground or the network goes, what runs is
 *   cancelled, keeping what landed in its `.part`, and resumes on the next foregrounding or network.
 *   A descriptor stored while the app is in the background, over a socket still open (decision B),
 *   therefore starts nothing until the app is back. A download held to unmetered networks is
 *   cancelled the same way once the network is no longer one, and goes on at the next unmetered
 *   network.
 * - **The lock** ([stop], from the app lock's cleanup) cancels them, and nothing starts again until
 *   the next PIN ([resumeAfterPin]).
 * - **Never dials.** A download whose grant finds no socket waits, and is tried again on the next
 *   authenticated connection or the next foregrounding.
 * - **A chat on a mailbox at Maximum** ([MailboxHold]) starts only for something of its own mailbox: a message of
 *   its that was just stored, or that mailbox's authentication, and only while its link is up for reasons of its own. Its
 *   grant is asked under a [MailboxReach] of its DID, so no link is woken: a download never dials. A connection of the main
 *   account, a foregrounding and a change of network start nothing of it: one such event would otherwise ask on several
 *   mailboxes at once. One download of such a chat runs at a time. A mailbox whose link is up keeps its events, since it
 *   will not authenticate again, and a download whose tries were spent there is tried again after a wait drawn from one
 *   that doubles from a minute. The sweep dials a mailbox that still has a download to finish.
 * - **Tapped items** belong to the download job ([TappedDownloads]); these leave them alone.
 * - **Whistle threads**: nothing in one is ever chosen here. An organisation's image
 *   downloads only when the source taps it, so its descriptor is never decided, and one left
 *   `DOWNLOADING` by a tap in a process that died goes back to `REMOTE`, for another tap, rather
 *   than resuming on its own.
 * - **Stopped items** ([leaveToTap], from the control on the ring): the download running on one
 *   is cancelled, keeping what landed, and the item is left to a tap, decided no more.
 *
 * What is waiting lives in this process: a process that dies forgets which stored messages it was
 * to look at, and the downloads it started are resumed after the next PIN. The ids it holds are
 * local ids and message ids, kept in memory only.
 */
@Singleton
class AutoDownloads internal constructor(
    private val session: SessionUsableCheck,
    private val store: Lazy<DownloadStore>,
    private val downloader: Lazy<ItemDownloader>,
    private val policy: AutoDownloadPolicy,
    private val tapped: TappedDownloads,
    private val conditions: DownloadConditions,
    private val connections: Flow<Unit>,
    private val scope: CoroutineScope,
    private val sleep: suspend (Long) -> Unit,
    private val mailboxChats: MailboxChats = NoMailboxChats,
    private val hold: MailboxHold = MailboxHold.None,
    private val authentications: Flow<String> = emptyFlow(),
    private val random: Random = Random.Default,
) {
    @Inject
    constructor(
        session: SessionUsableCheck,
        store: Lazy<DownloadStore>,
        downloader: Lazy<ItemDownloader>,
        policy: AutoDownloadPolicy,
        tapped: TappedDownloads,
        conditions: DownloadConditions,
        webSocketRepository: WebSocketRepository,
        @WebSocketScope scope: CoroutineScope,
        mailboxChats: MailboxChats,
        hold: MailboxHold,
        mailboxLinks: Lazy<MailboxLinks>,
    ) : this(
        session = session,
        store = store,
        downloader = downloader,
        policy = policy,
        tapped = tapped,
        conditions = conditions,
        // Each new authenticated connection
        connections = webSocketRepository.isConnected.drop(1).filter { it }.map { },
        scope = scope,
        sleep = { delay(it) },
        mailboxChats = mailboxChats,
        hold = hold,
        authentications = flow { emitAll(mailboxLinks.get().authentications) },
    )

    /** Guards the sets below. */
    private val lock = Any()

    /** Stored messages whose items are still to decide or to finish, oldest first. */
    private val pending = LinkedHashSet<String>()

    /** Items left `DOWNLOADING` before the last PIN, to resume with no new decision, on a network their rule allows. */
    private val resumable = LinkedHashSet<String>()

    /** Items left to a tap in this process, by the policy or by the user stopping them; they are neither decided nor resumed again. */
    private val leftToTap = HashSet<String>()

    /** Items waiting for a connection, or whose tries were spent: left until the next connection or round. */
    private val stalled = HashSet<String>()

    /** The mailboxes whose link has authenticated, and the messages just stored, since the network last changed: what may start of a mailbox chat. */
    private val authenticated = HashSet<String>()
    private val arrived = HashSet<String>()

    /** The mailbox of each item of [stalled] that is one of a mailbox chat, and how long its next wait is. */
    private val stalledOn = HashMap<String, String>()
    private val mailboxWaits = HashMap<String, Long>()

    /** The mailboxes a download runs on: one does on each at a time. */
    private val asking = HashSet<String>()

    /** Items downloading now. */
    private val running = HashSet<String>()

    /** The coroutine downloading each running item, for [leaveToTap] to cancel. */
    private val jobs = HashMap<String, Job>()

    /** False from the app lock to the next PIN. */
    private val enabled = MutableStateFlow(true)

    /** Moves whenever there may be something new to start. */
    private val work = MutableStateFlow(0L)

    private val started = AtomicBoolean(false)

    /** [messageId]'s descriptor was stored: its items are decided once the conditions allow. Only records it. */
    fun enqueue(messageId: String) {
        synchronized(lock) {
            pending += messageId
            if (conditions.foreground.value) arrived += messageId
        }
        wake()
    }

    /**
     * After a PIN: what the app lock stopped starts again, and every download a process left
     * unfinished is resumed, except the ones the user tapped, which the download job resumes.
     */
    suspend fun resumeAfterPin() {
        // Every lane's: a whistle thread's item a process left DOWNLOADING goes back to a tap ([next])
        val unfinished = store.get().downloading(lane = null).map { it.id }.filter { it !in tapped }
        synchronized(lock) {
            resumable += unfinished
            stalled.clear()
            stalledOn.clear()
        }
        enabled.value = true
        wake()
    }

    /** The app lock: every download in flight is cancelled, and nothing starts until [resumeAfterPin]. */
    fun stop() {
        enabled.value = false
    }

    /**
     * The user stopped [itemId]'s download: the download running on it here, if any, is
     * cancelled with what landed kept in its `.part`, and the item is left to a tap from now on,
     * whatever the policy would decide for it. The row itself is the caller's to move.
     */
    fun leaveToTap(itemId: String) {
        val job = synchronized(lock) {
            leftToTap += itemId
            jobs[itemId]
        }
        job?.cancel()
    }

    /** Looks again at what waits, after a change of what holds an item that no connection or network tells of. */
    fun recheck() {
        synchronized(lock) { stalled.retainAll(stalledOn.keys) }
        wake()
    }

    private fun wake() {
        work.update { it + 1 }
        if (!started.compareAndSet(false, true)) return
        scope.launch { follow() }
        scope.launch {
            authentications.collect { did ->
                synchronized(lock) {
                    // What spent its tries on this mailbox goes again at its authentication
                    val again = stalledOn.filterValues { it == did }.keys.toList()
                    stalled -= again.toSet()
                    stalledOn.keys.removeAll(again.toSet())
                    if (conditions.foreground.value) authenticated += did
                }
                work.update { it + 1 }
            }
        }
    }

    /** Runs a round while the app is in the foreground, on a network, between a PIN and the lock. */
    private suspend fun follow() {
        combine(conditions.foreground, conditions.network, enabled) { foreground, network, on -> foreground && on && network != DownloadNetwork.NONE }
            .distinctUntilChanged()
            // A change to false cancels the round, and with it every download in flight
            .collectLatest { runnable ->
                if (!runnable) {
                    forgetMailboxEvents()
                    return@collectLatest
                }
                // A mailbox chat's stalled item waits for its own time or authentication
                synchronized(lock) { stalled.retainAll(stalledOn.keys) }
                round()
            }
    }

    /** Starts what can start, [CONCURRENCY] at a time, until it is cancelled. */
    private suspend fun round(): Unit = coroutineScope {
        // A new connection, or a network of another kind, can let something waiting go
        launch {
            connections.collect {
                synchronized(lock) { stalled.retainAll(stalledOn.keys) }
                work.update { it + 1 }
            }
        }
        launch {
            var seen: DownloadNetwork? = null
            conditions.network.collect { network ->
                // Another network lets nothing of a mailbox chat go by itself: its link reconnects, and says so
                if (seen != null && seen != network) forgetMailboxEvents()
                seen = network
                work.update { it + 1 }
            }
        }

        val slots = Semaphore(CONCURRENCY)
        while (true) {
            val seen = work.value
            slots.acquire()
            val next = try {
                next()
            } catch (e: CancellationException) {
                slots.release()
                throw e
            } catch (e: Exception) {
                // A storage failure: wait for the next change rather than spin. The type only.
                Logger.e(TAG, "Automatic download not chosen: ${e.javaClass.simpleName}")
                null
            }
            if (next == null) {
                slots.release()
                work.first { it != seen }
                continue
            }
            // Started once it is on record, so a stop that comes at once still finds it
            val job = launch(start = CoroutineStart.LAZY) {
                try {
                    val mailbox = next.mailbox
                    if (mailbox == null) fetch(next) else withContext(MailboxReach(mailbox.did)) { fetch(next) }
                } finally {
                    synchronized(lock) {
                        running -= next.itemId
                        jobs.remove(next.itemId)
                        next.mailbox?.let { asking -= it.did }
                    }
                    slots.release()
                    work.update { it + 1 }
                }
            }
            synchronized(lock) { jobs[next.itemId] = job }
            job.start()
        }
    }

    /** An item claimed to start; [unmeteredOnly] when its rule holds it to unmetered networks, [mailbox] when its chat is on one at Maximum. */
    private data class Claimed(val itemId: String, val unmeteredOnly: Boolean, val mailbox: Mailbox? = null)

    /** The mailbox [did] a download is asked from, for the message [messageId]. */
    private class Mailbox(val did: String, val messageId: String)

    /** What [gateOf] says of an item: nothing holds it, its mailbox may be asked now, or it waits for its mailbox. */
    private class Gate(val open: Boolean, val mailbox: Mailbox? = null)

    private suspend fun gateOf(item: AttachmentEntity): Gate {
        // Asked of nobody until the chat has a mailbox of its own, whose link-up brings it back here
        if (mailboxChats.awaitsMailbox(item.conversationId)) return Gate(open = false)
        val did = mailboxChats.mailboxDidOf(item.conversationId)?.takeIf { hold.holds(it) } ?: return Gate(open = true)
        val due = synchronized(lock) { did in authenticated || item.messageId in arrived }
        if (!due || !hold.goesNow(did)) return Gate(open = false)
        // Kept while the link is up: a message's own event does not outlast a background or another network
        synchronized(lock) { authenticated += did }
        return Gate(open = true, mailbox = Mailbox(did, item.messageId))
    }

    /** Drops the events of the mailboxes whose link is down, which authenticates again; one that is up will not. */
    private suspend fun forgetMailboxEvents() {
        val down = synchronized(lock) { authenticated.toList() }.filterNot { hold.goesNow(it) }
        synchronized(lock) {
            authenticated -= down.toSet()
            arrived.clear()
        }
    }

    private suspend fun fetch(claimed: Claimed) = if (claimed.unmeteredOnly) downloadWhileUnmetered(claimed) else download(claimed)

    /**
     * Downloads [itemId] while the network is unmetered: once it is not, the download is cancelled,
     * keeping what landed, and the item waits for the next unmetered network.
     */
    private suspend fun downloadWhileUnmetered(claimed: Claimed): Unit = coroutineScope {
        val run = launch { download(claimed) }
        val watch = launch {
            conditions.network.first { it != DownloadNetwork.UNMETERED }
            run.cancel()
        }
        run.join()
        watch.cancel()
    }

    /** The next item to start, claimed as running, or null when nothing can start now. */
    private suspend fun next(): Claimed? {
        if (!session.checkSessionUsable()) return null
        val store = store.get()
        val network = conditions.network.value

        for (itemId in synchronized(lock) { resumable.toList() }) {
            val item = store.item(itemId)
            if (item == null || item.transferState != TransferState.DOWNLOADING.name || itemId in tapped || isLeftToTap(itemId)) {
                synchronized(lock) { resumable -= itemId }
                continue
            }
            val origin = store.origin(item.messageId)
            if (origin?.conversationType == ConversationType.WHISTLE) {
                // Only a tap downloads in a whistle thread: the one that started it is gone with its process
                store.transition(itemId, listOf(TransferState.DOWNLOADING), TransferState.REMOTE)
                synchronized(lock) { resumable -= itemId }
                continue
            }
            val unmeteredOnly = unmeteredOnly(item, origin)
            if (unmeteredOnly && network != DownloadNetwork.UNMETERED) continue
            val gate = gateOf(item)
            if (gate.open && claim(itemId, gate.mailbox)) return Claimed(itemId, unmeteredOnly, gate.mailbox)
        }

        for (messageId in synchronized(lock) { pending.toList() }) {
            val origin = store.origin(messageId)
            var open = false
            // A whistle thread's items wait for a tap, whatever their state
            if (origin != null && origin.conversationType != ConversationType.WHISTLE) {
                for (item in store.items(messageId)) {
                    // A tapped item is the download job's; one left to a tap waits for one
                    if (item.id in tapped || isLeftToTap(item.id)) continue
                    val gate = gateOf(item)
                    if (!gate.open) {
                        // Kept for the event of its mailbox, undecided and uncounted
                        open = open || item.transferState == TransferState.REMOTE.name || item.transferState == TransferState.DOWNLOADING.name
                        continue
                    }
                    when (item.transferState) {
                        // Started before: no new decision and no new count, on a network its rule allows
                        TransferState.DOWNLOADING.name -> {
                            open = true
                            val unmeteredOnly = unmeteredOnly(item, origin)
                            if (unmeteredOnly && network != DownloadNetwork.UNMETERED) continue
                            if (claim(item.id, gate.mailbox)) return Claimed(item.id, unmeteredOnly, gate.mailbox)
                        }
                        TransferState.REMOTE.name -> {
                            val kind = AttachmentKind.entries.firstOrNull { it.name == item.kind }
                            val decision = kind?.let { policy.decide(origin.conversationType, it, item.paddedSize, network, origin.senderDid) } ?: AutoDownloadDecision.TAP
                            when (decision) {
                                AutoDownloadDecision.DOWNLOAD -> {
                                    open = true
                                    if (store.transition(item.id, listOf(TransferState.REMOTE), TransferState.DOWNLOADING) && claim(item.id, gate.mailbox)) {
                                        return Claimed(item.id, unmeteredOnly(item, origin), gate.mailbox)
                                    }
                                }
                                AutoDownloadDecision.WAIT -> open = true
                                AutoDownloadDecision.TAP -> synchronized(lock) { leftToTap += item.id }
                            }
                        }
                        else -> Unit
                    }
                }
            }
            if (!open) {
                synchronized(lock) {
                    pending -= messageId
                    arrived -= messageId
                }
            }
        }
        return null
    }

    /**
     * Whether [item]'s rule holds it to unmetered networks, whatever started it. One whose
     * message or kind is unknown is not held: its download finds that out and ends.
     */
    private suspend fun unmeteredOnly(item: AttachmentEntity, origin: DownloadStore.Origin?): Boolean {
        val kind = AttachmentKind.entries.firstOrNull { it.name == item.kind } ?: return false
        if (origin == null) return false
        return policy.rule(origin.conversationType, kind, item.paddedSize) == AutoDownloadRule.UNMETERED_ONLY
    }

    private fun isLeftToTap(itemId: String): Boolean = synchronized(lock) { itemId in leftToTap }

    /** Marks [itemId] running, unless it runs or is stalled already, or it is a mailbox chat's and another of that chat runs. */
    private fun claim(itemId: String, mailbox: Mailbox?): Boolean = synchronized(lock) {
        if (itemId in running || itemId in stalled || (mailbox != null && mailbox.did in asking)) return false
        running += itemId
        if (mailbox != null) asking += mailbox.did
        true
    }

    /** One item, with a few tries inside the round; then it waits for the next connection or round. */
    private suspend fun download(claimed: Claimed) {
        val itemId = claimed.itemId
        var backOff = 0L
        for (tried in 1..MAX_ATTEMPTS) {
            val outcome = try {
                downloader.get().download(itemId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A bug or a storage failure; the next try starts from what is stored. The type only.
                Logger.e(TAG, "Automatic download failed: ${e.javaClass.simpleName}")
                DownloadOutcome.Retry(UNEXPECTED_RETRY_MS)
            }
            when (outcome) {
                is DownloadOutcome.Settled, DownloadOutcome.Gone -> {
                    synchronized(lock) {
                        resumable -= itemId
                        mailboxWaits.remove(itemId)
                    }
                    return
                }
                // Refused for good: `REMOTE` again, and left to a tap rather than decided again
                DownloadOutcome.Stopped -> {
                    synchronized(lock) {
                        resumable -= itemId
                        leftToTap += itemId
                    }
                    return
                }
                DownloadOutcome.WaitForConnection -> break
                is DownloadOutcome.Retry -> {
                    backOff = maxOf(outcome.afterMs, backOff * 2).coerceAtMost(MAX_BACK_OFF_MS)
                    if (tried == MAX_ATTEMPTS) break
                    sleep(backOff)
                }
            }
        }
        val mailbox = claimed.mailbox
        synchronized(lock) { stalled += itemId }
        if (mailbox != null) tryAgainLater(itemId, mailbox.did)
    }

    /**
     * A mailbox chat's item spent its tries. It waits for the next authentication of its mailbox, or for a time of its own:
     * a link that stays up authenticates no more.
     */
    private fun tryAgainLater(itemId: String, did: String) {
        val wait = synchronized(lock) {
            stalledOn[itemId] = did
            ((mailboxWaits[itemId] ?: 0) * 2).coerceIn(MAILBOX_RETRY_MS, MAILBOX_RETRY_MAX_MS).also { mailboxWaits[itemId] = it }
        }
        scope.launch {
            // Drawn at random, so that no return keeps a beat
            delay(wait + random.nextLong(wait + 1))
            synchronized(lock) {
                stalled -= itemId
                stalledOn.remove(itemId)
            }
            work.update { it + 1 }
        }
    }

    private companion object {
        const val TAG = "AutoDownloads"

        /** Automatic downloads at a time. */
        const val CONCURRENCY = 2

        /** Tries of one item within one round. */
        const val MAX_ATTEMPTS = 3

        /** The wait before trying again after what nobody expected. */
        const val UNEXPECTED_RETRY_MS = 1_000L

        /** The longest wait between two tries. */
        const val MAX_BACK_OFF_MS = 60_000L

        /** The first and the longest wait before a mailbox chat's item whose tries were spent is tried again. */
        const val MAILBOX_RETRY_MS = 60_000L
        const val MAILBOX_RETRY_MAX_MS = 15L * 60 * 1000
    }
}
