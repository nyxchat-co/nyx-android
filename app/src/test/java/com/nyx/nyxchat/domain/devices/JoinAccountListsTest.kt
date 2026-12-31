package com.nyx.nyxchat.domain.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.devices.RoomDeviceBook
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.control.WireResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class JoinAccountListsTest {

    private companion object {
        const val OLD = "did:peer:old-root"
        const val NEW = "did:peer:new-root"
        const val MINE = "did:peer:this-device"
        const val SIBLING = "did:peer:sibling"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var join: JoinAccountUseCase
    private val rootMove: LinkedRootMover = mock()
    private val env: LinkEnvironment = mock {
        on { deviceName() } doReturn "Tablet"
        on { platform() } doReturn "android"
    }
    private val transport: LinkTransport = mock()
    private val minter: DeviceMinter = mock()
    private val progress = JoinProgress(BackupWorkHold(), CoroutineScope(Dispatchers.Unconfined))

    private val signer = object : ListSigner {
        override suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>) = SignedList(ByteArray(1), "tag")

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
        database.deviceDao().putDevice(DeviceEntity(MINE, OLD, null, thisDevice = true))
        join = JoinAccountUseCase(env, transport, RoomDeviceBook(database.deviceDao(), InlineTransactionRunner), mock(), minter, signer, mock(), progress, rootMove, FakeHistoryArrival())
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun list(root: String, vararg devices: String): ByteArray {
        val rootBytes = root.toByteArray()
        val body = devices.map { it.toByteArray() }
        val size = 4 + 1 + 4 + 2 + rootBytes.size + 1 + body.sumOf { 2 + it.size + 32 } + 64
        val buffer = ByteBuffer.allocate(size).put("NYXD".toByteArray()).put(1).putInt(7).putShort(rootBytes.size.toShort()).put(rootBytes).put(devices.size.toByte())
        for (did in body) buffer.putShort(did.size.toShort()).put(did).put(ByteArray(32))
        return buffer.array()
    }

    @Test
    fun `a list of a new root that names this device moves the device to that root and keeps the list`() = runTest {
        val blob = list(NEW, SIBLING, MINE)

        join.onLists(OwnLists(listOf(OwnList(NEW, blob)), emptyList()))

        verify(rootMove).move(OLD, NEW)
        assertArrayEquals(blob, database.deviceDao().getList(NEW)!!.blob)
    }

    @Test
    fun `a list of the root the device speaks under already, or one that does not name it, moves nothing`() = runTest {
        join.onLists(OwnLists(listOf(OwnList(OLD, list(OLD, MINE)), OwnList(NEW, list(NEW, SIBLING))), emptyList()))

        verify(rootMove, never()).move(any(), any())
    }

    @Test
    fun `a DID whose report could not be queued is not kept, so the next pass mints and reports again`() = runTest {
        val book = RoomDeviceBook(database.deviceDao(), database.transactionRunner())

        assertTrue(runCatching { book.putThisDevice("did:peer:minted", NEW, null) { error("full") } }.isFailure)
        assertNull(book.thisDeviceDid(NEW))

        book.putThisDevice("did:peer:minted", NEW, null) {}
        assertEquals("did:peer:minted", book.thisDeviceDid(NEW))
    }

    @Test
    fun `a link frame after the code lapsed claims nothing and drops the waiting row`() = runTest {
        val dao = database.deviceDao()
        dao.putOwnDevice(OwnDeviceEntity("n1", "", "", main = true, linkOurDid = "did:peer:l1", linkPeerDid = ""))
        join.codeShownAt = 0L
        join.clock = { LinkCodec.VALIDITY_SECONDS * 1000 + 1 }

        join.onLink("did:peer:l1", "did:peer:stranger", LinkFrames.Link("n1", "Phone"))

        assertNull(dao.ownDeviceById("n1"))
    }

    @Test
    fun `a link frame inside the code window, down to its last second, joins`() = runTest {
        val dao = database.deviceDao()
        dao.putOwnDevice(OwnDeviceEntity("n1", "", "", main = true, linkOurDid = "did:peer:l1", linkPeerDid = ""))
        whenever(transport.send(any(), any(), any(), any())).thenReturn(WireResult.ACKED)
        join.codeShownAt = 0L
        join.clock = { LinkCodec.VALIDITY_SECONDS * 1000 }

        join.onLink("did:peer:l1", "did:peer:main", LinkFrames.Link("n1", "Phone"))

        val paired = dao.ownDeviceById("n1")!!
        assertEquals("did:peer:main", paired.linkPeerDid)
        assertEquals("Phone", paired.name)
    }

    @Test
    fun `a new code retires the DID of the code it replaces`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("n1", "", "", main = true, linkOurDid = "did:peer:l1", linkPeerDid = ""))

        join.cancel()

        verify(transport).retire("did:peer:l1", "")
        assertNull(database.deviceDao().ownDeviceById("n1"))
    }

    @Test
    fun `an unlink before the join is done resets the join and keeps the account, one after it does not`() = runTest {
        progress.set(JoinStep.RECEIVING)
        assertTrue(join.resetBeforeDone())
        assertEquals(JoinStep.FAILED, progress.step.value)

        progress.set(JoinStep.IDLE)
        assertFalse(join.resetBeforeDone())
    }
}
