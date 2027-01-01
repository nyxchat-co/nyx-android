package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.MOVED_ROOT_SCOPE
import com.nyx.nyxchat.data.local.database.dao.NEW_MAILBOX_SCOPE
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.sync.deviceListBlob
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class NewMailboxWaitTest {

    private val direct = Executor { it.run() }
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(direct)
        .setTransactionExecutor(direct)
        .build()
    private val dao = database.deviceDao()
    private var maximum = true
    private val mode = object : MaxAnonymityMode {
        override fun isOn() = maximum

        override val isLevelChosen = true
    }
    private var now = 1_000L
    private val wait = NewMailboxWait({ dao }, mode, Random(1)) { now }

    @After
    fun tearDown() = database.close()

    private suspend fun until(did: String) = dao.revOf("$NEW_MAILBOX_SCOPE$did")

    @Test
    fun `a new mailbox writes nothing for hours after it is listed, and never first on a link-up nobody asked for`() = runTest {
        assertFalse("a mailbox from before", wait.holds("did:mb:old", asked = false))

        wait.made("did:mb:a")
        assertTrue("not listed yet", wait.holds("did:mb:a", asked = true))
        assertTrue(wait.holdsSealing("did:mb:a"))

        wait.listed("did:mb:a")
        val until = until("did:mb:a")!!
        assertTrue(until - now in NewMailboxWait.MIN_MS..NewMailboxWait.MIN_MS + NewMailboxWait.SPREAD_MS)
        now += 60_000
        wait.listed("did:mb:a")
        assertEquals("drawn once, and kept across restarts", until, until("did:mb:a"))

        now = until - 1
        assertTrue(wait.holds("did:mb:a", asked = true))
        assertEquals(emptySet<String>(), wait.over())
        now = until
        assertEquals("the sweep owes it a turn", setOf("did:mb:a"), wait.over())
        assertTrue(wait.holds("did:mb:a", asked = false))
        assertTrue("nothing is sealed until a link-up that may write first", wait.holdsSealing("did:mb:a"))
        assertFalse(wait.holds("did:mb:a", asked = true))
        assertNull(until("did:mb:a"))
        assertEquals(emptySet<String>(), wait.over())
        assertFalse(wait.holds("did:mb:a", asked = false))
    }

    @Test
    fun `a lower level ends every wait at once, and a clock set back does not stretch one`() = runTest {
        for (did in listOf("did:mb:a", "did:mb:b")) {
            wait.made(did)
            wait.listed(did)
        }

        now -= NewMailboxWait.MIN_MS + NewMailboxWait.SPREAD_MS
        assertFalse(wait.holds("did:mb:a", asked = true))

        maximum = false
        assertFalse(wait.holdsSealing("did:mb:b"))
        assertNull(until("did:mb:b"))
    }

    @Test
    fun `a mailbox asked for waits only for the list that names it, and is then owed its link`() = runTest {
        wait.asked("did:peer:none")
        assertNull("nothing is noted where nothing waits", until("did:peer:none"))

        wait.made("did:mb:a")
        wait.asked("did:mb:a")
        assertEquals(emptySet<String>(), wait.due().first())
        assertTrue(wait.holds("did:mb:a", asked = true))
        wait.listed("did:mb:a")
        assertEquals(setOf("did:mb:a"), wait.due().first())
        assertEquals(setOf("did:mb:a"), wait.over())
        assertFalse(wait.holds("did:mb:a", asked = true))
        assertEquals(emptySet<String>(), wait.due().first())

        // Asked for in the hours after a list named it
        wait.made("did:mb:b")
        wait.listed("did:mb:b")
        wait.asked("did:mb:b")
        assertEquals(setOf("did:mb:b"), wait.due().first())
    }

    @Test
    fun `the list that names a new DID starts its wait, and the notes of moved roots go with the last other device`() = runTest {
        val book = RoomDeviceBook(dao, mock(), wait)
        dao.putOwnDevice(OwnDeviceEntity("phone", "Phone", "android", main = true, linkOurDid = "did:peer:a", linkPeerDid = "did:peer:b"))
        dao.putOwnDevice(OwnDeviceEntity("desk", "Desk", "desktop", main = false, linkOurDid = "did:peer:c", linkPeerDid = "did:peer:d"))
        dao.putDevice(DeviceEntity("did:mb:a", "did:peer:root", ByteArray(32), thisDevice = true))
        book.holdNewMailbox("did:mb:a")

        book.putOwnList("did:peer:root", 1, "tag", deviceListBlob("did:peer:root", listOf("did:peer:other")))
        assertEquals("a list without it", NewMailboxWait.NOT_LISTED, until("did:mb:a"))
        book.putOwnList("did:peer:root", 2, "tag", deviceListBlob("did:peer:root", listOf("did:mb:a"), version = 2))
        assertTrue(until("did:mb:a")!! > now)

        dao.putRev(SyncRevEntity("${MOVED_ROOT_SCOPE}did:a did:b", 1))
        book.deleteOwnDevice("desk")
        assertEquals(1L, dao.revOf("${MOVED_ROOT_SCOPE}did:a did:b"))
        book.deleteOwnDevice("phone")
        assertNull(dao.revOf("${MOVED_ROOT_SCOPE}did:a did:b"))
    }

    @Test
    fun `only a mailbox made for a chat that no device row names is one to close`() = runTest {
        dao.putDevice(DeviceEntity("did:mb:named", "did:peer:root", ByteArray(32), thisDevice = true))
        val mailbox = MailboxEntity(did = "did:mb:left", conversation = "c1", wakeKey = "left", state = "ACTIVE")
        for (row in listOf(
            mailbox,
            mailbox.copy(did = "did:mb:named", wakeKey = "named"),
            mailbox.copy(did = "did:mb:pair", conversation = null, wakeKey = "pair"),
            mailbox.copy(did = "did:mb:closing", wakeKey = "closing", state = "CLOSING"),
        )) {
            database.mailboxDao().insert(row)
        }

        assertEquals(listOf("did:mb:left"), RoomDeviceBook(dao, mock(), wait).unnamedMailboxes())
    }

    @Test
    fun `the wait of a mailbox this device has no more goes`() = runTest {
        dao.putDevice(DeviceEntity("did:mb:a", "did:peer:root", ByteArray(32), thisDevice = true))
        wait.made("did:mb:a")
        wait.made("did:mb:gone")

        dao.removeMailboxWaitsOfGoneDids()

        assertEquals(NewMailboxWait.NOT_LISTED, until("did:mb:a"))
        assertNull(until("did:mb:gone"))
    }
}
