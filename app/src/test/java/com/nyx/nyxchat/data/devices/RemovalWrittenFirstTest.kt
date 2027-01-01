package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceClosingEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.LinkTransport
import com.nyx.nyxchat.domain.devices.OwedCloses
import com.nyx.nyxchat.domain.devices.OwedUnlinks
import com.nyx.nyxchat.domain.devices.UnlinkDeviceUseCase
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** A removal is on disk before anything of it is sent ([UnlinkDeviceUseCase]). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RemovalWrittenFirstTest {

    private var database = open()

    @After
    fun tearDown() {
        database.close()
    }

    private fun open(): TestAppDatabase {
        val direct = Executor { it.run() }
        return Room.databaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java, "removal.db")
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
    }

    /** What a process that starts again finds. */
    private fun reopen() {
        database.close()
        database = open()
    }

    private suspend fun linkDevice() {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Tablet", "android", main = false, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))
        database.deviceDao().putDevice(DeviceEntity("did:peer:its", "did:peer:our-root", ByteArray(32), ownerDeviceId = "d1"))
        database.deviceDao().putClosing(DeviceClosingEntity("did:peer:its", "d1", "did:peer:our-root", ByteArray(64), account = false))
    }

    private fun book() = RoomDeviceBook(database.deviceDao(), database.transactionRunner())

    private fun unlinking(transport: LinkTransport): UnlinkDeviceUseCase {
        val dao = database.deviceDao()
        val outbox = SyncOutbox(dao, DeviceDirectory(dao), mock(), mock()) { 1L }
        val lists = OwnDeviceLists(dao, mock(), mock(), database.messageControlOutboxDao(), outbox, mock(), { false }, { 5L }, transaction = database.transactionRunner())
        val mode = object : MaxAnonymityMode {
            override fun isOn() = false
            override val isLevelChosen = true
        }
        val closes = OwedCloses(DeviceClosings(dao, mock(), { outbox }, mock(), mock()), mock(), MailboxHold.None, mode, { 7L }, { 1L })
        val book = book()
        return UnlinkDeviceUseCase(book, ListsDeviceWithdrawal({ lists }, { database.transactionRunner() }), OwedUnlinks(book, transport), transport, mock(), closes, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)) { mock() }
    }

    private fun transport(send: () -> WireResult): LinkTransport = mock { onBlocking { send(any(), any(), any(), any()) } doSuspendableAnswer { send() } }

    @Test
    fun `whatever happens to the send, the removal is stored and the unlink goes at a later connect`() = runTest {
        val ends = listOf<Pair<String, () -> WireResult>>(
            "the process ended" to { throw IllegalStateException("ended") },
            "it was not taken" to { WireResult.HELD },
        )
        for ((name, send) in ends) {
            linkDevice()

            runCatching { unlinking(transport(send))("d1") }
            reopen()

            assertEquals(name, emptyList<OwnDeviceEntity>(), database.deviceDao().ownDevices())
            assertNotNull(name, database.deviceDao().getDevice("did:peer:its")?.retiredAt)
            assertNotNull(name, database.deviceDao().closingsOfOwingDevices().single().owedAt)
            assertEquals(name, listOf("d1"), book().owedUnlinks().map { it.id })
            val transport = transport { WireResult.ACKED }
            OwedUnlinks(book(), transport).run(null)
            verify(transport, times(1)).send(any(), any(), any(), any())
            assertEquals(name, emptyList<Any>(), book().owedUnlinks())
        }
    }

    @Test
    fun `a removal that cannot be stored whole leaves the device as it was, and sends nothing`() = runTest {
        linkDevice()
        // The closings are written after the lists
        database.openHelper.writableDatabase.execSQL("CREATE TRIGGER no_room BEFORE UPDATE ON device_closings BEGIN SELECT RAISE(ABORT, 'no room'); END")
        val transport = transport { WireResult.ACKED }

        runCatching { unlinking(transport)("d1") }
        reopen()

        assertEquals(listOf("d1"), database.deviceDao().ownDevices().map { it.id })
        assertNull(database.deviceDao().getDevice("did:peer:its")?.retiredAt)
        assertEquals(emptyList<Any>(), book().owedUnlinks())
        verifyNoInteractions(transport)
    }
}
