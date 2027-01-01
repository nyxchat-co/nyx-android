package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SpareInEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DeviceDirectoryTest {

    private companion object {
        const val PEER_ROOT = "did:peer:peer-root"
        const val PEER_LINKED = "did:peer:peer-linked"
        const val PEER_GONE = "did:peer:peer-gone"
        const val OUR_ROOT = "did:peer:our-root"
        const val OUR_DEVICE = "did:peer:our-device"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var directory: DeviceDirectory

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        directory = DeviceDirectory(database.deviceDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun device(did: String, root: String, thisDevice: Boolean = false, retiredAt: Long? = null) {
        database.deviceDao().putDevice(DeviceEntity(did, root, ByteArray(32) { 1 }, thisDevice = thisDevice, retiredAt = retiredAt))
    }

    @Test
    fun `a device DID maps to its root, and anything else maps to itself`() = runTest {
        device(PEER_LINKED, PEER_ROOT)

        assertEquals(PEER_ROOT, directory.rootOf(PEER_LINKED))
        assertEquals(PEER_ROOT, directory.rootOf(PEER_ROOT))
        assertEquals("did:peer:stranger", directory.rootOf("did:peer:stranger"))
    }

    @Test
    fun `a retired device is no longer mapped, is not a peer device and is known as retired`() = runTest {
        device(PEER_LINKED, PEER_ROOT)
        device(PEER_GONE, PEER_ROOT, retiredAt = 5L)

        assertEquals(PEER_GONE, directory.rootOf(PEER_GONE))
        assertTrue(directory.isRetired(PEER_GONE))
        assertFalse(directory.isRetired(PEER_LINKED))
        assertEquals(listOf(PEER_LINKED), directory.linkedOf(PEER_ROOT))
    }

    @Test
    fun `this device speaks as its device DID for a root of ours and as the root otherwise`() = runTest {
        assertEquals(OUR_ROOT, directory.ourDeviceDid(OUR_ROOT))

        device(OUR_DEVICE, OUR_ROOT, thisDevice = true)

        assertEquals(OUR_DEVICE, directory.ourDeviceDid(OUR_ROOT))
        assertEquals(OUR_ROOT, directory.rootOf(OUR_DEVICE))
        assertEquals(emptyList<String>(), directory.linkedOf(OUR_ROOT))
    }

    @Test
    fun `a linked device speaks as nothing under a root it has no DID under`() = runTest {
        assertEquals(OUR_ROOT, directory.speakingDid(OUR_ROOT))

        database.deviceDao().putOwnDevice(OwnDeviceEntity("b", "Phone", "android", main = true, linkOurDid = "l3", linkPeerDid = "l4"))
        assertNull(directory.speakingDid(OUR_ROOT))

        device(OUR_DEVICE, OUR_ROOT, thisDevice = true)
        assertEquals(OUR_DEVICE, directory.speakingDid(OUR_ROOT))
        assertEquals(OUR_DEVICE, directory.speakingDid(OUR_DEVICE))
    }

    @Test
    fun `a device is the main one unless another device of the account holds the role`() = runTest {
        assertTrue(directory.isMain())

        database.deviceDao().putOwnDevice(OwnDeviceEntity("a", "Tablet", "android", main = false, linkOurDid = "l1", linkPeerDid = "l2"))
        assertTrue(directory.isMain())

        database.deviceDao().putOwnDevice(OwnDeviceEntity("b", "Phone", "android", main = true, linkOurDid = "l3", linkPeerDid = "l4"))
        assertFalse(directory.isMain())
    }

    @Test
    fun `a fan-out names each root and then its live devices, and a root with none names itself alone`() = runTest {
        device(PEER_LINKED, PEER_ROOT)
        device(PEER_GONE, PEER_ROOT, retiredAt = 5L)
        device("did:peer:other-linked", "did:peer:other-root")

        val all = directory.fanOut(listOf(PEER_ROOT, "did:peer:lonely", "did:peer:other-root"))

        assertEquals(
            listOf(
                PEER_ROOT to PEER_ROOT,
                PEER_LINKED to PEER_ROOT,
                "did:peer:lonely" to "did:peer:lonely",
                "did:peer:other-root" to "did:peer:other-root",
                "did:peer:other-linked" to "did:peer:other-root",
            ),
            all.toList(),
        )
    }

    @Test
    fun `a root asked about stays itself, whatever another account's list names as its device`() = runTest {
        device("did:peer:other-root", PEER_ROOT)

        val all = directory.fanOut(listOf(PEER_ROOT, "did:peer:other-root"))

        assertEquals("did:peer:other-root", all["did:peer:other-root"])
    }

    @Test
    fun `a spare is taken once, because a one-time key is spent once`() = runTest {
        database.deviceDao().putSpareIn(SpareInEntity(OUR_ROOT, PEER_LINKED, ByteArray(32) { 2 }, ByteArray(1184), 0, 7L))

        assertEquals(PEER_LINKED, directory.takeSpare(OUR_ROOT, PEER_LINKED)?.ownerDid)
        assertNull(directory.takeSpare(OUR_ROOT, PEER_LINKED))
    }

    @Test
    fun `a peer's device the mediator calls closed is left out until a list of its root is applied`() = runTest {
        device(PEER_LINKED, PEER_ROOT)

        directory.closed(PEER_LINKED)

        assertEquals(PEER_LINKED, directory.rootOf(PEER_LINKED))
        assertTrue(directory.isRetired(PEER_LINKED))
        assertEquals(emptyList<String>(), directory.linkedOf(PEER_ROOT))
        assertEquals(mapOf(PEER_ROOT to PEER_ROOT), directory.fanOut(listOf(PEER_ROOT)))
        // A retirement would refuse the next list that names the device
        assertNull(database.deviceDao().getDevice(PEER_LINKED)?.retiredAt)

        directory.listed(listOf(PEER_LINKED))

        assertEquals(PEER_ROOT, directory.rootOf(PEER_LINKED))
        assertFalse(directory.isRetired(PEER_LINKED))
    }

    @Test
    fun `a closed answer marks no root and no device of our own`() = runTest {
        device(OUR_DEVICE, OUR_ROOT, thisDevice = true)
        device(PEER_LINKED, OUR_ROOT)
        database.deviceDao().putList(DeviceListEntity(OUR_ROOT, own = true, version = 1, tag = "t", blob = ByteArray(1)))

        listOf(OUR_DEVICE, PEER_LINKED, PEER_ROOT).forEach { directory.closed(it) }

        listOf(OUR_DEVICE, PEER_LINKED, PEER_ROOT).forEach { assertFalse(it, directory.isRetired(it)) }
    }
}
