package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.transfer.WipeNotice
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** What the main device knows about its account when a link code is read. */
interface LinkEnvironment {

    /** The privacy level of the account. */
    suspend fun level(): PrivacyLevel

    /** Whether the account may have linked devices: it has a subscription, or none is enforced. */
    suspend fun subscribed(): Boolean

    /** The name of this device, which the other end shows. */
    fun deviceName(): String

    /** The platform of this device, as a link code names it. */
    fun platform(): String

    /** Where this device keeps a file only until it is used, as the snapshot that is assembled before it goes out. */
    fun cacheDirectory(): File
}

/** The wire work of a link pair: its DIDs, its session and its frames. */
interface LinkTransport {

    /** A new DID of ours, advertised as a link DID (`wake: []`), or null when it could not be made or advertised. At Maximum it is a mailbox of its own, bound to no chat. */
    suspend fun mintLinkDid(): String?

    /** The pre-key bundle of [ourDid], its ML-KEM key parked with the mediator for a device that scanned the code to start a session from. Null when it could not be made. */
    suspend fun mintLinkBundle(ourDid: String): PeerBundle?

    /**
     * A new DID of ours for the chat [conversation], advertised as a chat DID, or null when it could not be made or advertised.
     * At Maximum it is a mailbox of that chat, which advertises nothing and has no push.
     */
    suspend fun mintDeviceDid(conversation: String): String?

    /** Closes a DID made by [mintDeviceDid] that no list names any more; only a mailbox has anything to close. */
    suspend fun discardDeviceDid(did: String) = Unit

    /**
     * Has the device DIDs [dids], which are kept by now, advertised as their chats ask, and returns at once. [mintDeviceDid] cannot:
     * which chat and contact a DID is for is known once it is kept, and until this the mediator refuses every call signal to it.
     */
    fun deviceDidsKept(dids: List<String>)

    /** A pre-key bundle of [ourDid] for one peer to start a session from, or null. Each call is a bundle of its own. */
    suspend fun mintBundle(ourDid: String): PeerBundle?

    /** Starts the session from [ourDid] to [peerDid] out of [keys] and the ML-KEM key the mediator holds for [peerDid]. False when the key is gone, does not match or the session did not start. */
    suspend fun startSession(ourDid: String, peerDid: String, keys: InviteKeys): Boolean

    /** Sends the frame [type] with [body] over a link pair. */
    suspend fun send(type: String, body: JSONObject, ourDid: String, peerDid: String): WireResult

    /** Takes a link DID out of service: no more frames from or to it. */
    suspend fun retire(ourDid: String, peerDid: String)
}

/** The key of the snapshot archive. The archive crosses a ratchet session already, so the key only has to be the one both ends can make. */
object LinkKeys {

    fun snapshotKey(nonce: String): ByteArray = MessageDigest.getInstance("SHA-256").digest("nyx-link-snapshot/v1\u0000$nonce".toByteArray(Charsets.UTF_8))

    /** Tells the link of [nonce] again without giving away the nonce, or with it the key of the snapshot. */
    fun markOf(nonce: String): String = MessageDigest.getInstance("SHA-256").digest("nyx-link-mark/v1\u0000$nonce".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** A list as the core signed it: the blob that travels and its `dl` tag. */
class SignedList(val blob: ByteArray, val tag: String) {
    override fun toString() = "SignedList([REDACTED])"
}

/** The signature of the device lists of our roots, which only the main device holds the keys for. */
interface ListSigner {

    /** The list of [root] at [version] naming [devices] (DID and identity key), signed with the root's key. */
    suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>): SignedList

    /** The `dl` tag of [blob]. */
    suspend fun tag(blob: ByteArray): String
}

/** Takes this install out of its account after `unlink` or `account-delete`: closes its own accounts and wipes. */
fun interface DeviceLeaver {

    /** [notice] is what Welcome says after the restart, null for nothing. */
    suspend fun leave(notice: WipeNotice?)
}

/** Takes the `link`, `link-accept` and `link-refused` frames of a link pair (protocol 7.6), which arrive beside the `sync` frames on the same pair. */
interface LinkFrameHandler {

    suspend fun take(type: String, from: String, to: String, body: JSONObject?)

    companion object {
        val None: LinkFrameHandler = object : LinkFrameHandler {
            override suspend fun take(type: String, from: String, to: String, body: JSONObject?) = Unit
        }
    }
}

/**
 * Whether this linked device still has to get the message history of its main device. Only a join that completes ([JoinMarker.finish])
 * makes it owed, and a sign-out and a wipe forget all of it. A device that 1.0 linked never owes it: that app left no trace of a history it
 * fetched, nor of our own messages in a chat that was cleared, which would come back. It gets the history by being linked again.
 */
interface HistoryArrival {
    val owed: Boolean

    /** The ask for it that has no answer yet, which may come after a restart; null when none is out. */
    var ask: HistoryAsk?

    fun markArrived()
}

/** Whether this linked device still waits for the message history of its main device. The unread counts it got with the chats count messages it does not hold until then. */
fun interface HistoryDebt {
    suspend fun isOwed(): Boolean

    companion object {
        val None = HistoryDebt { false }
    }
}

/** An ask of this device for the history: the id its answer carries, and when it went, by our clock. */
data class HistoryAsk(val id: String, val atMs: Long)

/** Tells that this device is on another network now. */
fun interface NetworkChanges {
    fun observe(): Flow<Unit>
}
