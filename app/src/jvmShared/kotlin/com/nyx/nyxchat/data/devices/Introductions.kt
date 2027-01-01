package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.RatchetDao
import com.nyx.nyxchat.data.ratchet.RoomRatchetPeerDirectory
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
 * What was announced and what waits for it is held in memory only; the lock clears it.
 */
@Singleton
class Introductions internal constructor(
    private val isMain: suspend () -> Boolean,
    private val rootOf: suspend (String) -> String,
    private val heard: suspend (ourDid: String, peerDid: String) -> Boolean,
    private val chatOf: suspend (ourDid: String, peerRoot: String) -> String?,
    private val requests: dagger.Lazy<RootRequests>,
    private val atMaximum: () -> Boolean,
    private val scope: CoroutineScope,
) : AppLockCleanup {

    @Inject
    constructor(
        directory: DeviceDirectory,
        sessions: dagger.Lazy<RatchetDao>,
        peers: dagger.Lazy<RoomRatchetPeerDirectory>,
        requests: dagger.Lazy<RootRequests>,
        mode: MaxAnonymityMode,
        mainLevel: MainDeviceLevel,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        directory::isMain,
        directory::rootOf,
        { ourDid, peerDid -> sessions.get().heardCount(ourDid, peerDid) > 0 },
        { ourDid, peerRoot -> peers.get().conversationOf(ourDid, peerRoot) },
        requests,
        { (mode.isLevelChosen && mode.isOn()) || mainLevel.level == PrivacyLevel.MAXIMUM },
        scope,
    )

    private val guard = Any()

    /** The chats the main device has announced. Guarded by [guard], as [waiting] and [asking] are. */
    private val announced = HashSet<String>()

    /** By chat, what runs for each pair once its contact can know this device. */
    private val waiting = HashMap<String, LinkedHashMap<Pair<String, String>, suspend () -> Unit>>()

    /** The chats an [introduce] is asking for. */
    private val asking = HashSet<String>()

    /** Whether [peerDid] can know our [ourDeviceDid]: a frame to it, and a call, would be taken. */
    suspend fun known(ourDeviceDid: String, peerDid: String): Boolean {
        if (atMaximum() || isMain()) return true
        val peerRoot = rootOf(peerDid)
        if (peerRoot == rootOf(ourDeviceDid) || heard(ourDeviceDid, peerDid)) return true
        // A pair of no chat has nothing to ask for
        val chat = chatOf(ourDeviceDid, peerRoot) ?: return true
        return synchronized(guard) { chat in announced }
    }

    /**
     * Asks the main device to announce the chat [conversationId], and waits up to [waitMs]. True once its contacts can know this
     * device; an answer that comes later counts all the same, and runs what waits for it.
     */
    suspend fun ensure(conversationId: String, waitMs: Long = RootRequests.TIMEOUT_MS): Boolean {
        try {
            if (atMaximum() || isMain()) return true.also { release(conversationId) }
            if (synchronized(guard) { conversationId in announced }) return true
            val reply = requests.get().askOnce(LinkItems.OP_ANNOUNCE, JSONObject().put("conv", conversationId), waitMs) { take(conversationId, it) }
            return take(conversationId, reply)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isLockRefusal()) Logger.w(TAG, "A chat was not announced: ${e.javaClass.simpleName}")
            return false
        }
    }

    /** Runs [then] once [peerDid] can know our [ourDeviceDid], and asks for its chat, one ask for all its pairs. */
    fun introduce(ourDeviceDid: String, peerDid: String, then: suspend () -> Unit) = later {
        val chat = chatOf(ourDeviceDid, rootOf(peerDid)) ?: return@later then()
        val ask = synchronized(guard) {
            if (chat in announced) {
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

    override suspend fun onLocked() = synchronized(guard) {
        announced.clear()
        waiting.clear()
        asking.clear()
    }

    private fun take(conversationId: String, reply: RootRequests.Reply): Boolean {
        val known = when (reply) {
            is RootRequests.Reply.Done -> true
            // A main device on 1.0 or 1.0.2 has announced at linking, by its own rule
            is RootRequests.Reply.Failed -> reply.error == RootRequests.ERROR_UNSUPPORTED
            else -> false
        }
        if (known) {
            synchronized(guard) { announced.add(conversationId) }
            release(conversationId)
        }
        return known
    }

    private fun release(conversationId: String) {
        val pairs = synchronized(guard) { waiting.remove(conversationId) }?.values ?: return
        pairs.forEach { later(it) }
    }

    /** In the application scope; after a lock it ends quietly. */
    private fun later(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!e.isLockRefusal()) Logger.w(TAG, "A contact was not asked for a session: ${e.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}
