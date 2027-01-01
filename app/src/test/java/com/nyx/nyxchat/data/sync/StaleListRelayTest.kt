package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class StaleListRelayTest {

    private companion object {
        const val OUR = "did:peer:our-root"
        const val PEER = "did:peer:peer-root"
        const val TAG = "tag-ours"
        const val DEVICE = "did:peer:device-of-ours"
        const val ID = "5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11"
        const val NOW = 1_800_000_000_000L
    }

    private lateinit var database: TestAppDatabase
    private lateinit var relay: StaleListRelay
    private lateinit var newRelay: () -> StaleListRelay
    private lateinit var outbox: SyncOutbox
    private val wire = RecordingWire()

    /** Whether a released list leaves: one that does is gone from the outbox when the release returns. */
    private var leaves = true
    private val control: ControlOutboxRepository = mock {
        onBlocking { releaseDevices(any(), any()) } doSuspendableAnswer {
            if (leaves) database.messageControlOutboxDao().removeAll(ControlOutboxKind.DEVICES.name, it.getArgument(1))
        }
    }
    private var maximum = false
    private var hidden = false

    /** Every chat has its mailboxes for every device, so what was queued for a device can be seen leaving. */
    private val routes = object : SyncRoutes by SyncRoutes.LinkPair {
        override fun perConversation() = maximum
    }
    private val blob = deviceListBlob(OUR, listOf(DEVICE), version = 2)
    private val conversation = Conversation(
        "c1", null,
        listOf(Participant(OUR, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "them", null, ParticipantRole.MEMBER, 0L, false)),
        null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null,
    )

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(ConversationMapper.toEntity(conversation))
        database.deviceDao().putList(DeviceListEntity(OUR, own = true, version = 2, tag = TAG, blob = blob))
        val sender: ControlFrameSender = mock()
        val directory = DeviceDirectory(database.deviceDao())
        outbox = SyncOutbox(database.deviceDao(), directory, RecordingStore(), wire) { 1L }
        newRelay = { StaleListRelay(directory, database.deviceDao(), outbox, sender, database.messageControlOutboxDao(), StorageClock { NOW }, routes) { control } }
        relay = newRelay()
        whenever(sender.resolve(PEER)).thenAnswer { ControlFrameSender.Resolved(conversation.copy(isHidden = hidden), OUR) }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun empty(device: String) = database.deviceDao().syncItemsOf(device).forEach { database.deviceDao().removeSyncItem(it.id) }

    /** This device is the main one: the other device of the account is linked, and our list names its DID. */
    private suspend fun asMain() {
        linkDevice("d1")
        fileDid("d1", DEVICE)
    }

    private suspend fun linkDevice(id: String) = database.deviceDao().putOwnDevice(OwnDeviceEntity(id, "Phone", "android", main = false, linkOurDid = "did:peer:$id-ours", linkPeerDid = "did:peer:$id-theirs"))

    private suspend fun fileDid(device: String, did: String) = database.deviceDao().putDevice(DeviceEntity(did, OUR, ByteArray(32), ownerDeviceId = device))

    private suspend fun queuedFor(device: String) = database.deviceDao().syncItemsOf(device).map { JSONObject(it.item).getString("t") }

    private suspend fun hide() = database.conversationDao().setHidden(listOf("c1"), true)

    private suspend fun asLinked() = database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))

    private fun message(dl: String?, channel: String = "ratchet", type: String = DidCommTypes.CHAT_MESSAGE) = JSONObject()
        .put("id", ID).put("type", type).put("from", PEER).put("to", org.json.JSONArray().put(OUR)).put("body", "hello")
        .put("channel", channel).apply { if (dl != null) put("dl", dl) }.toString()

    private suspend fun check(message: String, newCall: Boolean = true, tookAway: Boolean = false) = relay.handleMessage(message, newCall, tookAway)

    private suspend fun owedLists() = database.messageControlOutboxDao().getAll().filter { it.kind == ControlOutboxKind.DEVICES.name }

    @Test
    fun `the main device relays a message whose list tag is stale to its linked devices and owes the sender the list`() = runTest {
        asMain()

        check(message("stale-tag"))
        outbox.flush()

        val item = wire.sent.single().items.single() as SyncItem.Recv
        assertEquals("c1", item.conv)
        assertEquals(PEER, item.from)
        assertEquals("hello", JSONObject(item.inner).getString("body"))
        val owed = owedLists().single()
        assertEquals(PEER, owed.recipientDid)
        assertArrayEquals(blob, DeviceFrames.parseDevices(JSONObject(owed.payload!!))!!.list)
    }

    @Test
    fun `a structured body is relayed as text`() = runTest {
        asMain()

        check(JSONObject(message("stale-tag", type = ReactionCodec.TYPE_REACTION)).put("body", JSONObject().put("id", "w1")).toString())
        outbox.flush()

        val inner = JSONObject((wire.sent.single().items.single() as SyncItem.Recv).inner)
        assertEquals("""{"id":"w1"}""", inner.get("body"))
    }

    @Test
    fun `a message with no list tag is relayed too`() = runTest {
        asMain()

        check(message(null))
        outbox.flush()

        assertEquals(listOf("recv"), wire.sent.single().items.map { it.t })
    }

    @Test
    fun `a message that carries the current tag is neither relayed nor answered`() = runTest {
        asMain()

        check(message(TAG))

        assertTrue(wire.sent.isEmpty())
        assertTrue(owedLists().isEmpty())
    }

    @Test
    fun `a linked device relays nothing`() = runTest {
        asLinked()

        check(message("stale-tag"))

        assertTrue(wire.sent.isEmpty())
        assertTrue(owedLists().isEmpty())
    }

    @Test
    fun `with no linked device left nothing is relayed, and a stale sender is still sent the list`() = runTest {
        leaves = false

        check(received(0))
        outbox.flush()

        assertTrue(wire.sent.isEmpty())
        assertEquals(PEER, owedLists().single().recipientDid)
        verify(control).releaseDevices("c1", PEER)
    }

    @Test
    fun `a bare frame or a type that is no message is left alone`() = runTest {
        asMain()

        check(message("stale-tag", channel = "bare"))
        check(message("stale-tag", type = DeviceFrames.TYPE_SPARE))

        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `a reaction, a pin, an edit, a delete and a timer from a stale sender are relayed as a message is`() = runTest {
        asMain()

        for (type in RoomSyncStore.RELAYED_TYPES) check(message("stale-tag", type = type))
        outbox.flush()

        assertEquals(RoomSyncStore.RELAYED_TYPES.size, wire.sent.single().items.size)
    }

    @Test
    fun `the name and picture of a person or a group are relayed to a device the sender does not know, and to no other`() = runTest {
        asMain()
        linkDevice("d2")

        for (type in listOf(DidCommTypes.PROFILE, DidCommTypes.GROUP_INFO)) check(message(TAG, type = type))

        assertEquals(listOf("recv", "recv"), queuedFor("d2"))
        assertEquals(emptyList<String>(), queuedFor("d1"))
    }

    @Test
    fun `a call start from a stale sender sends the list at once, except at Maximum`() = runTest {
        // With no linked device left, as after the only one was removed
        for ((case, level, dl, released) in listOf(Start("stale", false, "stale-tag", 1), Start("stale at Maximum", true, "stale-tag", 0), Start("current", false, TAG, 0))) {
            maximum = level
            clearInvocations(control)

            check(message(dl, type = DidCommTypes.GCALL_START))
            outbox.flush()

            verify(control, times(released)).releaseDevices("c1", PEER)
            assertTrue(case, wire.sent.isEmpty())
            // A released list is gone; the others are still owed, and a current sender is owed none
            assertEquals(case, dl != TAG && released == 0, owedLists().isNotEmpty())
            database.messageControlOutboxDao().removeAll(ControlOutboxKind.DEVICES.name, PEER)
        }
    }

    private data class Start(val case: String, val maximum: Boolean, val dl: String, val released: Int)

    /** [message] as the mediator took it [agoMs] before our clock's now; null for one with no time. */
    private fun received(agoMs: Long?, dl: String = "stale-tag") = JSONObject(message(dl)).apply { if (agoMs != null) put("received_at", NOW - agoMs) }.toString()

    @Test
    fun `a live message from a stale sender releases the list, and an old one, one with no time or any at Maximum does not`() = runTest {
        asMain()
        // Case, how long ago the mediator took it, at Maximum, whether the list leaves
        for ((case, agoMs, level, released) in listOf(
            Live("now", 0, false, 1),
            Live("ten seconds old", 10_000, false, 1),
            Live("ten seconds ahead of our clock", -10_000, false, 1),
            Live("older", 10_001, false, 0),
            Live("further ahead", -10_001, false, 0),
            Live("no time", null, false, 0),
            Live("at Maximum", 0, true, 0),
        )) {
            relay = newRelay()
            maximum = level
            clearInvocations(control)

            check(received(agoMs))

            verify(control, times(released)).releaseDevices("c1", PEER)
            assertEquals(case, released == 0, owedLists().isNotEmpty())
            database.messageControlOutboxDao().removeAll(ControlOutboxKind.DEVICES.name, PEER)
        }
    }

    private data class Live(val case: String, val agoMs: Long?, val maximum: Boolean, val released: Int)

    @Test
    fun `live messages release the list once for each recipient and list, and one with the current tag never`() = runTest {
        asMain()
        check(received(0, TAG))
        verify(control, times(0)).releaseDevices("c1", PEER)

        check(received(0))
        check(received(0))
        verify(control, times(1)).releaseDevices("c1", PEER)

        database.deviceDao().putList(DeviceListEntity(OUR, own = true, version = 3, tag = "tag-next", blob = blob))
        check(received(0))
        verify(control, times(2)).releaseDevices("c1", PEER)

        // Who was served is not kept over a lock
        relay.onLocked()
        check(received(0))
        verify(control, times(3)).releaseDevices("c1", PEER)
    }

    @Test
    fun `a list that could not leave does not use up the release of its recipient`() = runTest {
        asMain()
        leaves = false
        check(received(0))
        leaves = true

        check(message("stale-tag", type = DidCommTypes.GCALL_START))
        check(received(0))

        verify(control, times(2)).releaseDevices("c1", PEER)
    }

    @Test
    fun `a call start from a stale sender is relayed to the linked devices, which it did not reach`() = runTest {
        asMain()

        check(JSONObject(message("stale-tag", type = DidCommTypes.GCALL_START)).put("body", JSONObject().put("call", "c-1")).toString())
        outbox.flush()

        val inner = JSONObject((wire.sent.single().items.single() as SyncItem.Recv).inner)
        assertEquals(DidCommTypes.GCALL_START to """{"call":"c-1"}""", inner.getString("type") to inner.getString("body"))
    }

    @Test
    fun `a call start releases the list only for a call that is new here, and once for each recipient and list`() = runTest {
        suspend fun start(newCall: Boolean) = check(message("stale-tag", type = DidCommTypes.GCALL_START), newCall)

        start(newCall = false)
        verify(control, times(0)).releaseDevices("c1", PEER)
        start(newCall = true)
        start(newCall = true)
        verify(control, times(1)).releaseDevices("c1", PEER)

        database.deviceDao().putList(DeviceListEntity(OUR, own = true, version = 3, tag = "tag-next", blob = blob))
        start(newCall = true)
        verify(control, times(2)).releaseDevices("c1", PEER)
    }

    @Test
    fun `a devices row already queued is released as it is, never replaced by one without its bundles`() = runTest {
        val queued = MessageControlOutboxEntity(ControlOutboxKind.DEVICES.name, "c1", "", "", PEER, queuedAt = 1L, payload = "with bundles")
        database.messageControlOutboxDao().enqueue(queued)
        leaves = false

        check(message("stale-tag", type = DidCommTypes.GCALL_START))

        assertEquals(listOf("with bundles"), owedLists().map { it.payload })
        verify(control).releaseDevices("c1", PEER)
    }

    @Test
    fun `a linked device that has no DID under the root is relayed to, whatever list the sender named`() = runTest {
        linkDevice("d1")
        // The tag it names, and whether the account has signed a list at all
        for ((case, signed, dl) in listOf(Triple("current tag", true, TAG), Triple("no list yet", false, null))) {
            if (!signed) database.deviceDao().deleteList(OUR)

            check(message(dl))

            assertEquals(case, listOf("recv"), queuedFor("d1"))
            assertTrue(case, owedLists().isEmpty())
            empty("d1")
        }
    }

    @Test
    fun `with a current tag only the device that has no DID is relayed to`() = runTest {
        asMain()
        linkDevice("d2")
        wire.held += listOf("did:peer:d1-theirs", "did:peer:d2-theirs")

        check(message(TAG))

        assertEquals(emptyList<String>(), queuedFor("d1"))
        assertEquals(listOf("recv"), queuedFor("d2"))
    }

    @Test
    fun `a DID our list does not name yet serves no device`() = runTest {
        linkDevice("d1")
        fileDid("d1", "did:peer:not-signed-yet")
        wire.held += "did:peer:d1-theirs"

        check(message(TAG))

        assertEquals(listOf("recv"), queuedFor("d1"))
    }

    @Test
    fun `a hidden chat is relayed for a stale list only, at Maximum only to a device with a DID in it`() = runTest {
        hidden = true
        asMain()
        linkDevice("d2")
        wire.held += listOf("did:peer:d1-theirs", "did:peer:d2-theirs")
        // The level, the tag the sender named, who gets the copy
        for ((maximumLevel, dl, expected) in listOf(Triple(false, TAG, emptyList()), Triple(false, "stale-tag", listOf("d1", "d2")), Triple(true, TAG, emptyList()), Triple(true, "stale-tag", listOf("d1")))) {
            maximum = maximumLevel

            check(message(dl))

            assertEquals("$maximumLevel $dl", expected, listOf("d1", "d2").filter { queuedFor(it).isNotEmpty() })
            empty("d1")
            empty("d2")
        }
    }

    @Test
    fun `a relayed delete is marked when it took something away, and the mark does not travel`() = runTest {
        asMain()
        wire.held += "did:peer:d1-theirs"
        val delete = JSONObject(message("stale-tag", type = MessageDeleteCodec.TYPE_MESSAGE_DELETE)).put("body", JSONObject().put("ids", org.json.JSONArray().put("w1"))).toString()

        check(delete, tookAway = true)

        assertTrue(JSONObject(database.deviceDao().syncItemsOf("d1").single().item).has("held"))
        wire.held.clear()
        wire.sent.clear()
        outbox.flush()
        assertTrue("\"held\"" !in wire.sent.single().envelope)
    }

    @Test
    fun `the list is owed to the linked device the stale frame came through`() = runTest {
        asMain()
        val device = "did:peer:peer-device"

        check(JSONObject(message("stale-tag")).put("via", device).toString())

        assertEquals(device, owedLists().single().recipientDid)
    }
}
