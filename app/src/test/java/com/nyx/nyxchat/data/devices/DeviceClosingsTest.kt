package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.RecordingWire
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.devices.DeviceKeys
import com.nyx.nyxchat.domain.devices.DidClosings
import com.nyx.nyxchat.domain.devices.FakeCloser
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** The main device's store of the closings of a linked device. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DeviceClosingsTest {

    private lateinit var database: TestAppDatabase
    private lateinit var closings: DeviceClosings
    private var now = 1_000_000_000L
    private val linked = OwnDeviceEntity("d1", "Desk", "desktop", main = false, linkOurDid = "did:peer:our-link", linkPeerDid = "did:peer:their-link")

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val dao = database.deviceDao()
        dao.putOwnDevice(linked)
        dao.putDevice(DeviceEntity("did:peer:device", "did:peer:root", null, ownerDeviceId = "d1"))
        dao.putDevice(DeviceEntity("did:peer:of-another", "did:peer:root", null, ownerDeviceId = "d2"))
        val outbox = SyncOutbox(dao, DeviceDirectory(dao), RecordingStore(), RecordingWire()) { now }
        val mediator: MediatorDidRepository = mock { onBlocking { getOwnMediatorDid() } doReturn "did:peer:main" }
        val clock: StorageClock = mock { on { nowMillis() } doAnswer { now } }
        closings = DeviceClosings(dao, FakeCloser(), { outbox }, mediator, clock)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun asked() = database.deviceDao().syncItemsOf("d1").count { LinkItems.CLOSINGS_WANT in it.item }

    @Test
    fun `a closing is kept only for a DID that is the sending device's, with the socket that presents it`() = runTest {
        val rows = listOf("did:peer:device", "did:peer:of-another", "did:peer:unknown").map { FakeCloser.of(it) } + "not a closing".encodeToByteArray()

        closings.take(linked, DidClosings(FakeCloser.of("did:peer:desk-account"), FakeCloser.of("did:peer:some-other-link"), rows))
        closings.take(linked, DidClosings(null, FakeCloser.of("did:peer:their-link"), emptyList()))

        assertEquals(
            listOf(
                Triple("did:peer:desk-account", "did:peer:main", true),
                Triple("did:peer:device", "did:peer:root", false),
                Triple("did:peer:their-link", "did:peer:our-link", false),
            ),
            closings.of("d1").map { Triple(it.did, it.via, it.account) },
        )
        assertEquals(listOf("did:peer:their-link"), closings.of("d1").filter { it.link }.map { it.did })
        // None is owed while the device is on the account
        assertEquals(emptyList<Any>(), closings.owed())
    }

    @Test
    fun `the account's closing is one for a device, of a DID that is nothing else, and gives way to a report`() = runTest {
        suspend fun account(did: String) = closings.take(linked, DidClosings(FakeCloser.of(did), null, emptyList()))
        account("did:peer:of-another")
        account("did:peer:their-link")
        assertEquals(emptyList<Any>(), closings.of("d1"))
        account("did:peer:fresh")
        account("did:peer:second")
        assertEquals(listOf("did:peer:fresh" to true), closings.of("d1").map { it.did to it.account })

        closings.keep("d1", "did:peer:root", DeviceKeys("did:peer:root", "did:peer:fresh", ByteArray(32), emptyList(), FakeCloser.of("did:peer:fresh")))

        assertEquals(listOf(Triple("did:peer:fresh", "did:peer:root", false)), closings.of("d1").map { Triple(it.did, it.via, it.account) })
    }

    @Test
    fun `a device whose closings are missing is asked for them once a day`() = runTest {
        closings.ask()
        database.deviceDao().syncItemsOf("d1").forEach { database.deviceDao().removeSyncItem(it.id) }
        now += 60_000
        closings.ask()
        assertEquals(0, asked())

        now += 24L * 60 * 60 * 1000
        closings.ask()
        assertEquals(1, asked())

        database.deviceDao().syncItemsOf("d1").forEach { database.deviceDao().removeSyncItem(it.id) }
        val all = DidClosings(FakeCloser.of("did:peer:desk-account"), FakeCloser.of("did:peer:their-link"), listOf(FakeCloser.of("did:peer:device")))
        closings.take(linked, all)
        now += 25L * 60 * 60 * 1000
        closings.ask()
        assertEquals(0, asked())
    }
}
