package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.control.ControlFrameSender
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
import org.mockito.kotlin.clearInvocations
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
        const val ID = "5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var relay: StaleListRelay
    private lateinit var outbox: SyncOutbox
    private val wire = RecordingWire()
    private val control: ControlOutboxRepository = mock()
    private var maximum = false
    private val routes = object : SyncRoutes by SyncRoutes.LinkPair {
        override fun perConversation() = maximum
    }
    private val blob = ByteArray(40) { 3 }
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
        whenever(sender.resolve(PEER)).thenReturn(ControlFrameSender.Resolved(conversation, OUR))
        val directory = DeviceDirectory(database.deviceDao())
        outbox = SyncOutbox(database.deviceDao(), directory, RecordingStore(), wire) { 1L }
        relay = StaleListRelay(directory, database.deviceDao(), outbox, sender, database.messageControlOutboxDao(), StorageClock { 5L }, routes) { control }
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** This device is the main one: the other device of the account is linked. */
    private suspend fun asMain() = database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = false, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))

    private suspend fun asLinked() = database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))

    private fun message(dl: String?, channel: String = "ratchet", type: String = DidCommTypes.CHAT_MESSAGE) = JSONObject()
        .put("id", ID).put("type", type).put("from", PEER).put("to", org.json.JSONArray().put(OUR)).put("body", "hello")
        .put("channel", channel).apply { if (dl != null) put("dl", dl) }.toString()

    private suspend fun owedLists() = database.messageControlOutboxDao().getAll().filter { it.kind == ControlOutboxKind.DEVICES.name }

    @Test
    fun `the main device relays a message whose list tag is stale to its linked devices and owes the sender the list`() = runTest {
        asMain()

        relay.handleMessage(message("stale-tag"))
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

        relay.handleMessage(JSONObject(message("stale-tag", type = ReactionCodec.TYPE_REACTION)).put("body", JSONObject().put("id", "w1")).toString())
        outbox.flush()

        val inner = JSONObject((wire.sent.single().items.single() as SyncItem.Recv).inner)
        assertEquals("""{"id":"w1"}""", inner.get("body"))
    }

    @Test
    fun `a message with no list tag is relayed too`() = runTest {
        asMain()

        relay.handleMessage(message(null))
        outbox.flush()

        assertEquals(listOf("recv"), wire.sent.single().items.map { it.t })
    }

    @Test
    fun `a message that carries the current tag is neither relayed nor answered`() = runTest {
        asMain()

        relay.handleMessage(message(TAG))

        assertTrue(wire.sent.isEmpty())
        assertTrue(owedLists().isEmpty())
    }

    @Test
    fun `a linked device relays nothing`() = runTest {
        asLinked()

        relay.handleMessage(message("stale-tag"))

        assertTrue(wire.sent.isEmpty())
        assertTrue(owedLists().isEmpty())
    }

    @Test
    fun `a single-device account relays nothing`() = runTest {
        relay.handleMessage(message("stale-tag"))

        assertTrue(wire.sent.isEmpty())
        assertTrue(owedLists().isEmpty())
    }

    @Test
    fun `a bare frame or a type that is no message is left alone`() = runTest {
        asMain()

        relay.handleMessage(message("stale-tag", channel = "bare"))
        relay.handleMessage(message("stale-tag", type = DeviceFrames.TYPE_SPARE))

        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `a reaction, a pin, an edit, a delete and a timer from a stale sender are relayed as a message is`() = runTest {
        asMain()

        for (type in RoomSyncStore.RELAYED_TYPES) relay.handleMessage(message("stale-tag", type = type))
        outbox.flush()

        assertEquals(RoomSyncStore.RELAYED_TYPES.size, wire.sent.single().items.size)
    }

    @Test
    fun `a call start from a stale sender sends the list at once, except at Maximum, and is relayed to nobody`() = runTest {
        // With no linked device left, as after the only one was removed
        for ((case, level, dl, released) in listOf(Start("stale", false, "stale-tag", 1), Start("stale at Maximum", true, "stale-tag", 0), Start("current", false, TAG, 0))) {
            maximum = level
            clearInvocations(control)

            relay.handleMessage(message(dl, type = DidCommTypes.GCALL_START))
            outbox.flush()

            verify(control, times(released)).releaseDevices("c1", PEER)
            assertTrue(case, wire.sent.isEmpty())
            assertEquals(case, dl != TAG, owedLists().isNotEmpty())
            database.messageControlOutboxDao().removeAll(ControlOutboxKind.DEVICES.name, PEER)
        }
    }

    private data class Start(val case: String, val maximum: Boolean, val dl: String, val released: Int)

    @Test
    fun `the list is owed to the linked device the stale frame came through`() = runTest {
        asMain()
        val device = "did:peer:peer-device"

        relay.handleMessage(JSONObject(message("stale-tag")).put("via", device).toString())

        assertEquals(device, owedLists().single().recipientDid)
    }
}
