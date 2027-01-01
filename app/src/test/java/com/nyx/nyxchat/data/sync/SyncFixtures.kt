package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.whistle.MailboxReach
import org.json.JSONObject

/** A signed device list as navia writes it, its signature left empty: [root] at [version] naming [devices]. */
fun deviceListBlob(root: String, devices: List<String>, version: Int = 1): ByteArray {
    val bytes = java.io.ByteArrayOutputStream()
    java.io.DataOutputStream(bytes).apply {
        writeBytes("NYXD")
        writeByte(1)
        writeInt(version)
        writeShort(root.length)
        writeBytes(root)
        writeByte(devices.size)
        for (did in devices) {
            writeShort(did.length)
            writeBytes(did)
            write(ByteArray(32))
        }
        write(ByteArray(64))
    }
    return bytes.toByteArray()
}

/** A wire that records what it was asked to send and answers [result]. */
class RecordingWire(var result: WireResult = WireResult.ACKED) : ControlWire {
    class Sent(val envelope: String, val from: String, val to: String, val dial: Boolean, val reach: MailboxReach? = null) {
        val items: List<SyncItem> get() = SyncWire.parse(JSONObject(envelope).get("body"))
    }

    val sent = mutableListOf<Sent>()

    /** The recipients whose link is down: a send to one is held. */
    val held = mutableSetOf<String>()

    override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
        sent += Sent(envelope, from, to, dial, MailboxReach.current())
        return if (to in held) WireResult.HELD else result
    }
}

/** A [SyncStore] that records what it was told and answers from [convs]. */
/** What [RecordingStore] adds to a picture it takes, as a new encoding changes the bytes. */
const val ANEW: Byte = 7

class RecordingStore : SyncStore {
    val convs = mutableMapOf<String, SyncItem.Conv>()
    val appliedConvs = mutableListOf<SyncItem.Conv>()
    val reads = mutableListOf<Pair<String, Long>>()
    val deletes = mutableListOf<Pair<String, List<String>>>()
    val settings = mutableListOf<SyncItem.Settings>()
    val sentStored = mutableListOf<Pair<String, String>>()
    val sentTimes = mutableListOf<Long?>()
    val received = mutableListOf<Triple<String, String, String>>()
    val notes = mutableSetOf<String>()

    /** The chats this device does not have: an item of one changes nothing. */
    val unknownChats = mutableSetOf<String>()

    /** The chats whose own DID is known, for the check of a message that is gone. */
    val ourDids = mutableMapOf<String, String>()
    val mainLevels = mutableListOf<Pair<String, Long>>()

    val whistles = mutableSetOf<String>()

    override suspend fun isWhistle(conversationId: String) = conversationId in whistles

    /** The chats our picture was switched off for, apart from the rest of their state. */
    val stoppedSharing = mutableListOf<String>()

    override suspend fun stopSharingAvatar(conversationId: String): Boolean {
        if (conversationId in unknownChats) return false
        stoppedSharing += conversationId
        return true
    }

    override suspend fun isNote(conversationId: String) = conversationId in notes

    override suspend fun conversationState(conversationId: String) = convs[conversationId]
    override suspend fun applyConv(item: SyncItem.Conv): Boolean {
        if (item.conv in unknownChats) return false
        appliedConvs += item
        return true
    }

    override suspend fun markRead(conversationId: String, until: Long, wireIds: List<String>?): Boolean {
        if (conversationId in unknownChats) return false
        reads += conversationId to until
        return true
    }

    override suspend fun deleteLocal(conversationId: String, wireIds: List<String>): Boolean {
        if (conversationId in unknownChats) return false
        deletes += conversationId to wireIds
        return true
    }

    override suspend fun ourDid(conversationId: String) = ourDids[conversationId]

    override suspend fun wireIdsOf(conversationId: String, messageIds: List<String>) = messageIds.map { "wire-$it" }
    override suspend fun applySettings(item: SyncItem.Settings) {
        settings += item
    }

    var name: String? = null
    var level: String? = null

    override suspend fun displayName() = name

    var nameRev: Long? = null

    override suspend fun nameRev() = nameRev

    override suspend fun setDisplayName(name: String, rev: Long?): Boolean {
        if (rev != null && rev < (nameRev ?: 0)) return false
        this.name = name
        if (rev != null) nameRev = rev
        return true
    }

    /** The pictures held here, that of the account under null. */
    val pictures = mutableMapOf<String?, ByteArray?>()
    var avatarRev = 0L

    /** A picture that cannot be made anew is refused. */
    var unreadablePictures = false

    /** What happens here while a picture is made anew. */
    var duringPicture: suspend () -> Unit = {}

    /** What happens here once it is stored, before it goes on. */
    var afterPicture: suspend () -> Unit = {}

    override suspend fun pictureOf(conversationId: String?) = if (conversationId in unknownChats) null else SyncItem.Picture(conversationId, if (conversationId == null) avatarRev else 0, pictures[conversationId])

    override suspend fun applyPicture(item: SyncItem.Picture, claim: suspend () -> Boolean, keptHere: () -> Unit, written: suspend (SyncItem.Picture) -> Unit): SyncItem.Picture? {
        if (item.conv in unknownChats || item.jpeg != null && unreadablePictures) return null
        val before = pictures[item.conv]
        duringPicture()
        if (!claim()) return null
        if (pictures[item.conv] !== before) {
            keptHere()
            return null
        }
        val jpeg = item.jpeg?.let { it + ANEW }
        pictures[item.conv] = jpeg
        afterPicture()
        return SyncItem.Picture(item.conv, item.rev, jpeg).also { written(it) }
    }

    override fun levelInForce() = level

    var levelsTold = 0

    override suspend fun takeMainLevel(level: String, rev: Long) {
        mainLevels += level to rev
    }

    override suspend fun tellLevel() {
        levelsTold++
    }

    override suspend fun storeSent(conversationId: String, inner: JSONObject, sentAt: Long?): Boolean {
        if (conversationId in unknownChats) return false
        sentStored += conversationId to inner.getString("id")
        sentTimes += sentAt
        return true
    }

    /** The ids [deliverReceived] answers as having reached their chat late. */
    val late = mutableSetOf<String>()
    val toldOfLate = mutableListOf<Set<String>>()

    override suspend fun deliverReceived(conversationId: String, from: String, receivedAt: Long, inner: JSONObject): String? {
        received += Triple(conversationId, from, inner.getString("id"))
        return conversationId.takeIf { inner.getString("id") in late }
    }

    override suspend fun tellOfLate(conversations: Set<String>) {
        toldOfLate += conversations
    }
}
