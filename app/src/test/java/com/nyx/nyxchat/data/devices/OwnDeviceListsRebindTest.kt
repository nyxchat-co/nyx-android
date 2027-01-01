package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.HELD_KEYS_SCOPE
import com.nyx.nyxchat.data.local.database.dao.HELD_KEYS_SCOPE_END
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.RecordingWire
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.data.sync.SyncRoutes
import com.nyx.nyxchat.data.sync.deviceListBlob
import com.nyx.nyxchat.domain.devices.DeviceKeyBundle
import com.nyx.nyxchat.domain.devices.DeviceKeys
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.ListSigner
import com.nyx.nyxchat.domain.devices.ListVersions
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
import org.mockito.kotlin.mock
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
    private var mailboxes = emptySet<String>()
    private var maximum = false

    /** What each write left owed to a linked device as it ended. */
    private val owedInTheWrite = mutableListOf<Int>()

    private fun owed() = database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM sync_outbox").use { row -> row.moveToFirst().let { row.getInt(0) } }

    private val signer = object : ListSigner {
        override suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>): SignedList {
            signed += Signed(root, version, devices.map { it.first })
            return SignedList(deviceListBlob(root, devices.map { it.first }, version.toInt()), "tag")
        }

        override suspend fun tag(blob: ByteArray) = "tag"
    }

    @Before
    fun setUp() = runTest { build() }

    private suspend fun build() {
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
        val routes = object : SyncRoutes by SyncRoutes.LinkPair {
            override fun perConversation() = maximum
        }
        val outbox = SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), RecordingStore(), wire, routes) { 1L }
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
            isMailbox = { it in mailboxes },
            isMaximum = { maximum },
            transaction = object : DatabaseTransactionRunner {
                override suspend fun <R> invoke(block: suspend () -> R): R = block().also { owedInTheWrite += owed() }
            },
        )
    }

    private suspend fun givenTheChatMoved() {
        val moved = listOf(Participant(NEW, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "them", null, ParticipantRole.MEMBER, 0L, false))
        database.conversationDao().updateParticipants("c1", ConversationMapper.serializeParticipants(moved))
    }

    private suspend fun namedUnder(root: String) = database.deviceDao().getList(root)?.let { DeviceListBlob.devicesOf(it.blob) }

    private suspend fun owedToThePeer() = database.messageControlOutboxDao().getAll().filter { it.recipientDid == PEER }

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
        // It is part of the write that moves the chat, which every other writer waits for: nothing is sent inside it
        assertTrue(wire.sent.isEmpty())
        lists.afterMoved()

        assertEquals(NEW, database.deviceDao().getDevice(D1)!!.rootDid)
        assertNull(database.deviceDao().getList(OLD))
        assertArrayEquals(list, database.deviceDao().getList(NEW)!!.blob)
        val sent = LinkItems.parseLists(wire.sent.single().items.single() as SyncItem.Other)!!
        assertEquals(NEW, sent.lists.single().root)
        assertArrayEquals(list, sent.lists.single().blob)
    }

    @Test
    fun `a device reported between the list of a move and its answer follows the chat, in a list signed anew`() = runTest {
        for (listSigned in listOf(false, true)) {
            database.close()
            build()
            givenLinkedDevice()
            if (listSigned) lists.listFor(OLD, NEW)
            database.deviceDao().putDevice(DeviceEntity("did:peer:device-2", OLD, ByteArray(32) { 3 }, ownerDeviceId = LAPTOP))
            signed.clear()
            wire.sent.clear()
            // The chat has moved by the time the lists are asked to follow it
            givenTheChatMoved()

            lists.moved(OLD, NEW)
            lists.afterMoved()

            assertEquals("signed before: $listSigned", listOf(NEW), database.deviceDao().linkedDevicesOf(NEW).map { it.rootDid }.distinct())
            assertEquals(setOf(D1, "did:peer:device-2"), signed.single().devices.toSet())
            assertArrayEquals(database.deviceDao().getList(NEW)!!.blob, LinkItems.parseLists(wire.sent.single().items.single() as SyncItem.Other)!!.lists.single().blob)
            assertEquals(PEER, database.messageControlOutboxDao().getAll().single().recipientDid)
        }
    }

    @Test
    fun `a device removed while a chat moves is off the list of the move, and the peer is told`() = runTest {
        for (repeated in listOf(false, true)) {
            database.close()
            build()
            givenLinkedDevice()
            val first = ListVersions.of(lists.listFor(OLD, NEW)!!)!!

            lists.withdraw(LAPTOP)
            if (repeated) assertEquals("repeated", emptyList<String>(), DeviceListBlob.devicesOf(lists.listFor(OLD, NEW)!!))
            database.messageControlOutboxDao().removeAll(ControlOutboxKind.DEVICES.name, PEER)
            givenTheChatMoved()
            lists.moved(OLD, NEW)
            lists.afterMoved()

            assertEquals("repeated: $repeated", emptyList<String>(), namedUnder(NEW))
            assertTrue("repeated: $repeated", ListVersions.of(database.deviceDao().getList(NEW)!!.blob)!! > first)
            assertEquals("repeated: $repeated", 1, owedToThePeer().size)
        }
    }

    @Test
    fun `the linked devices stay behind at a move from a plain root to a mailbox`() = runTest {
        givenLinkedDevice()
        mailboxes = setOf(NEW)

        assertNull(lists.listFor(OLD, NEW))
        givenTheChatMoved()
        lists.moved(OLD, NEW)
        lists.afterMoved()
        // A report of the old DID that was still on its way
        lists.takeKeys(database.deviceDao().ownDevices().single(), DeviceKeys(OLD, D1, ByteArray(32) { 3 }, emptyList()))

        assertTrue(database.deviceDao().linkedDevicesOf(NEW).isEmpty())
        assertTrue(database.deviceDao().linkedDevicesOf(OLD).isEmpty())
        assertNull(database.deviceDao().getList(NEW))
        // Only the old root's list, which names none of them: the next test
        assertEquals(1, wire.sent.size)
        assertTrue(owedToThePeer().isEmpty())
    }

    @Test
    fun `a device left behind is sent the old root's list naming no device, and one that had none is sent nothing`() = runTest {
        for (hadList in listOf(true, false)) {
            database.close()
            build()
            givenLinkedDevice()
            if (!hadList) database.deviceDao().deleteList(OLD)
            signed.clear()
            wire.sent.clear()
            mailboxes = setOf(NEW)
            givenTheChatMoved()

            lists.moved(OLD, NEW)
            lists.afterMoved()

            if (!hadList) {
                assertTrue(wire.sent.isEmpty())
                continue
            }
            val sent = LinkItems.parseLists(wire.sent.single().items.single() as SyncItem.Other)!!.lists.single()
            assertEquals(OLD, sent.root)
            assertEquals(emptyList<String>(), DeviceListBlob.devicesOf(sent.blob))
            assertTrue(signed.single().version > 10)
        }
    }

    @Test
    fun `the notice of a move is owed by the write that moves, and at Maximum waits for the link pair`() = runTest {
        maximum = true
        givenLinkedDevice()
        mailboxes = setOf(NEW)
        givenTheChatMoved()

        lists.moved(OLD, NEW)
        lists.afterMoved()

        assertEquals(listOf(1), owedInTheWrite)
        assertTrue(wire.sent.isEmpty())
        // Kept with it here: it waits for a link-up the sweep dialled
        val queued = database.deviceDao().syncItemsOf(LAPTOP)
        assertTrue(queued.isNotEmpty() && queued.all { "sweep_by" in it.item })
    }

    private suspend fun givenReportHeldAtMaximum(isMailbox: Boolean = true) {
        maximum = true
        database.deviceDao().putOwnDevice(OwnDeviceEntity(LAPTOP, "Laptop", "desktop", main = false, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))
        val bundle = DeviceKeyBundle(D1, PEER, ByteArray(32) { 4 }, ByteArray(1184) { 5 }, 0)
        lists.takeKeys(database.deviceDao().ownDevices().single(), DeviceKeys(OLD, D1, ByteArray(32) { 3 }, listOf(bundle), mailbox = isMailbox))
    }

    private suspend fun held() = database.deviceDao().revsBetween(HELD_KEYS_SCOPE, HELD_KEYS_SCOPE_END).size

    @Test
    fun `at Maximum a report for a root that is no mailbox is kept until the chat has moved, then filed under the new root`() = runTest {
        // The laptop's pair is a mailbox: its DID may be listed under one
        mailboxes = setOf(NEW, "did:peer:l1")
        givenReportHeldAtMaximum()
        lists.takeHeld()

        assertNull(database.deviceDao().getDevice(D1))
        assertNull(database.deviceDao().getList(OLD))
        assertTrue(wire.sent.isEmpty())
        assertTrue(owedToThePeer().isEmpty())
        assertEquals(1, held())

        givenTheChatMoved()
        lists.moved(OLD, NEW)
        lists.afterMoved()

        assertEquals(NEW, database.deviceDao().getDevice(D1)!!.rootDid)
        assertEquals(listOf(D1), namedUnder(NEW))
        assertEquals(1, owedToThePeer().size)
        assertTrue("its answer waits for the link pair", wire.sent.isEmpty())
        assertEquals(0, held())
    }

    @Test
    fun `at Maximum a report of a DID that is no mailbox is not kept, and what it files stays behind at the move`() = runTest {
        mailboxes = setOf(NEW, "did:peer:l1")
        givenReportHeldAtMaximum(isMailbox = false)

        assertEquals(0, held())
        assertEquals(listOf(D1), namedUnder(OLD))
        givenTheChatMoved()
        lists.moved(OLD, NEW)
        lists.afterMoved()

        assertTrue(database.deviceDao().linkedDevicesOf(NEW).isEmpty())
    }

    @Test
    fun `a kept report is taken once the level is lower, and goes with its device`() = runTest {
        givenReportHeldAtMaximum()
        maximum = false
        lists.takeHeld()
        assertEquals(listOf(D1), namedUnder(OLD))
        assertEquals(0, held())

        database.close()
        build()
        givenReportHeldAtMaximum()
        RoomDeviceBook(database.deviceDao(), mock(), mock()).deleteOwnDevice(LAPTOP)
        assertEquals(0, held())
    }

    @Test
    fun `a list made for a move before that names none of them once it is repeated`() = runTest {
        givenLinkedDevice()
        val first = lists.listFor(OLD, NEW)!!

        mailboxes = setOf(NEW)
        val again = lists.listFor(OLD, NEW)!!

        assertEquals(emptyList<String>(), DeviceListBlob.devicesOf(again))
        assertTrue(ListVersions.of(again)!! > ListVersions.of(first)!!)
    }

    @Test
    fun `between two mailboxes, and back from one, the devices follow`() = runTest {
        for (both in listOf(true, false)) {
            database.close()
            build()
            givenLinkedDevice()
            mailboxes = if (both) setOf(OLD, NEW) else setOf(OLD)

            assertEquals("both: $both", listOf(D1), DeviceListBlob.devicesOf(lists.listFor(OLD, NEW)!!))
        }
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
