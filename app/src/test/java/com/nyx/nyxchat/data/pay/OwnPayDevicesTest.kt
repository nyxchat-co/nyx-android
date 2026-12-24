package com.nyx.nyxchat.data.pay

import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.RecordingWire
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.pay.TokenItems
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OwnPayDevicesTest {

    @Test
    fun `tokens that could not be queued for the linked device stay in the wallet`() = runTest {
        val direct = Executor { it.run() }
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val dao = spy(database.deviceDao())
        doAnswer { throw SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)") }.whenever(dao).enqueueSync(any())
        dao.putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))
        val directory = DeviceDirectory(dao)
        val devices = OwnPayDevices(dao, directory, { SyncOutbox(dao, directory, RecordingStore(), RecordingWire()) { 1L } }, database.transactionRunner())
        val wallet = RoomPayWallet(database.payDao())
        wallet.addTokens(EPOCH, listOf(ByteArray(32) { 1 }, ByteArray(32) { 2 }))

        val sent = runCatching { devices.send("d1") { TokenItems.items(EPOCH, wallet.takeFree(EPOCH, 2)) } }

        assertTrue(sent.isFailure)
        assertEquals(2, wallet.freeCount(EPOCH))
        database.close()
    }

    private companion object {
        const val EPOCH = "2026-12"
    }
}
