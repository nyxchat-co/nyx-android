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
class RecordingStore : SyncStore {
    val convs = mutableMapOf<String, SyncItem.Conv>()
    val appliedConvs = mutableListOf<SyncItem.Conv>()
    val reads = mutableListOf<Pair<String, Long>>()
    val deletes = mutableListOf<Pair<String, List<String>>>()
    val settings = mutableListOf<SyncItem.Settings>()
    val sentStored = mutableListOf<Pair<String, String>>()
    val received = mutableListOf<Triple<String, String, String>>()
    val notes = mutableSetOf<String>()
    val mainLevels = mutableListOf<Pair<String, Long>>()

    override suspend fun isNote(conversationId: String) = conversationId in notes

    override suspend fun conversationState(conversationId: String) = convs[conversationId]
    override suspend fun applyConv(item: SyncItem.Conv) {
        appliedConvs += item
    }

    override suspend fun markRead(conversationId: String, until: Long, wireIds: List<String>?) {
        reads += conversationId to until
    }

    override suspend fun deleteLocal(conversationId: String, wireIds: List<String>) {
        deletes += conversationId to wireIds
    }

    override suspend fun wireIdsOf(conversationId: String, messageIds: List<String>) = messageIds.map { "wire-$it" }
    override suspend fun applySettings(item: SyncItem.Settings) {
        settings += item
    }

    var name: String? = null
    var level: String? = null

    override suspend fun displayName() = name

    override suspend fun setDisplayName(name: String) {
        this.name = name
    }

    override fun levelInForce() = level

    var levelsTold = 0

    override suspend fun takeMainLevel(level: String, rev: Long) {
        mainLevels += level to rev
    }

    override suspend fun tellLevel() {
        levelsTold++
    }

    override suspend fun storeSent(conversationId: String, inner: JSONObject): Boolean {
        sentStored += conversationId to inner.getString("id")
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
