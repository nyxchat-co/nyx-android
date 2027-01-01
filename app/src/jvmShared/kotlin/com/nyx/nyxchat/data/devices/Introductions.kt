package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.dao.RatchetDao
import com.nyx.nyxchat.data.ratchet.RoomRatchetPeerDirectory
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.devices.LateAnnouncements
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether a contact can know this linked device yet (protocol 7.6, 7.7). Below Maximum the main device sends a contact the list that
 * names it only behind a frame of its own, behind a live message of that contact, or when this device asks for the chat (`announce`).
 * An `init` or a call sent before that is dropped, and has woken the contact for nothing, so none goes until the pair has been heard
 * from or the chat was announced. On the main device, at Maximum and between our own devices nothing waits.
 *
 * What was announced and what waits for it is held in memory only; the lock clears it. A message that waits is in the database, and
 * every connect brings its pair back here ([resume]).
 */
@Singleton
class Introductions internal constructor(
    private val isMain: suspend () -> Boolean,
    private val rootOf: suspend (String) -> String,
    private val speakingAs: suspend (String) -> String?,
    private val heard: suspend (ourDid: String, peerDid: String) -> Boolean,
    private val chatOf: suspend (ourDid: String, peerRoot: String) -> String?,
    private val requests: dagger.Lazy<RootRequests>,
    private val atMaximum: () -> Boolean,
    /** Has what waits in a chat read again: its pairs are known now. */
    private val changed: suspend (conversationId: String) -> Unit,
    private val scope: CoroutineScope,
    /** Whether the session is open. */
    private val open: () -> Boolean = { true },
    /** Whether the DID [ourDid] we speak from is on a mailbox: an ask for its chat goes out on the main connection, which would tie the two. */
    private val offMain: suspend (ourDid: String) -> Boolean = { false },
) : AppLockCleanup,
    LateAnnouncements {

    @Inject
    constructor(
        directory: DeviceDirectory,
        sessions: dagger.Lazy<RatchetDao>,
        peers: dagger.Lazy<RoomRatchetPeerDirectory>,
        messages: dagger.Lazy<MessageDao>,
        requests: dagger.Lazy<RootRequests>,
        mode: MaxAnonymityMode,
        mainLevel: MainDeviceLevel,
        @ApplicationScope scope: CoroutineScope,
        usable: SessionUsableCheck,
        mailboxes: dagger.Lazy<MailboxDids>,
    ) : this(
        directory::isMain,
        directory::rootOf,
        directory::speakingDid,
        { ourDid, peerDid -> sessions.get().heardFrom(ourDid, peerDid) },
        { ourDid, peerRoot -> peers.get().conversationOf(ourDid, peerRoot) },
        requests,
        { (mode.isLevelChosen && mode.isOn()) || mainLevel.level == PrivacyLevel.MAXIMUM },
        { conversationId -> messages.get().touchSending(conversationId) },
        scope,
        { usable.usableOrFalse() },
        { ourDid -> mailboxes.get().isMailboxOrUnknown(ourDid) },
    )

    private val guard = Any()

    /** Moved by a lock: an answer to an ask made before it records and runs nothing. Guarded by [guard], as everything below is. */
    private var generation = 0

    /** By chat the main device has answered for, the roots of the contacts it could not tell yet. */
    private val announced = HashMap<String, Set<String>>()

    /** By chat, what runs for each pair once its contact can know this device. */
    private val waiting = HashMap<String, LinkedHashMap<Pair<String, String>, suspend () -> Unit>>()

    /** The chats an [introduce] is asking for. */
    private val asking = HashSet<String>()

    /** The pause before a chat is asked for again by itself, and the wait for it. */
    private val pauses = HashMap<String, Long>()
    private val retries = HashMap<String, Job>()

    /** The DID this device speaks as for [ourRoot], or null where it has none. */
    suspend fun wireOf(ourRoot: String): String? = speakingAs(ourRoot)

    /** Whether [peerDid] can know our [ourDeviceDid]: a frame to it, and a call, would be taken. */
    suspend fun known(ourDeviceDid: String, peerDid: String): Boolean {
        if (atMaximum() || isMain()) return true
        val peerRoot = rootOf(peerDid)
        // A contact that knows us has told its other devices
        if (peerRoot == rootOf(ourDeviceDid) || heard(ourDeviceDid, peerDid) || (peerRoot != peerDid && heard(ourDeviceDid, peerRoot))) return true
        // A pair of no chat has nothing to ask for
        val chat = chatOf(ourDeviceDid, peerRoot) ?: return true
        val owed = synchronized(guard) { announced[chat] } ?: return false
        return peerRoot !in owed
    }

    /** [known] for a contact of ours under our [ourRoot], as a stored message names us. */
    suspend fun knownFrom(ourRoot: String, peerDid: String): Boolean = known(wireOf(ourRoot) ?: ourRoot, peerDid)

    /**
     * Asks the main device to announce the chat [conversationId], and waits up to [waitMs]. True once all its contacts can know this
     * device; an answer that comes later counts all the same, and runs what waits for it.
     */
    suspend fun ensure(conversationId: String, waitMs: Long = RootRequests.TIMEOUT_MS): Boolean {
        try {
            if (atMaximum() || isMain()) return true.also { release(conversationId, emptySet()) }
            val asked = synchronized(guard) {
                if (announced[conversationId]?.isEmpty() == true) return true
                generation
            }
            val reply = requests.get().askOnce(LinkItems.OP_ANNOUNCE, JSONObject().put("conv", conversationId), waitMs) { late ->
                later { take(conversationId, late, asked) }
            }
            return take(conversationId, reply, asked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isLockRefusal()) Logger.w(TAG, "A chat was not announced: ${e.javaClass.simpleName}")
            return false
        }
    }

    override fun announcedLate(conversationId: String, result: JSONObject) {
        val asked = synchronized(guard) { generation }
        later { if (open() && !isMain()) take(conversationId, RootRequests.Reply.Done(result), asked) }
    }

    /**
     * [ensure] for a chat we speak in from [ourDeviceDid]. Below Maximum a chat that is still on a mailbox asks nothing and is
     * false: nobody there is to be waited for.
     */
    suspend fun ensureFrom(ourDeviceDid: String, conversationId: String, waitMs: Long): Boolean = (atMaximum() || isMain() || !offMain(ourDeviceDid)) && ensure(conversationId, waitMs)

    /**
     * Runs [then] once [peerDid] can know our [ourDeviceDid], and asks for its chat, one ask for all its pairs. From a chat on a
     * mailbox nothing is asked and [then] does not run: what waits is brought back at a later connect ([resume]).
     */
    fun introduce(ourDeviceDid: String, peerDid: String, then: suspend () -> Unit) = later {
        val peerRoot = rootOf(peerDid)
        val chat = chatOf(ourDeviceDid, peerRoot) ?: return@later then()
        if (offMain(ourDeviceDid)) return@later
        val ask = synchronized(guard) {
            if (announced[chat]?.contains(peerRoot) == false) {
                null
            } else {
                waiting.getOrPut(chat) { LinkedHashMap() }[ourDeviceDid to peerDid] = then
                asking.add(chat)
            }
        }
        if (ask == null) return@later then()
        if (!ask) return@later
        try {
            ensure(chat)
        } finally {
            synchronized(guard) { asking.remove(chat) }
        }
    }

    /**
     * For a pair that holds an unsent message and has no session, at a connect: [then] now where its contact can know this device,
     * else after the chat is announced. A pair of no chat, as of a member who left, is not resumed, and the main device resumes
     * nothing.
     */
    suspend fun resume(ourDeviceDid: String, peerDid: String, then: suspend () -> Unit) {
        if (isMain()) return
        val peerRoot = rootOf(peerDid)
        if (peerRoot != rootOf(ourDeviceDid) && chatOf(ourDeviceDid, peerRoot) == null) return
        if (known(ourDeviceDid, peerDid)) then() else introduce(ourDeviceDid, peerDid, then)
    }

    override suspend fun onLocked() = synchronized(guard) {
        generation++
        announced.clear()
        waiting.clear()
        asking.clear()
        pauses.clear()
        retries.values.forEach { it.cancel() }
        retries.clear()
    }

    /** What the answer [reply] to an ask of generation [asked] says of the chat; true when all its contacts can know this device. */
    private suspend fun take(conversationId: String, reply: RootRequests.Reply, asked: Int): Boolean = when (reply) {
        is RootRequests.Reply.Done -> told(conversationId, owedRoots(reply.result), asked)
        is RootRequests.Reply.Failed -> when (reply.error) {
            // A main device on 1.0 or 1.0.2 has announced at linking, by its own rule
            RootRequests.ERROR_UNSUPPORTED -> told(conversationId, emptySet(), asked)
            // The next connect asks again, by which time the level of the main device may be here
            RootRequests.ERROR_MAIN_ONLY -> false
            // An ask that lay long is answered: the main device is there now, and what waits is asked for at once. A young one refused
            // so says that the clocks differ, and the next goes by the time the answer told
            RootRequests.ERROR_STALE -> false.also {
                if (!reply.old) {
                    again(conversationId, asked)
                } else if (synchronized(guard) { generation == asked && conversationId in waiting }) {
                    later { ensure(conversationId) }
                }
            }
            else -> false.also { again(conversationId, asked) }
        }
        // The main device can have taken the ask and gone before its answer: asked again, which sends anew once the ask is old
        RootRequests.Reply.TimedOut -> false.also { again(conversationId, asked) }
        RootRequests.Reply.NoMainDevice -> false
    }

    /** A contact is owed only where its own DID is named: a device of theirs learns the list from it. */
    private suspend fun owedRoots(result: JSONObject): Set<String> {
        val owed = result.optJSONArray(RootRequests.FIELD_OWED) ?: return emptySet()
        return (0 until owed.length()).map { owed.getString(it) }.filter { rootOf(it) == it }.toSet()
    }

    private suspend fun told(conversationId: String, owed: Set<String>, asked: Int): Boolean {
        synchronized(guard) {
            if (generation != asked) return false
            announced[conversationId] = owed
            if (owed.isEmpty()) pauses.remove(conversationId)
        }
        release(conversationId, owed)
        changed(conversationId)
        if (owed.isNotEmpty()) again(conversationId, asked)
        return owed.isEmpty()
    }

    /** Runs what waits in the chat for a contact not among [owed]. */
    private suspend fun release(conversationId: String, owed: Set<String>) {
        val pairs = synchronized(guard) { waiting[conversationId]?.keys?.toList() } ?: return
        val ready = pairs.filter { rootOf(it.second) !in owed }
        val run = synchronized(guard) {
            val of = waiting[conversationId] ?: return
            ready.mapNotNull { of.remove(it) }.also { if (of.isEmpty()) waiting.remove(conversationId) }
        }
        run.forEach { later(it) }
    }

    /** Asks for the chat again after a pause that grows, while something waits in it. */
    private fun again(conversationId: String, asked: Int) = synchronized(guard) {
        if (generation != asked || conversationId !in waiting || conversationId in retries) return
        val pause = pauses[conversationId] ?: FIRST_PAUSE_MS
        pauses[conversationId] = minOf(pause * 2, LAST_PAUSE_MS)
        retries[conversationId] = later {
            delay(pause)
            synchronized(guard) { retries.remove(conversationId) }
            if (synchronized(guard) { conversationId in waiting }) ensure(conversationId)
        }
    }

    /** In the application scope; after a lock it ends quietly. */
    private fun later(block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isLockRefusal()) Logger.w(TAG, "A contact was not asked for a session: ${e.javaClass.simpleName}")
        }
    }

    internal companion object {
        private const val TAG = "DEVICE_LINK"
        const val FIRST_PAUSE_MS = 30_000L
        const val LAST_PAUSE_MS = 15 * 60_000L
    }
}
