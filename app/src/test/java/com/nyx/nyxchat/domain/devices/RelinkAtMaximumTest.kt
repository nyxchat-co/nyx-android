package com.nyx.nyxchat.domain.devices

import androidx.room.Room
import com.nyx.nyxchat.data.devices.RoomRelinkMarks
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
class RelinkAtMaximumTest {

    private lateinit var database: TestAppDatabase
    private val routes = FakeMediatorRouteRepository()
    private var isMain = true
    private var holdsUnmoved = false
    private var own = listOf<OwnDevice>()
    private val mailboxDids = setOf("did:mailbox")
    private val book: DeviceBook = mock()
    private val unlink: UnlinkDeviceUseCase = mock()
    private lateinit var marks: RoomRelinkMarks

    private fun device(id: String, ourLink: String = "did:peer:$id", name: String = "Tablet", main: Boolean = false) = OwnDevice(id, name, "android", main, ourLink, "did:peer:their-$id")

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        marks = RoomRelinkMarks { database.deviceDao() }
        whenever(book.isMain()).then { isMain }
        whenever(book.mainHoldsUnmoved()).then { holdsUnmoved }
        whenever(book.ownDevices()).then { own }
    }

    @After
    fun tearDown() = database.close()

    private fun relink(): RelinkAtMaximum {
        val mailboxes = MailboxHold(mailbox = { it in mailboxDids }) { false }
        return RelinkAtMaximum({ book }, { mailboxes }, MainPair({ book }, { mailboxes }), { marks }, routes, { unlink })
    }

    @Test
    fun `the main device names the devices whose pair is no mailbox, and a linked one says whether its own is`() = runTest {
        own = listOf(device("d1"), device("d2", ourLink = "did:mailbox"), device("d3", name = ""))
        assertEquals(RelinkNeed(listOf(device("d1"))), relink().need())

        isMain = false
        own = listOf(device("m", main = true))
        assertEquals("the main device has not said it keeps reports", RelinkNeed(thisDevice = true), relink().need())
        holdsUnmoved = true
        assertEquals(RelinkNeed(asksByChat = true, thisDevice = true), relink().need())
        own = listOf(device("m", ourLink = "did:mailbox", main = true))
        assertEquals(RelinkNeed(asksByChat = true), relink().need())
    }

    @Test
    fun `the question is for Maximum in force, once for each device`() = runTest {
        own = listOf(device("d1"), device("d10"), device("d2"))
        routes.startAt(PrivacyLevel.TOR)
        assertTrue(relink().unasked().isEmpty())

        routes.startAt(PrivacyLevel.MAXIMUM)
        routes.isLevelGuessed = true
        assertTrue(relink().unasked().isEmpty())

        routes.isLevelGuessed = false
        relink().keep(listOf("d1"))
        relink().owe(listOf("d2"))

        assertEquals(listOf(device("d10")), relink().unasked())
        // Kept is not gone: Linked devices still says so of it
        assertEquals(own, relink().atMaximum().devices)
    }

    @Test
    fun `what was said yes to is unlinked at Maximum only, and stays noted until it is`() = runTest {
        relink().owe(listOf("d1", "d10"))

        routes.startAt(PrivacyLevel.MAXIMUM)
        routes.isLevelGuessed = true
        relink().finish()
        verify(unlink, never()).invoke(any(), any())
        assertEquals(setOf("d1", "d10"), marks.owed())

        routes.isLevelGuessed = false
        whenever(unlink.invoke("d1")).thenThrow(IllegalStateException("not signed"))
        relink().finish()
        // The one that fails stays noted and does not hold up the other
        verifyBlocking(unlink) { invoke("d10") }
        assertEquals(setOf("d1"), marks.owed())

        // Below Maximum the raise it came with is gone, and so is the yes
        routes.startAt(PrivacyLevel.TOR)
        relink().finish()
        assertTrue(marks.owed().isEmpty())
    }

    @Test
    fun `nothing is unlinked while the raise to Maximum is not stored`() = runTest {
        relink().owe(listOf("d1"))
        routes.raiseUnstored = true
        routes.setPrivacyLevel(PrivacyLevel.MAXIMUM)

        relink().finish()
        verify(unlink, never()).invoke(any(), any())

        routes.raiseUnstored = false
        relink().finish()
        verifyBlocking(unlink) { invoke("d1") }
    }

    @Test
    fun `chats stay where they are while a device is to be unlinked or not yet asked about`() = runTest {
        own = listOf(device("d1"))
        routes.startAt(PrivacyLevel.MAXIMUM)
        assertTrue(relink().holdsMoves())

        relink().keep(listOf("d1"))
        assertFalse(relink().holdsMoves())

        relink().owe(listOf("d1"))
        assertTrue(relink().holdsMoves())
    }
}
