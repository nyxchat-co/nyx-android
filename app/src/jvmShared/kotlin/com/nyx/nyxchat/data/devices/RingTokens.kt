package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RingToken
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import uniffi.navia_core.DidCommException
import javax.inject.Inject
import javax.inject.Singleton

/** Where the ring tokens a linked device was given are kept, and where a main device's are derived. */
interface RingTokenStore {
    suspend fun get(callee: String): ByteArray?

    suspend fun put(callee: String, token: ByteArray)
}

/** The ring tokens kept in the encrypted Navia store, one per callee device DID under its [NaviaManager.storageKey]. */
@Singleton
class NaviaRingTokenStore @Inject constructor(private val navia: NaviaManager) : RingTokenStore {

    override suspend fun get(callee: String): ByteArray? = Base64Url.decode(navia.getIfOpen(CATEGORY, NaviaManager.storageKey(callee)), RingToken.BYTES)

    override suspend fun put(callee: String, token: ByteArray) {
        val key = NaviaManager.storageKey(callee)
        try {
            navia.removeIfOpen(CATEGORY, key)
        } catch (e: NaviaClosedException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nothing stored under that DID yet
        }
        navia.insertIfOpen(CATEGORY, key, Base64Url.encode(token))
    }

    private companion object {
        const val CATEGORY = "call_ring_tokens"
    }
}

/**
 * The call ring tokens of a multi-device account (protocol 10.1 and 7.7). A ring token is `call_token(own root, callee device DID)`,
 * so only the main device, which holds the root key, derives one. It hands the token of every device of every contact to the linked
 * devices as a `ring` item; a linked device keeps what it is given and rings with that.
 */
@Singleton
class RingTokens internal constructor(
    private val store: RingTokenStore,
    private val directory: DeviceDirectory,
    private val derive: suspend (ourRoot: String, callee: String) -> ByteArray,
    private val queue: suspend (ourRoot: String, SyncItem) -> Unit,
    private val queueFor: suspend (ownDeviceId: String, items: List<SyncItem>) -> Unit,
) {

    @Inject
    constructor(store: NaviaRingTokenStore, directory: DeviceDirectory, navia: NaviaManager, outbox: dagger.Lazy<SyncOutbox>) : this(
        store,
        directory,
        { root, callee -> navia.callTokenIfOpen(root, callee) },
        { root, item -> outbox.get().queueQuietAbout(root, item) },
        { id, items -> outbox.get().queueQuietFor(id, items) },
    )

    /** The token a linked device holds for [callee], or null when the main device has not given one. */
    suspend fun given(callee: String): ByteArray? = try {
        store.get(callee)
    } catch (e: NaviaClosedException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** A `ring` item of the main device: the token is kept for [RingToken.callee]. */
    suspend fun take(token: RingToken) = store.put(token.callee, token.token)

    /**
     * The main device hands the tokens that ring [callees] from our root [ourRoot] to every linked device that may be told of that root
     * ([mayBeTold]). The items are queued and leave behind a user frame or at a connect, never at once: this runs inside a receive, and a
     * frame on a link pair timed right after a chat frame would link the two.
     */
    suspend fun give(ourRoot: String, callees: List<String>) {
        if (!directory.isMain()) return
        for (item in itemsFor(ourRoot, callees)) queue(ourRoot, item)
    }

    /**
     * The main device queues the tokens that ring [callees] from our root [ourRoot] for the one linked device [ownDeviceId]. Nothing is
     * sent here: they leave with what the caller flushes, or behind a user frame or at a connect. Fails when they cannot be queued.
     * False when storage failed under one of them, which is left out and can be asked for again; one the keys can never make is not.
     */
    suspend fun giveTo(ownDeviceId: String, ourRoot: String, callees: List<String>): Boolean {
        if (!directory.isMain()) return true
        var stored = true
        val items = itemsFor(ourRoot, callees) { stored = false }
        if (items.isNotEmpty()) queueFor(ownDeviceId, items)
        return stored
    }

    private suspend fun itemsFor(ourRoot: String, callees: List<String>, onStorageFailure: () -> Unit = {}): List<SyncItem> = callees.mapNotNull { callee ->
        try {
            LinkItems.ring(RingToken(callee, derive(ourRoot, callee)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A ring token was not derived (${e.javaClass.simpleName})")
            if (e is DidCommException.DatabaseException) onStorageFailure()
            null
        }
    }

    private companion object {
        const val TAG = "RING_TOKENS"
    }
}
