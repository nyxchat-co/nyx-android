package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.RecordingWire
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.ListSigner
import com.nyx.nyxchat.domain.devices.SignedList
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** The main device's side of `did-rebind` (protocol 7.6): the list signed under the new root, and the devices following it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OwnDeviceListsRebindTest {

    private companion object {
        const val OLD = "did:peer:old-root"
        const val NEW = "did:peer:new-root"
        const val PEER = "did:peer:peer-root"
        const val D1 = "did:peer:device-1"
        const val LAPTOP = "laptop"
    }

    private class Signed(val root: String, val version: Long, val devices: List<String>)

    private lateinit var database: TestAppDatabase
    private lateinit var lists: OwnDeviceLists
    private val wire = RecordingWire()
    private val signed = mutableListOf<Signed>()

    private val signer = object : ListSigner {
        override suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>): SignedList {
            signed += Signed(root, version, devices.map { it.first })
            return SignedList("list-$root-${signed.size}".toByteArray(), "tag")
        }

        override suspend fun tag(blob: ByteArray) = "tag"
    }

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val chat = Conversation(
            "c1", null,
            listOf(Participant(OLD, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "them", null, ParticipantRole.MEMBER, 0L, false)),
            null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null,
        )
        database.conversationDao().insertConversation(ConversationMapper.toEntity(chat))
        val outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), RecordingStore(), wire) { 1L }
        lists = OwnDeviceLists(
            database.deviceDao(),
            OwnRoots(database.conversationDao(), database.groupMemberDao()),
            signer,
            database.messageControlOutboxDao(),
            outbox,
            object : OwnDeviceLists.SpareSource {
                override suspend fun take(ourDid: String, peerDid: String) = null
            },
            { false },
            { 5L },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun givenLinkedDevice() {
        database.deviceDao().putOwnDevice(OwnDeviceEntity(LAPTOP, "Laptop", "desktop", main = false, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))
        database.deviceDao().putDevice(DeviceEntity(D1, OLD, ByteArray(32) { 3 }, ownerDeviceId = LAPTOP))
        database.deviceDao().putList(DeviceListEntity(OLD, own = true, version = 10, tag = "tag", blob = "old-list".toByteArray()))
    }

    @Test
    fun `the list for a rebind is signed under the new root for the linked devices, at a version of its own, and only once`() = runTest {
        givenLinkedDevice()

        val first = lists.listFor(OLD, NEW)
        val again = lists.listFor(OLD, NEW)

        assertNotNull(first)
        assertArrayEquals(first, again)
        assertEquals(1, signed.size)
        assertEquals(NEW, signed.single().root)
        assertEquals(listOf(D1), signed.single().devices)
        assertTrue(signed.single().version in 1L..(1L shl 24))
        assertArrayEquals(first, database.deviceDao().getList(NEW)!!.blob)
    }

    @Test
    fun `an account with no linked device signs and stores nothing for a rebind`() = runTest {
        assertNull(lists.listFor(OLD, NEW))

        assertTrue(signed.isEmpty())
        assertNull(database.deviceDao().getList(NEW))
    }

    @Test
    fun `once the chat moved the devices follow the new root, the old list is retired and each linked device gets the new one`() = runTest {
        givenLinkedDevice()
        val list = lists.listFor(OLD, NEW)!!

        lists.moved(OLD, NEW)

        assertEquals(NEW, database.deviceDao().getDevice(D1)!!.rootDid)
        assertNull(database.deviceDao().getList(OLD))
        assertArrayEquals(list, database.deviceDao().getList(NEW)!!.blob)
        val sent = LinkItems.parseLists(wire.sent.single().items.single() as SyncItem.Other)!!
        assertEquals(NEW, sent.lists.single().root)
        assertArrayEquals(list, sent.lists.single().blob)
    }

    @Test
    fun `a move with no list signed changes no device and sends nothing`() = runTest {
        givenLinkedDevice()

        lists.moved(OLD, NEW)

        assertEquals(OLD, database.deviceDao().getDevice(D1)!!.rootDid)
        assertNotNull(database.deviceDao().getList(OLD))
        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `a rebind that was given up takes its list away and leaves the old root's`() = runTest {
        givenLinkedDevice()
        lists.listFor(OLD, NEW)

        lists.dropped(NEW)

        assertNull(database.deviceDao().getList(NEW))
        assertNotNull(database.deviceDao().getList(OLD))
    }
}
