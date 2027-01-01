package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.SpareInEntity
import com.nyx.nyxchat.data.local.database.entity.SpareOutEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.ratchet.RatchetFrame
import com.nyx.nyxchat.data.ratchet.RatchetPeerDirectory
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.domain.devices.DeviceBundle
import com.nyx.nyxchat.domain.devices.DevicesFrame
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.PeerBundle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uniffi.navia_core.DidCommException
import uniffi.navia_core.LinkedDevice
import uniffi.navia_core.VerifiedDeviceList
import java.nio.ByteBuffer
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DeviceListsTest {

    private companion object {
        const val OUR = "did:peer:our"
        const val ROOT = "did:peer:root"
        const val OTHER_ROOT = "did:peer:other-root"
        const val NEW_ROOT = "did:peer:new-root"
        const val D1 = "did:peer:device-1"
        const val D2 = "did:peer:device-2"
        const val NOW = 1_800_000_000_000L
    }

    private lateinit var database: TestAppDatabase
    private lateinit var directory: DeviceDirectory
    private lateinit var lists: DeviceLists
    private lateinit var inbound: InboundDevices
    private val ratchet: RatchetService = mock()
    private val knownRoots = mutableSetOf(ROOT, OTHER_ROOT)
    private var verdict: (ByteArray, String) -> VerifiedDeviceList = { _, _ -> error("no verdict set") }

    private val peers = object : RatchetPeerDirectory {
        override suspend fun isKnownPeer(ourDid: String, peerDid: String) = peerDid in knownRoots

        override suspend fun isOurGroupDid(did: String) = false

        override suspend fun allPeers() = emptyList<RatchetPeerDirectory.RatchetPeer>()

        override suspend fun haveUntil(): Long? = null

        override suspend fun dropSpare(ourDid: String, peerRoot: String) {
            droppedSpares += ourDid to peerRoot
            database.deviceDao().deleteSpareOut(ourDid, peerRoot)
        }
    }
    private val droppedSpares = mutableListOf<Pair<String, String>>()

    /** Each move told, with the devices the new root had then. */
    private val movedPeers = mutableListOf<Triple<String, String, List<String>>>()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        directory = DeviceDirectory(database.deviceDao())
        whenever(ratchet.startOutbound(any(), any(), any(), any())).thenReturn(true)
        lists = DeviceLists(
            database.deviceDao(),
            directory,
            peers,
            dagger.Lazy { ratchet },
            database.conversationDao(),
            database.groupMemberDao(),
            InlineTransactionRunner,
            verify = { blob, root -> verdict(blob, root) },
            clock = { NOW },
            peerMoved = { ourRoot, newRoot -> movedPeers += Triple(ourRoot, newRoot, directory.linkedOf(newRoot)) },
        )
        inbound = InboundDevices(directory, dagger.Lazy { lists })
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun list(version: Int, root: String = ROOT, vararg dids: String) = VerifiedDeviceList(
        version = version.toUInt(),
        rootDid = root,
        devices = dids.map { LinkedDevice(it, ByteArray(32) { _ -> 9 }) },
        tag = "tag-$version",
    )

    private fun accept(list: VerifiedDeviceList) {
        verdict = { _, root -> if (root == list.rootDid) list else throw DidCommException.ValidationException("another root") }
    }

    private suspend fun applied(list: VerifiedDeviceList): Boolean {
        accept(list)
        return lists.applyRow(OUR, list.rootDid, DevicesFrame(ByteArray(4), emptyList()))
    }

    private fun blobOf(root: String): ByteArray {
        val did = root.toByteArray()
        return ByteBuffer.allocate(4 + 1 + 4 + 2 + did.size + 1).put("NYXD".toByteArray()).put(1).putInt(7).putShort(did.size.toShort()).put(did).put(0).array()
    }

    private suspend fun linked(root: String = ROOT) = directory.linkedOf(root)

    @Test
    fun `the next list of its root takes back a device the mediator called closed`() = runTest {
        assertTrue(applied(list(3, ROOT, D1, D2)))
        directory.closed(D1)
        assertEquals(listOf(D2), linked())

        assertTrue(applied(list(4, ROOT, D1, D2)))

        assertEquals(listOf(D1, D2), linked())
    }

    @Test
    fun `while a device stands as closed no tag is sent, and the list held, sent again by its root, takes it back`() = runTest {
        assertTrue(applied(list(3, ROOT, D1, D2)))
        directory.closed(D1)
        assertNull(directory.listTag(ROOT))
        assertFalse(applied(list(2, ROOT, D1, D2)))

        assertTrue(applied(list(3, ROOT, D1, D2)))

        assertEquals(listOf(D1, D2), linked())
        assertEquals("tag-3", directory.listTag(ROOT))
        assertFalse(applied(list(3, ROOT, D1, D2)))
    }

    @Test
    fun `a newer list adds its devices, pins their keys and is stored with its tag`() = runTest {
        assertTrue(applied(list(3, ROOT, D1, D2)))

        assertEquals(listOf(D1, D2), linked())
        assertEquals(ROOT, directory.rootOf(D1))
        assertEquals("tag-3", directory.listTag(ROOT))
        verify(ratchet).pinPeerKey(eq(OUR), eq(D1), any())
        verify(ratchet).pinPeerKey(eq(OUR), eq(D2), any())
    }

    @Test
    fun `a list whose ring tokens could not be queued is not stored, so its next copy is taken`() = runTest {
        val handed = mutableListOf<List<String>>()
        val lists = DeviceLists(
            database.deviceDao(),
            directory,
            peers,
            dagger.Lazy { ratchet },
            database.conversationDao(),
            database.groupMemberDao(),
            database.transactionRunner(),
            verify = { blob, root -> verdict(blob, root) },
            clock = { NOW },
            peerDevicesChanged = { _, devices ->
                handed += devices
                check(handed.size > 1)
            },
        )
        accept(list(3, ROOT, D1))
        val row = DevicesFrame(ByteArray(4), emptyList())

        assertTrue(runCatching { lists.applyRow(OUR, ROOT, row) }.isFailure)
        assertNull(directory.listTag(ROOT))

        assertTrue(lists.applyRow(OUR, ROOT, row))
        assertEquals(listOf(listOf(D1), listOf(D1)), handed)
    }

    @Test
    fun `a list that is not newer, is not signed, names an unknown root or a taken device changes nothing`() = runTest {
        database.deviceDao().putList(DeviceListEntity(ROOT, own = false, version = 5, tag = "tag-5", blob = ByteArray(1)))
        database.deviceDao().putDevice(DeviceEntity("did:peer:gone", ROOT, ByteArray(32), retiredAt = 1L))
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation("c1", null, listOf(Participant(D2, "x", null, ParticipantRole.MEMBER, 0L, false)), null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null),
            ),
        )
        val refusals = mapOf<String, suspend () -> Boolean>(
            "equal version" to { applied(list(5, ROOT, D1)) },
            "lower version" to { applied(list(4, ROOT, D1)) },
            "bad signature" to {
                verdict = { _, _ -> throw DidCommException.ValidationException("bad signature") }
                lists.applyRow(OUR, ROOT, DevicesFrame(ByteArray(4), emptyList()))
            },
            "unknown root" to {
                knownRoots -= ROOT
                applied(list(9, ROOT, D1)).also { knownRoots += ROOT }
            },
            "retired device" to { applied(list(9, ROOT, "did:peer:gone")) },
            "device in another conversation" to { applied(list(9, ROOT, D2)) },
            "the root itself" to { applied(list(9, ROOT, ROOT)) },
        )

        for ((case, apply) in refusals) assertFalse(case, apply())

        assertEquals(emptyList<String>(), linked())
        assertEquals("tag-5", directory.listTag(ROOT))
        verify(ratchet, never()).pinPeerKey(any(), any(), any())
    }

    @Test
    fun `a list that drops a device retires it, ends its sessions and cannot bring it back`() = runTest {
        applied(list(1, ROOT, D1, D2))

        assertTrue(applied(list(2, ROOT, D1)))

        assertEquals(listOf(D1), linked())
        assertTrue(directory.isRetired(D2))
        verify(ratchet).forgetPeer(OUR, D2)
        assertFalse(applied(list(3, ROOT, D1, D2)))
        assertEquals(listOf(D1), linked())
        assertNull(inbound.place(RatchetFrame(OUR, D2, listOf(OUR), ByteArray(1), "digest", 0L)))
    }

    @Test
    fun `a bundle of a new device starts a session to it from the key the list pinned`() = runTest {
        val bundle = DeviceBundle(D1, ByteArray(32) { 1 }, ByteArray(PeerBundle.KEM_BYTES) { 2 }, 3)
        accept(list(1, ROOT, D1))

        lists.applyRow(OUR, ROOT, DevicesFrame(ByteArray(4), listOf(bundle, DeviceBundle(D2, bundle.otk, bundle.kem, 3))))

        verify(ratchet).startOutbound(OUR, D1, PeerBundle(ByteArray(32) { 9 }, bundle.otk, bundle.kem, 3), false)
        verify(ratchet, never()).startOutbound(eq(OUR), eq(D2), any(), any())
    }

    private val otk = ByteArray(32) { 5 }

    /** [OUR] parked a spare with [root], and the pre-key message of the next frame names [named]. */
    private suspend fun spare(root: String, named: ByteArray?) {
        database.deviceDao().putSpareOut(SpareOutEntity(OUR, root, "c1", otk, 1L))
        whenever(ratchet.preKeyOneTimeKey(any())).thenReturn(named)
    }

    @Test
    fun `a pre-key message that names the live spare applies its in-band list, so the device files under its root`() = runTest {
        accept(list(1, ROOT, D1))
        spare(ROOT, otk)

        val withList = inbound.place(RatchetFrame(OUR, D1, listOf(OUR), ByteArray(1), "d1", 0L, devices = blobOf(ROOT)))!!

        assertEquals(ROOT, withList.from)
        assertEquals(D1, withList.via)
        assertEquals(listOf(D1), linked())
    }

    @Test
    fun `a pre-key message that names another one-time key, or none, applies no list and an unknown DID files under itself`() = runTest {
        accept(list(1, ROOT, D1))
        spare(ROOT, ByteArray(32) { 6 })

        val other = inbound.place(RatchetFrame(OUR, D1, listOf(OUR), ByteArray(1), "d1", 0L, devices = blobOf(ROOT)))!!
        whenever(ratchet.preKeyOneTimeKey(any())).thenReturn(null)
        val none = inbound.place(RatchetFrame(OUR, D2, listOf(OUR), ByteArray(1), "d2", 0L, devices = blobOf(ROOT)))!!
        val without = inbound.place(RatchetFrame(OUR, D2, listOf(OUR), ByteArray(1), "d2", 0L))!!

        assertEquals(D1, other.from)
        assertNull(other.via)
        assertEquals(D2, none.from)
        assertEquals(D2, without.from)
        assertEquals(emptyList<String>(), linked())
        assertNull(directory.listTag(ROOT))
    }

    @Test
    fun `a listed device whose spare is void opens under its root with the list unchanged`() = runTest {
        applied(list(1, ROOT, D1))
        accept(list(2, ROOT, D1, D2))

        val placed = inbound.place(RatchetFrame(OUR, D1, listOf(OUR), ByteArray(1), "d1", 0L, devices = blobOf(ROOT)))!!

        assertEquals(ROOT, placed.from)
        assertEquals(D1, placed.via)
        assertEquals(listOf(D1), linked())
        assertEquals("tag-1", directory.listTag(ROOT))
    }

    /** The state of a root whose list {D1, D2} was stored at the highest version, with a spare parked both ways. */
    private suspend fun storedGeneration() {
        database.deviceDao().putDevice(DeviceEntity(D1, ROOT, ByteArray(32) { 1 }))
        database.deviceDao().putDevice(DeviceEntity(D2, ROOT, ByteArray(32) { 2 }))
        database.deviceDao().putList(DeviceListEntity(ROOT, own = false, version = UInt.MAX_VALUE.toLong(), tag = "tag-max", blob = ByteArray(1)))
        database.deviceDao().putSpareIn(SpareInEntity(OUR, ROOT, ByteArray(32), ByteArray(PeerBundle.KEM_BYTES), 0, 1L))
        database.deviceDao().putSpareOut(SpareOutEntity(OUR, ROOT, "c1", otk, 1L))
    }

    @Test
    fun `a new generation applies the list of the init with no version floor, retires the devices it drops and resets the spares`() = runTest {
        storedGeneration()
        accept(list(1, ROOT, D1))

        lists.startGeneration(OUR, ROOT, ByteArray(4))

        assertEquals(listOf(D1), linked())
        assertTrue(directory.isRetired(D2))
        assertEquals("tag-1", directory.listTag(ROOT))
        assertEquals(1L, database.deviceDao().getList(ROOT)!!.version)
        verify(ratchet).forgetPeer(OUR, D2)
        verify(ratchet, never()).forgetPeer(OUR, D1)
        assertNull(database.deviceDao().getSpareIn(OUR, ROOT))
        assertEquals(listOf(OUR to ROOT), droppedSpares)
    }

    @Test
    fun `a generation with no list, a bad signature, another root or a retired DID leaves no linked device or only the free ones`() = runTest {
        val cases = mapOf<String, suspend () -> Unit>(
            "no devices member" to { lists.startGeneration(OUR, ROOT, null) },
            "bad signature" to {
                verdict = { _, _ -> throw DidCommException.ValidationException("bad signature") }
                lists.startGeneration(OUR, ROOT, ByteArray(4))
            },
            "another root" to {
                accept(list(1, OTHER_ROOT, D1))
                lists.startGeneration(OUR, ROOT, ByteArray(4))
            },
        )
        for ((case, start) in cases) {
            database.deviceDao().deleteDevice(D1)
            database.deviceDao().deleteDevice(D2)
            storedGeneration()

            start()

            assertEquals(case, emptyList<String>(), linked())
            assertNull(case, directory.listTag(ROOT))
            assertTrue(case, directory.isRetired(D1) && directory.isRetired(D2))
        }

        database.deviceDao().deleteDevice(D1)
        database.deviceDao().deleteDevice(D2)
        storedGeneration()
        database.deviceDao().putDevice(DeviceEntity("did:peer:gone", ROOT, ByteArray(32), retiredAt = 1L))
        accept(list(1, ROOT, D1, "did:peer:gone"))

        lists.startGeneration(OUR, ROOT, ByteArray(4))

        assertEquals("a retired DID is left out of the list", listOf(D1), linked())
    }

    @Test
    fun `after the restored init the old spare is void, so an in-band list of the stolen root pins nothing`() = runTest {
        storedGeneration()
        accept(list(1, ROOT, D1))
        lists.startGeneration(OUR, ROOT, ByteArray(4))
        accept(list(UInt.MAX_VALUE.toInt(), ROOT, D1, D2))
        whenever(ratchet.preKeyOneTimeKey(any())).thenReturn(otk)

        // D2 is retired: its frame is dropped, and the list it carries is not read
        assertNull(inbound.place(RatchetFrame(OUR, D2, listOf(OUR), ByteArray(1), "stolen", 0L, devices = blobOf(ROOT))))
        assertEquals(listOf(D1), linked())
        assertEquals("tag-1", directory.listTag(ROOT))
    }

    @Test
    fun `a device that vouches for itself in band takes its DID from the root whose row only claimed it`() = runTest {
        accept(list(1, OTHER_ROOT, D1))
        lists.applyRow(OUR, OTHER_ROOT, DevicesFrame(ByteArray(4), emptyList()))
        assertEquals(OTHER_ROOT, directory.rootOf(D1))
        accept(list(1, ROOT, D1))
        spare(ROOT, otk)

        inbound.place(RatchetFrame(OUR, D1, listOf(OUR), ByteArray(1), "d1", 0L, devices = blobOf(ROOT)))

        assertEquals(ROOT, directory.rootOf(D1))
        assertEquals(emptyList<String>(), linked(OTHER_ROOT))
    }

    @Test
    fun `a root that moved takes its devices along, drops the old list and keeps only the devices the new list names`() = runTest {
        applied(list(4, ROOT, D1, D2))
        knownRoots += NEW_ROOT
        accept(list(2, NEW_ROOT, D1))

        lists.applyRebound(OUR, ROOT, NEW_ROOT, ByteArray(4))

        assertEquals(listOf(D1), linked(NEW_ROOT))
        assertEquals(emptyList<String>(), linked(ROOT))
        assertEquals(NEW_ROOT, directory.rootOf(D1))
        assertNull(directory.listTag(ROOT))
        assertEquals("tag-2", directory.listTag(NEW_ROOT))
        assertTrue(directory.isRetired(D2))
        verify(ratchet).forgetPeer(OUR, D2)
        verify(ratchet, never()).forgetPeer(OUR, D1)
    }

    @Test
    fun `a root that moved with no list, or one that is refused, retires every device it had`() = runTest {
        applied(list(4, ROOT, D1))
        knownRoots += NEW_ROOT
        verdict = { _, _ -> throw DidCommException.ValidationException("bad signature") }

        lists.applyRebound(OUR, ROOT, NEW_ROOT, ByteArray(4))

        assertEquals(emptyList<String>(), linked(NEW_ROOT))
        assertNull(directory.listTag(ROOT))
        assertTrue(directory.isRetired(D1))
        verify(ratchet).forgetPeer(OUR, D1)

        applied(list(9, OTHER_ROOT, D2))
        lists.applyRebound(OUR, OTHER_ROOT, "did:peer:newer", null)
        assertTrue(directory.isRetired(D2))
    }

    @Test
    fun `a contact's move is told with our root and their new one, once what its list says is done`() = runTest {
        applied(list(4, ROOT, D1, D2))
        knownRoots += NEW_ROOT
        accept(list(2, NEW_ROOT, D1))

        lists.applyRebound(OUR, ROOT, NEW_ROOT, ByteArray(4))
        lists.applyRebound(OUR, NEW_ROOT, "did:peer:newer", null)

        assertEquals(listOf(Triple(OUR, NEW_ROOT, listOf(D1)), Triple(OUR, "did:peer:newer", emptyList<String>())), movedPeers)
    }
}
