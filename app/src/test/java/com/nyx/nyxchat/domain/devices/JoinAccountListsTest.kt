package com.nyx.nyxchat.domain.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.devices.RoomDeviceBook
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.sync.SyncWire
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
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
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
    private var now = 0L
    private val marker = MemoryJoinMarker()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val confirmation: JoinConfirmation = mock()
    private val progress = JoinProgress(BackupWorkHold(), { now }, marker, scope)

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
        val book = RoomDeviceBook(database.deviceDao(), InlineTransactionRunner)
        val unfinished = UnfinishedJoin(book, transport, mock(), OwedUnlinks(book, transport), mock(), mock(), mock(), marker, mock(), mock(), confirmation)
        join = JoinAccountUseCase(env, transport, book, mock(), minter, signer, mock(), progress, rootMove, marker, confirmation, unfinished, { now }, BackupWorkHold(), scope)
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
    fun `a DID a newer list of its root no longer names is forgotten and closed, and one no list named yet is kept`() = runTest {
        val dao = database.deviceDao()
        join.onLists(OwnLists(listOf(OwnList(OLD, list(OLD, SIBLING))), emptyList()))
        assertEquals("its report has no answer yet", MINE, dao.thisDeviceOf(OLD))

        dao.putList(DeviceListEntity(OLD, own = true, version = 1, tag = "tag", blob = list(OLD, MINE)))
        join.onLists(OwnLists(listOf(OwnList(OLD, list(OLD, SIBLING, MINE))), emptyList()))
        assertEquals(MINE, dao.thisDeviceOf(OLD))
        verify(transport, never()).discardDeviceDid(any())

        dao.putList(DeviceListEntity(OLD, own = true, version = 1, tag = "tag", blob = list(OLD, MINE)))
        join.onLists(OwnLists(listOf(OwnList(OLD, list(OLD))), emptyList()))

        assertNull(dao.thisDeviceOf(OLD))
        verify(transport).discardDeviceDid(MINE)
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
    fun `a list that names the DID of this device under its root confirms the join, and no other list does`() = runTest {
        join.onLists(OwnLists(listOf(OwnList(OLD, list(OLD, SIBLING)), OwnList(NEW, list(NEW, SIBLING))), emptyList()))
        verify(confirmation, never()).onNamed()

        join.onLists(OwnLists(listOf(OwnList(OLD, list(OLD, SIBLING, MINE))), emptyList()))
        verify(confirmation).onNamed()
    }

    @Test
    fun `a new code retires the DID of the code it replaces`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("n1", "", "", main = true, linkOurDid = "did:peer:l1", linkPeerDid = ""))

        join.cancel()

        verify(transport).retire("did:peer:l1", "")
        assertNull(database.deviceDao().ownDeviceById("n1"))
    }

    @Test
    fun `a pair left behind is owed its word and stays until the mediator takes it, over a restart too`() = runTest {
        val dao = database.deviceDao()
        dao.putOwnDevice(OwnDeviceEntity("n1", "Phone", "", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:main"))
        marker.mark(JoinStage.PAIRED)
        whenever(transport.send(any(), any(), any(), any())).thenReturn(WireResult.UNCONFIRMED)

        join.cancel()

        assertNull(dao.ownDeviceById("n1"))
        assertNull(marker.stage())
        verify(transport, never()).retire(any(), any())

        whenever(transport.send(any(), any(), any(), any())).thenReturn(WireResult.ACKED)
        val book = RoomDeviceBook(dao, InlineTransactionRunner)
        OwedUnlinks(book, transport).run(null)

        verify(transport, times(2)).send(eq(SyncWire.TYPE), argThat { toString() == LinkItems.leftBody().toString() }, eq("did:peer:l1"), eq("did:peer:main"))
        verify(transport).retire("did:peer:l1", "did:peer:main")
        assertTrue(book.owedUnlinks().isEmpty())
    }

    @Test
    fun `a device that is linked, or never joined, is not touched by a code, a cancel or an unlink`() = runTest {
        val dao = database.deviceDao()
        dao.putOwnDevice(OwnDeviceEntity("n1", "Phone", "", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:main"))

        assertNull(join.showCode())
        join.cancel()
        assertFalse(join.resetBeforeDone())

        assertEquals("did:peer:main", dao.ownDeviceById("n1")!!.linkPeerDid)
        assertNull(marker.stage())
        verifyNoInteractions(transport)
    }
}
