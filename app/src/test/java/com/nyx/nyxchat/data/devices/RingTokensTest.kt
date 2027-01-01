package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RingToken
import com.nyx.nyxchat.domain.sync.SyncItem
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uniffi.navia_core.DidCommException
import java.util.concurrent.Executor

/** The call ring tokens of a multi-device account (protocol 7.7, `ring`): only the main device derives them, a linked device keeps what it is given. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RingTokensTest {

    private lateinit var database: TestAppDatabase
    private lateinit var directory: DeviceDirectory

    private val stored = HashMap<String, ByteArray>()
    private val store = object : RingTokenStore {
        override suspend fun get(callee: String) = stored[callee]

        override suspend fun put(callee: String, token: ByteArray) {
            stored[callee] = token
        }
    }
    private val queued = mutableListOf<SyncItem>()
    private val queuedFor = mutableListOf<Pair<String, List<SyncItem>>>()

    private fun tokens(failFor: Set<String> = emptySet()) = RingTokens(
        store,
        directory,
        { root, callee ->
            check(callee !in failFor) { "no key" }
            "$root>$callee".toByteArray().copyOf(RingToken.BYTES)
        },
        { _, item -> queued += item },
        { id, items -> queuedFor += id to items },
    )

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

    private fun calleesOf(items: List<SyncItem>) = items.map { requireNotNull(LinkItems.parseRing(it as SyncItem.Other)).callee }

    @Test
    fun `the main device hands the token of each callee device to the linked devices, and skips a callee it cannot derive one for`() = runTest {
        tokens(failFor = setOf("did:peer:2.EzBroken")).give("did:peer:2.EzRoot", listOf("did:peer:2.EzA", "did:peer:2.EzBroken", "did:peer:2.EzB"))

        assertEquals(listOf("did:peer:2.EzA", "did:peer:2.EzB"), calleesOf(queued))
    }

    @Test
    fun `a new device is handed the tokens of every callee device, to it alone`() = runTest {
        tokens().giveTo("own-1", "did:peer:2.EzRoot", listOf("did:peer:2.EzA"))

        assertEquals(listOf("own-1"), queuedFor.map { it.first })
        assertEquals(listOf("did:peer:2.EzA"), calleesOf(queuedFor.single().second))
        assertEquals(emptyList<SyncItem>(), queued)
    }

    @Test
    fun `a token that storage failed under is told apart from one the keys cannot make, and the others are queued either way`() = runTest {
        fun failing(failure: Exception) = RingTokens(
            store,
            directory,
            { _, callee -> if (callee == "did:peer:2.EzBroken") throw failure else ByteArray(RingToken.BYTES) },
            { _, item -> queued += item },
            { id, items -> queuedFor += id to items },
        )
        val callees = listOf("did:peer:2.EzA", "did:peer:2.EzBroken")

        assertFalse(failing(DidCommException.DatabaseException("locked")).giveTo("own-1", "did:peer:2.EzRoot", callees))
        assertTrue(failing(DidCommException.PackingException("no key")).giveTo("own-1", "did:peer:2.EzRoot", callees))

        assertEquals(listOf(listOf("did:peer:2.EzA"), listOf("did:peer:2.EzA")), queuedFor.map { calleesOf(it.second) })
    }

    @Test
    fun `tokens a closing Navia cannot derive are not passed over`() = runTest {
        val closing = RingTokens(store, directory, { _, _ -> throw NaviaClosedException() }, { _, item -> queued += item }, { id, items -> queuedFor += id to items })

        assertTrue(runCatching { closing.give("did:peer:2.EzRoot", listOf("did:peer:2.EzA")) }.exceptionOrNull() is NaviaClosedException)
    }

    @Test
    fun `a linked device derives and hands over nothing`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("main", "Phone", "android", main = true, linkOurDid = "l1", linkPeerDid = "l2"))

        tokens().give("did:peer:2.EzRoot", listOf("did:peer:2.EzA"))
        tokens().giveTo("own-1", "did:peer:2.EzRoot", listOf("did:peer:2.EzA"))

        assertEquals(emptyList<SyncItem>(), queued)
        assertEquals(emptyList<Pair<String, List<SyncItem>>>(), queuedFor)
    }

    @Test
    fun `a linked device keeps a ring token it is given and has none for a callee it was not given one for`() = runTest {
        val token = ByteArray(RingToken.BYTES) { 7 }

        tokens().take(requireNotNull(LinkItems.parseRing(LinkItems.ring(RingToken("did:peer:2.EzA", token)))))

        assertArrayEquals(token, tokens().given("did:peer:2.EzA"))
        assertNull(tokens().given("did:peer:2.EzOther"))
    }

    @Test
    fun `a ring item whose token is not 32 bytes is not read`() {
        val short = SyncItem.Other("ring", """{"t":"ring","callee":"did:peer:2.EzA","token":"AAAA"}""")

        assertNull(LinkItems.parseRing(short))
    }
}
