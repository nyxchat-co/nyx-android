package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.domain.backup.BackupOutdated
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.ratchet.RatchetSessions
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [RatchetSessions] over [RatchetService], the message outbox and the peer directory.
 *
 * A resend of history is sent to a peer at most once in [AppConstants.Ratchet.RESEND_MIN_INTERVAL_MS]:
 * an `init` is taken whenever it is newer than the last, and each one that asks for a resend
 * would otherwise cost the device the whole of it again. The debt stays in the database
 * ([RatchetService.owedWork]) and is served when the time is up, so nothing is dropped, only
 * spread out.
 */
@Singleton
class RatchetSessionsImpl internal constructor(
    private val service: dagger.Lazy<RatchetService>,
    private val messages: dagger.Lazy<MessageRepository>,
    private val directory: RatchetPeerDirectory,
    private val initSender: dagger.Lazy<RatchetInitSender>,
    private val control: dagger.Lazy<ControlOutboxRepository>,
    private val chatLines: dagger.Lazy<MessageControlRepository>,
    private val peerDevices: PeerDevices,
    private val lists: dagger.Lazy<DeviceListsRepository>,
    private val mainReplaced: MainReplacedGuard,
    private val devices: LinkedDevices,
    private val advertiser: dagger.Lazy<MediatorAuthAdvertiser>,
    private val backup: BackupOutdated,
    private val pay: PayFunding,
    private val mailboxes: MailboxHold = MailboxHold.None,
    private val now: () -> Long,
    private val introductions: dagger.Lazy<Introductions>? = null,
) : RatchetSessions {

    @Inject
    constructor(
        service: dagger.Lazy<RatchetService>,
        messages: dagger.Lazy<MessageRepository>,
        directory: RatchetPeerDirectory,
        initSender: dagger.Lazy<RatchetInitSender>,
        control: dagger.Lazy<ControlOutboxRepository>,
        chatLines: dagger.Lazy<MessageControlRepository>,
        peerDevices: PeerDevices,
        lists: dagger.Lazy<DeviceListsRepository>,
        mainReplaced: MainReplacedGuard,
        devices: LinkedDevices,
        mailboxes: MailboxHold,
        advertiser: dagger.Lazy<MediatorAuthAdvertiser>,
        backup: BackupOutdated,
        pay: PayFunding,
        introductions: dagger.Lazy<Introductions>,
    ) : this(service, messages, directory, initSender, control, chatLines, peerDevices, lists, mainReplaced, devices, advertiser, backup, pay, mailboxes, { System.currentTimeMillis() }, introductions)

    /** When the last resend of history to each pair (our DID, peer DID) started and was done. */
    private val resentAt = ConcurrentHashMap<Pair<String, String>, Long>()

    /** Held while a pair is served, so a pass of the main socket and one of a whistle link do not send the same debt twice. */
    private val serving = Mutex()

    override suspend fun handleInit(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString("type") != RatchetWire.TYPE_INIT) return
            // The init is a bare type: one inside a ratchet frame is not the frame the protocol defines
            if (InboundChannel.isRatchet(json)) return
            val from = json.optString("from").takeIf { it.isNotEmpty() } ?: return
            val ourDid = json.optJSONArray("to")?.optString(0)?.takeIf { it.isNotEmpty() } ?: return
            var left: String? = null
            val outcome = service.get().acceptInit(ourDid, from, InboundChannel.createdTimeOf(json), json.optJSONObject("body")) { devices, movedBack ->
                when {
                    // Our main device with another key on the link pair: the old phone holds the link keys too, so the pair is shut until the user confirms
                    directory.isMainLinkPeer(ourDid, from) -> mainReplaced.markReplaced()
                    // A root with another identity key starts a new list generation, in a group as in a chat; a linked device's key comes from its list
                    peerDevices.rootOf(from) == from && !directory.isOwnRoot(from) -> lists.get().startGeneration(ourDid, from, devices)
                }
                // A chat that moved back is named by the move, not looked up by the sender's DID
                val chat = movedBack?.conversationId ?: messages.get().findConversationByParticipantDid(from)?.takeIf { it.type == ConversationType.DIRECT }?.id
                if (chat != null) chatLines.get().applyDeviceRestored(chat)
                if (movedBack != null) {
                    left = movedBack.peerDid
                    backup.mark()
                }
            }
            if (outcome == InitOutcome.ACCEPTED_FORMER_DID) {
                // The ring verifier of the pair is derived from both DIDs
                advertiser.get().advertiseLater(ourDid)
                // Once the move is committed: nothing is sent to the DID the contact leaves, so nothing should pay for its mark
                left?.let { pay.forget(listOf(it)) }
            }
            Logger.d(TAG, "Init settled: ${outcome.name}")
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable init ignored")
        }
    }

    override suspend fun flushUntilCancelled(onSessionReady: suspend (Pair<String, String>?) -> Unit) = coroutineScope {
        val ratchet = service.get()
        val later = Deferrals(this, ratchet, onSessionReady)
        ratchet.sessionReady
            // The sweep runs once the subscription is registered, so a session made while it works is
            // nudged to the collector rather than lost, and one made before it is in the database
            .onSubscription { sweep(ratchet, onSessionReady, later) }
            .collect { ready ->
                flushing {
                    if (mailboxes.holds(ready.ourDid)) return@flushing
                    later.after(ready.ourDid, ready.peerDid, serve(ratchet, ready.ourDid, ready.peerDid))
                    if (!ratchet.isHeld(ready.ourDid, ready.peerDid)) directory.parkSpare(ready.ourDid, ready.peerDid) { ratchet.mintBundle(ready.ourDid) }
                    onSessionReady(ready.ourDid to ready.peerDid)
                }
            }
    }

    override suspend fun serveHeldSessions(onSessionReady: suspend (Pair<String, String>) -> Unit) {
        val ratchet = service.get()
        ratchet.sessionReady.collect { ready ->
            flushing {
                if (!mailboxes.holds(ready.ourDid)) return@flushing
                // The session is something of that mailbox: it writes no other
                withContext(MailboxReach(mailboxes.wireDidOf(ready.ourDid))) {
                    // No timer writes a held mailbox: a resend put off stays owed until its link is next up
                    if (!ready.quiet && mailboxes.goesNow(ready.ourDid)) serve(ratchet, ready.ourDid, ready.peerDid)
                    if (!ratchet.isHeld(ready.ourDid, ready.peerDid)) directory.parkSpare(ready.ourDid, ready.peerDid) { ratchet.mintBundle(ready.ourDid) }
                    // A quiet one waits for the mailbox's own link-up, with what waits for it
                    if (!ready.quiet) onSessionReady(ready.ourDid to ready.peerDid)
                }
            }
        }
    }

    private suspend fun flushing(flush: suspend () -> Unit) {
        try {
            flush()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only; what stays owed is in the database and the next connect's sweep sends it
            Logger.e(TAG, "Flush after a session failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The resends [serve] put off, each served once its time is up, in the scope of the connection:
     * one per pair at a time, so a flood of `init`s schedules one wait, not one each. What a
     * connection that ends first leaves owed is served by the next connect's sweep.
     */
    private inner class Deferrals(
        private val scope: CoroutineScope,
        private val ratchet: RatchetService,
        private val onSessionReady: suspend (Pair<String, String>?) -> Unit,
    ) {
        private val waiting = ConcurrentHashMap.newKeySet<Pair<String, String>>()

        /** Waits [waitMs] to serve ([ourDid], [peerDid]) again, when [waitMs] is not zero. */
        fun after(ourDid: String, peerDid: String, waitMs: Long) {
            if (waitMs <= 0 || !waiting.add(ourDid to peerDid)) return
            scope.launch {
                try {
                    delay(waitMs)
                    waiting.remove(ourDid to peerDid)
                    // A pair whose mailbox became held meanwhile waits for its link
                    if (mailboxes.holds(ourDid)) return@launch
                    serve(ratchet, ourDid, peerDid, due = true)
                    onSessionReady(ourDid to peerDid)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Deferred resend failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * Serves every pair that a session already exists for and something waits on: what the
     * sessions owe ([RatchetService.owedWork]) and what the outbox holds for a session that has
     * arrived since ([MessageRepository.pairsAwaitingSession]). A nudge that nobody collected, a
     * flush that threw and a process that died between the commit of a session and its flush all
     * end up here. A pair of a held mailbox ([MailboxHold]) waits for that mailbox's link ([serveAccount]).
     * On a linked device a waiting pair with no session asks for one again ([Introductions.resume]): the
     * outbox names our root, and what waited for the main device to announce it was held in memory only.
     */
    private suspend fun sweep(ratchet: RatchetService, onSessionReady: suspend (Pair<String, String>?) -> Unit, later: Deferrals) {
        try {
            val pairs = LinkedHashSet<Pair<String, String>>()
            for (work in ratchet.owedWork()) pairs += work.ourDid to work.peerDid
            val linked = introductions?.get()
            // By the pair it is asked for on, the pair the outbox names
            val unmet = LinkedHashMap<Pair<String, String>, Pair<String, String>>()
            for (pair in messages.get().pairsAwaitingSession()) {
                val wire = linked?.wireOf(pair.first)
                val ourDid = wire ?: pair.first
                if (ratchet.hasSession(ourDid, pair.second)) {
                    pairs += ourDid to pair.second
                } else if (wire != null) {
                    unmet[wire to pair.second] = pair
                }
            }
            // A session made while nothing collected [RatchetService.sessionReady] still parks its spare
            val peers = directory.allPeers()
            for (peer in peers) {
                if (ratchet.hasSession(peer.ourDid, peer.peerDid) && !ratchet.isHeld(peer.ourDid, peer.peerDid)) directory.parkSpare(peer.ourDid, peer.peerDid) { ratchet.mintBundle(peer.ourDid) }
            }
            val served = pairs.filterNot { mailboxes.holds(it.first) }
            for ((ourDid, peerDid) in served) {
                try {
                    later.after(ourDid, peerDid, serve(ratchet, ourDid, peerDid))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Sweep of a session failed: ${e.javaClass.simpleName}")
                }
            }
            if (served.isNotEmpty()) onSessionReady(null)
            if (linked != null && unmet.isNotEmpty()) {
                val since = peers.associate { (it.ourDid to it.peerDid) to it.since }
                for ((pair, stored) in unmet) {
                    if (!mailboxes.holds(pair.first)) askAgain(ratchet, linked, pair, since[stored] ?: 0L)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Session sweep failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Asks a session for a pair that holds an unsent message. Each `init` wakes the contact, so one that does not answer is asked
     * no sooner than a day later while the pair is young and a week later after that, whatever the number of connects.
     */
    private suspend fun askAgain(ratchet: RatchetService, linked: Introductions, pair: Pair<String, String>, since: Long) {
        val (ourDid, peerDid) = pair
        val interval = if (now() - since < AppConstants.Ratchet.RESTORE_YOUNG_PAIR_MS) AppConstants.Ratchet.RESTORE_YOUNG_PAIR_MS else AppConstants.Ratchet.RESTORE_OLD_PAIR_INTERVAL_MS
        try {
            linked.resume(ourDid, peerDid) { if (ratchet.needsSession(ourDid, peerDid, interval)) ratchet.requestReset(ourDid, peerDid, InitReason.NEW) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "A waiting pair was not asked for: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun serveAccount(ourDid: String) {
        try {
            val ratchet = service.get()
            val pairs = LinkedHashSet<Pair<String, String>>()
            for (work in ratchet.owedWork()) if (mailboxes.takes(work.ourDid, ourDid)) pairs += work.ourDid to work.peerDid
            for (pair in messages.get().pairsAwaitingSession()) {
                if (mailboxes.takes(pair.first, ourDid) && ratchet.hasSession(pair.first, pair.second)) pairs += pair
            }
            for ((pairDid, peerDid) in pairs) {
                try {
                    // A resend put off for the minimum interval stays owed: the next pass serves it
                    serve(ratchet, pairDid, peerDid)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Serving an account failed: ${e.javaClass.simpleName}")
                }
            }
            askOwnRoot(ratchet, ourDid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Serving an account failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * A linked device starts the session between its DID of a chat and our root once that root's list names the DID: the main
     * device asks none of a device, and what it keeps of the chat for this one waits for that session. Asked again after a
     * day when no answer made it.
     */
    private suspend fun askOwnRoot(ratchet: RatchetService, ourDid: String) {
        val root = peerDevices.rootNaming(ourDid) ?: return
        if (ratchet.needsSession(ourDid, root, AppConstants.Ratchet.RESTORE_YOUNG_PAIR_MS)) ratchet.requestReset(ourDid, root, InitReason.NEW)
    }

    /**
     * What the session of ([ourDid], [peerDid]) owes, then what waited for it: the first frame of
     * an accepted `init`, the outbox of the pair, and the resend of what the peer may have lost.
     * Each debt is cleared once it is done, so a failure leaves the rest owed. A resend that the
     * last one is too close to is not done and stays owed: the time left is returned, `0` when
     * nothing waits. [due] serves it whatever the last one was, for the wait that has run out. A
     * resend of a whistle account stays owed too while its link is down, at the start and at the end,
     * since a send on a link that is down takes nothing and says nothing.
     *
     * One pair is served at a time, whichever pass asks: the flush of the main socket and the link of
     * a whistle account both do.
     */
    private suspend fun serve(ratchet: RatchetService, ourDid: String, peerDid: String, due: Boolean = false): Long = serving.withLock {
        // Served once it is released, which announces it
        if (ratchet.isHeld(ourDid, peerDid)) return@withLock 0L
        val owed = ratchet.owedOf(ourDid, peerDid)
        if (owed?.hello == true && initSender.get().sendHello(ourDid, peerDid)) ratchet.helloDone(ourDid, peerDid)
        messages.get().flushAwaitingSession(ourDid, peerDid)
        if (owed?.resend != true) return@withLock 0L
        val pair = ourDid to peerDid
        val t = now()
        val last = resentAt[pair]
        val remaining = if (due || last == null) 0L else last + AppConstants.Ratchet.RESEND_MIN_INTERVAL_MS - t
        if (remaining > 0) return@withLock remaining
        if (!initSender.get().canSendFrom(ourDid)) return@withLock 0L
        messages.get().resendUndelivered(ourDid, peerDid, owed.haveUntil)
        // Each older message went out under its own lifetime: the chat's setting is owed on its own
        control.get().owePeerTimer(ourDid, peerDid)
        // The same for our name, in each chat and group we share with the peer
        control.get().owePeerProfile(ourDid, peerDid)
        if (!initSender.get().canSendFrom(ourDid)) return@withLock 0L
        resentAt[pair] = t
        ratchet.resendDone(ourDid, peerDid)
        0L
    }

    override suspend fun announceRestored(ourDid: String?) {
        // A linked device keeps its sessions under its device DIDs and holds no root ratchet account: an init minted for the root would replace the peer's sessions with ones it cannot open
        if (!devices.isMain()) return
        val ratchet = service.get()
        val t = now()
        for (peer in directory.allPeers()) {
            // An init dials its mailbox's link: a held one is asked for only when that link is up
            val asked = if (ourDid == null) !mailboxes.holds(peer.ourDid) else mailboxes.takes(peer.ourDid, ourDid)
            if (!asked) continue
            val interval = if (t - peer.since < AppConstants.Ratchet.RESTORE_YOUNG_PAIR_MS) AppConstants.Ratchet.INIT_FAILED_MIN_INTERVAL_MS else AppConstants.Ratchet.RESTORE_OLD_PAIR_INTERVAL_MS
            // The root and each device its list names: a device accepts the `init` as the root's new generation
            for (target in listOf(peer.peerDid) + peerDevices.linkedOf(peer.peerDid)) {
                if (ratchet.needsSession(peer.ourDid, target, interval)) ratchet.requestReset(peer.ourDid, target, InitReason.RESTORED)
            }
        }
    }

    private companion object {
        const val TAG = "RatchetSessions"
    }
}
