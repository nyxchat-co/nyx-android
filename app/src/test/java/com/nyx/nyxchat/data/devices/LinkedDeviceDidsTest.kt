package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.PendingUnlinkEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkedDeviceDidsTest {

    private lateinit var database: TestAppDatabase
    private lateinit var dids: RoomDeviceReceiveDids

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        dids = RoomDeviceReceiveDids(database.deviceDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `the main device receives on its roots and on the link DID of each linked device`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:link-a", linkPeerDid = "did:peer:link-b"))

        assertEquals(listOf("did:peer:root1", "did:peer:root2"), dids.speakingAs(listOf("did:peer:root1", "did:peer:root2")))
        assertEquals(listOf("did:peer:link-a"), dids.linkDids())
    }

    @Test
    fun `the link DID of a removed device whose unlink is still owed stays held`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:link-a", linkPeerDid = "did:peer:link-b"))
        database.deviceDao().putPendingUnlink(PendingUnlinkEntity("d2", "did:peer:owed-a", "did:peer:owed-b"))

        assertEquals(listOf("did:peer:link-a", "did:peer:owed-a"), dids.linkDids())
    }

    @Test
    fun `a linked device receives on its own DID of each root and skips a root it has none for`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = true, linkOurDid = "did:peer:link-a", linkPeerDid = "did:peer:link-b"))
        database.deviceDao().putDevice(DeviceEntity("did:peer:mine1", "did:peer:root1", ByteArray(32), thisDevice = true))

        assertEquals(listOf("did:peer:mine1"), dids.speakingAs(listOf("did:peer:root1", "did:peer:root2")))
    }
}
