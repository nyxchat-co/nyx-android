package com.nyx.nyxchat.data.gcall

import androidx.room.Room
import com.nyx.nyxchat.data.call.DirectoryCallDevices
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.devices.RingTokens
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetPeerEntity
import com.nyx.nyxchat.data.whistle.NoMailboxDids
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.concurrent.Executor

/** Which DIDs the seats of a call go by (`docs/protocols/group-calls.md`, "Seats"), over the tables both devices keep. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DeviceGroupCallSeatsTest {

    private companion object {
        const val OUR = "did:peer:our-root"
        const val DESKTOP = "did:peer:our-desktop"
        const val TABLET = "did:peer:our-tablet"
        const val BOB = "did:peer:bob-root"
        const val BOB_DESKTOP = "did:peer:bob-desktop"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var seats: DeviceGroupCallSeats

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.deviceDao().putDevice(DeviceEntity(BOB_DESKTOP, BOB, null))
        seats = DeviceGroupCallSeats(DeviceDirectory(database.deviceDao()), database.deviceDao(), database.ratchetDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** A linked device: it has its own DID under our root and knows its siblings only from the list of that root. */
    private suspend fun asDesktop() {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))
        database.deviceDao().putDevice(DeviceEntity(DESKTOP, OUR, null, thisDevice = true))
        database.deviceDao().putList(DeviceListEntity(OUR, own = true, version = 2, tag = "tag-2", blob = signedList(DESKTOP, TABLET)))
    }

    /** A signed list naming [devices], as far as its DIDs are read: header, root, count, then each DID and its identity key. */
    private fun signedList(vararg devices: String): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).run {
            write(ByteArray(9))
            writeShort(OUR.length)
            writeBytes(OUR)
            writeByte(devices.size)
            devices.forEach {
                writeShort(it.length)
                writeBytes(it)
                write(ByteArray(32))
            }
        }
    }.toByteArray()

    @Test
    fun `the main device sits under the root and a linked one under its own DID, or nowhere while it has none`() = runTest {
        assertEquals(OUR, seats.ours(OUR))

        asDesktop()

        assertEquals(DESKTOP, seats.ours(OUR))
        assertEquals(null, seats.ours("did:peer:a-group-it-has-no-DID-in"))
    }

    @Test
    fun `a new mailbox that writes nothing yet is no seat`() = runTest {
        asDesktop()
        var held = true
        val waits: NewMailboxWait = mock { onBlocking { holdsSealing(DESKTOP) } doAnswer { held } }
        val seats = DeviceGroupCallSeats(DeviceDirectory(database.deviceDao()), database.deviceDao(), database.ratchetDao(), dagger.Lazy { waits })

        assertNull(seats.ours(OUR))
        held = false
        assertEquals(DESKTOP, seats.ours(OUR))
    }

    @Test
    fun `at Maximum a linked device has a seat only under a mailbox of its own`() = runTest {
        var maximum = true
        var mailbox = false
        val directory = DeviceDirectory(database.deviceDao())
        val mode = object : MaxAnonymityMode {
            override fun isOn() = maximum
            override val isLevelChosen = true
        }
        val mailboxes = object : MailboxDids by NoMailboxDids {
            override suspend fun isMailbox(did: String) = mailbox && did == DESKTOP
        }
        val calls = DirectoryCallDevices(directory, mock<RingTokens>(), mode, dagger.Lazy { mailboxes }, dagger.Lazy { mock<MainDeviceLevel>() })
        val seats = DeviceGroupCallSeats(directory, database.deviceDao(), database.ratchetDao(), calls = dagger.Lazy { calls })
        assertEquals("the main device", OUR, seats.ours(OUR))

        asDesktop()
        assertNull(seats.ours(OUR))
        assertEquals("a call that is on keeps its seat", DESKTOP, seats.standing(OUR))
        mailbox = true
        assertEquals(DESKTOP, seats.ours(OUR))
        mailbox = false
        maximum = false
        assertEquals(DESKTOP, seats.ours(OUR))
    }

    @Test
    fun `members sit under their roots and listed devices, and our other devices are the root and the siblings of the list`() = runTest {
        asDesktop()

        assertEquals(mapOf(BOB to BOB, BOB_DESKTOP to BOB), seats.of(listOf(BOB)))
        assertEquals(setOf(OUR, TABLET), seats.siblings(OUR, DESKTOP))
    }

    @Test
    fun `the pinned keys are read for our own seat`() = runTest {
        database.ratchetDao().putPeer(RatchetPeerEntity(OUR, BOB, byteArrayOf(1, 2, 3), lastInitTime = 0, initSentAt = 0))

        assertEquals(setOf(BOB), seats.changes(OUR).first().keys)
        assertEquals(emptySet<String>(), seats.changes(DESKTOP).first().keys)
    }
}
