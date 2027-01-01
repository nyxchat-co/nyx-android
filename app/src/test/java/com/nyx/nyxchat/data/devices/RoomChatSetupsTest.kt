package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ASKED_SCOPE
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.MAIN_HOLDS_SCOPE
import com.nyx.nyxchat.data.local.database.dao.MOVED_ROOT_SCOPE
import com.nyx.nyxchat.data.local.database.dao.NEW_CHAT_SCOPE
import com.nyx.nyxchat.data.local.database.dao.NEW_MAILBOX_SCOPE
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.sync.deviceListBlob
import com.nyx.nyxchat.data.whistle.NoMailboxDids
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.devices.DeviceMinter
import com.nyx.nyxchat.domain.devices.MainPair
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RoomChatSetupsTest {

    private val direct = Executor { it.run() }
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(direct)
        .setTransactionExecutor(direct)
        .build()
    private val level = MutableStateFlow(PrivacyLevel.MAXIMUM)
    private val routes: MediatorRouteRepository = mock { on { privacyLevel } doReturn level }

    private val mailboxDids = mutableSetOf<String>()
    private val mailboxes = object : MailboxDids by NoMailboxDids {
        override suspend fun isMailbox(did: String) = did in mailboxDids
    }

    private var isPairMailbox = true
    private val mainPair: MainPair = mock { onBlocking { isMailbox() } doAnswer { isPairMailbox } }
    private val minter: DeviceMinter = mock()
    private var now = 1_000_000L

    private val waits = NewMailboxWait(
        { database.deviceDao() },
        object : MaxAnonymityMode {
            override fun isOn() = true

            override val isLevelChosen = true
        },
    ) { now }

    private fun setups(dispatcher: CoroutineDispatcher = Dispatchers.Unconfined, dao: DeviceDao = database.deviceDao(), session: CoroutineScope = CoroutineScope(Dispatchers.Unconfined)) = RoomChatSetups(dao, routes, { mailboxes }, { mainPair }, { minter }, { waits }, session, { now }, dispatcher)

    @After
    fun tearDown() = database.close()

    private suspend fun chat(id: String) {
        val me = Participant("did:peer:our-$id", "me", null, ParticipantRole.MEMBER, 1, true)
        val them = Participant("did:peer:their-$id", "them", null, ParticipantRole.MEMBER, 1, false)
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(Conversation(id, id, listOf(me, them), null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null)),
        )
    }

    private suspend fun of(id: String) = setups().observe(id).first()

    private suspend fun notReady() = setups().observeNotReady().first()

    private suspend fun noCall() = setups().observeNoCall().first()

    private suspend fun linked(holds: Boolean = true) {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("phone", "Phone", "android", main = true, linkOurDid = "did:peer:a", linkPeerDid = "did:peer:b"))
        if (holds) database.deviceDao().putRev(SyncRevEntity(MAIN_HOLDS_SCOPE, 1))
    }

    private suspend fun made(root: String, did: String) = database.deviceDao().putDevice(DeviceEntity(did, root, ByteArray(32), thisDevice = true))

    private suspend fun listed(root: String, vararg dids: String) = database.deviceDao().putList(DeviceListEntity(root, own = true, version = 1, tag = "t", blob = deviceListBlob(root, dids.toList())))

    private suspend fun group(id: String, ourDid: String) {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(Conversation(id, id, emptyList(), null, 0, false, 0L, 0L, ConversationType.GROUP, ConversationStatus.ACTIVE, null)),
        )
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = id, groupDid = ourDid, displayName = "me", isSelf = true, addedAt = 1))
    }

    @Test
    fun `a linked device at Maximum cannot write in a chat until the main device's list names its DID there`() = runTest {
        chat("old")
        chat("new")
        group("g", "did:peer:2.Ez=our-g")
        database.deviceDao().putRev(SyncRevEntity("${NEW_CHAT_SCOPE}new", 1))
        assertEquals("the main device", null, of("old"))
        assertEquals("the main device", emptySet<String>(), notReady())

        linked()
        assertEquals(ChatSetup.NOT_SET_UP, of("old"))
        assertEquals(ChatSetup.BEING_SET_UP, of("new"))
        assertEquals("a chat that is not there", null, of("none"))
        assertEquals(setOf("old", "new", "g"), notReady())

        level.value = PrivacyLevel.TOR
        assertEquals("below Maximum", null, of("old"))

        level.value = PrivacyLevel.MAXIMUM
        made("did:peer:our-new", "did:peer:mine")
        made("did:peer:our-old", "did:peer:mine-old")
        assertEquals("the address was made, and no list names it", ChatSetup.BEING_SET_UP, of("new"))
        assertEquals("an old chat too, once it has one", ChatSetup.BEING_SET_UP, of("old"))

        listed("did:peer:our-new", "did:peer:mine")
        made("did:peer:2.Ez=our-g", "did:peer:mine-g")
        listed("did:peer:2.Ez=our-g", "did:peer:mine-g")
        assertEquals(null, of("new"))
        assertEquals(setOf("old"), notReady())
    }

    @Test
    fun `the line stays while nothing is sealed from a new mailbox, its hours over or not, and goes with its wait`() = runTest {
        chat("c")
        linked()
        made("did:peer:our-c", "did:peer:mine")
        listed("did:peer:our-c", "did:peer:mine")
        // Over long ago: only the first link-up that may write drops it
        database.deviceDao().putRev(SyncRevEntity("${NEW_MAILBOX_SCOPE}did:peer:mine", 1))
        val seen = mutableListOf<ChatSetup?>()
        backgroundScope.launch { setups(UnconfinedTestDispatcher(testScheduler)).observe("c").collect { seen += it } }
        runCurrent()
        assertEquals(listOf<ChatSetup?>(ChatSetup.BEING_SET_UP), seen)

        database.deviceDao().dropRev("${NEW_MAILBOX_SCOPE}did:peer:mine")
        runCurrent()
        assertEquals(listOf(ChatSetup.BEING_SET_UP, null), seen)
    }

    @Test
    fun `where the link pair is no mailbox nothing is being set up and nothing is offered`() = runTest {
        chat("new")
        linked()
        database.deviceDao().putRev(SyncRevEntity("${NEW_CHAT_SCOPE}new", 1))
        assertTrue(setups().offersAsk())
        assertEquals(ChatSetup.BEING_SET_UP, of("new"))

        isPairMailbox = false

        assertFalse(setups().offersAsk())
        assertEquals(ChatSetup.NOT_SET_UP, of("new"))

        isPairMailbox = true
        level.value = PrivacyLevel.TOR
        assertFalse("below Maximum there is nothing to ask for", setups().offersAsk())
    }

    @Test
    fun `nothing is asked for until the main device has said it keeps reports`() = runTest {
        chat("c")
        linked(holds = false)

        assertFalse(setups().offersAsk())
        assertFalse(setups().ask("c"))
        assertEquals("the chat says what it said", ChatSetup.NOT_SET_UP, of("c"))
        verify(minter, times(0)).ask(any(), any())

        database.deviceDao().putRev(SyncRevEntity(MAIN_HOLDS_SCOPE, 1))
        assertTrue(setups().offersAsk())
    }

    @Test
    fun `an ask ends the first hours of the mailbox, and the chat says it is being set up before it asks for the phone`() = runTest {
        chat("c")
        linked()
        made("did:peer:our-c", "did:peer:mine")
        database.deviceDao().putRev(SyncRevEntity("${NEW_MAILBOX_SCOPE}did:peer:mine", Long.MAX_VALUE))
        whenever(minter.ask(eq("c"), any())).doSuspendableAnswer { call ->
            call.getArgument<suspend (String) -> Unit>(1).invoke("did:peer:mine")
            true
        }
        val seen = mutableListOf<ChatSetup?>()
        backgroundScope.launch { setups(UnconfinedTestDispatcher(testScheduler)).observe("c").collect { seen += it } }
        runCurrent()

        assertTrue(setups().ask("c"))
        runCurrent()

        assertEquals("no hours left: it is owed its link", setOf("did:peer:mine"), waits.due().first())
        assertEquals(listOf(ChatSetup.BEING_SET_UP, ChatSetup.SETTING_UP), seen)
        advanceTimeBy(RoomChatSetups.ANSWER_WITHIN_MS + 1)
        runCurrent()
        assertEquals(ChatSetup.WAITING_FOR_MAIN, seen.last())

        // Read again later: the wait for an answer is over
        now += RoomChatSetups.ANSWER_WITHIN_MS
        assertEquals(ChatSetup.WAITING_FOR_MAIN, of("c"))

        listed("did:peer:our-c", "did:peer:mine")
        assertFalse("the link-up that drops the wait", waits.holds("did:peer:mine", asked = true))
        runCurrent()
        assertEquals(null, seen.last())
    }

    @Test
    fun `an ask goes on when the screen that made it is left, shows from the tap on, and is one at a time`() = runTest {
        chat("c")
        linked()
        made("did:peer:our-c", "did:peer:mine")
        database.deviceDao().putRev(SyncRevEntity("${NEW_MAILBOX_SCOPE}did:peer:mine", NewMailboxWait.NOT_LISTED))
        val mint = CompletableDeferred<Unit>()
        whenever(minter.ask(eq("c"), any())).doSuspendableAnswer { call ->
            mint.await()
            call.getArgument<suspend (String) -> Unit>(1).invoke("did:peer:mine")
            true
        }
        val session = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val setups = setups(UnconfinedTestDispatcher(testScheduler), session = session)
        val seen = mutableListOf<ChatSetup?>()
        backgroundScope.launch { setups.observe("c").collect { seen += it } }
        runCurrent()

        val screen = launch { setups.ask("c") }
        runCurrent()
        assertEquals("while the address is still being made", ChatSetup.SETTING_UP, seen.last())
        assertTrue(setups.ask("c"))
        screen.cancel()
        runCurrent()
        mint.complete(Unit)
        runCurrent()

        verify(minter, times(1)).ask(eq("c"), any())
        assertEquals(NewMailboxWait.ASKED, database.deviceDao().revOf("${NEW_MAILBOX_SCOPE}did:peer:mine"))
        assertNotNull(database.deviceDao().revOf("${ASKED_SCOPE}did:peer:mine"))
        assertEquals(ChatSetup.SETTING_UP, seen.last())
        session.cancel()
    }

    @Test
    fun `that a chat was explained and that it was offered are kept apart, each until the chat is gone`() = runTest {
        chat("kept")
        for (id in listOf("kept", "gone")) {
            for (offer in listOf(false, true)) {
                assertFalse("$id $offer", setups().isShown(id, offer))
                setups().shown(id, offer)
                assertTrue("$id $offer", setups().isShown(id, offer))
            }
        }

        database.deviceDao().removeMarksOfGoneChats()

        for (offer in listOf(false, true)) {
            assertTrue("$offer", setups().isShown("kept", offer))
            assertFalse("$offer", setups().isShown("gone", offer))
        }
    }

    @Test
    fun `below Maximum only a chat whose mailbox no list names yet keeps the line, until a list names it`() = runTest {
        chat("mail")
        chat("plain")
        chat("none")
        linked()
        made("did:peer:our-mail", "did:peer:mine-mail")
        made("did:peer:our-plain", "did:peer:mine-plain")
        mailboxDids += "did:peer:mine-mail"
        database.deviceDao().putRev(SyncRevEntity("${NEW_MAILBOX_SCOPE}did:peer:mine-mail", 0))
        level.value = PrivacyLevel.STANDARD

        assertEquals(setOf("mail"), notReady())
        assertEquals(ChatSetup.BEING_SET_UP, of("mail"))

        listed("did:peer:our-mail", "did:peer:mine-mail")
        assertEquals("at once, whatever is left of its wait", null, of("mail"))
        assertEquals(emptySet<String>(), notReady())
    }

    @Test
    fun `at Maximum a chat a linked device speaks in from no mailbox takes messages and no call`() = runTest {
        chat("c")
        made("did:peer:our-c", "did:peer:mine")
        listed("did:peer:our-c", "did:peer:mine")
        assertEquals("the main device", emptySet<String>(), noCall())

        linked()
        assertEquals(emptySet<String>(), notReady())
        assertEquals(setOf("c"), noCall())

        level.value = PrivacyLevel.TOR
        assertEquals("below Maximum", emptySet<String>(), noCall())

        level.value = PrivacyLevel.MAXIMUM
        mailboxDids += "did:peer:mine"
        assertEquals(emptySet<String>(), noCall())
    }

    @Test
    fun `the chats are read only on a linked device`() = runTest {
        for ((level, linked, reads) in listOf(Triple(PrivacyLevel.STANDARD, false, 0), Triple(PrivacyLevel.STANDARD, true, 1), Triple(PrivacyLevel.MAXIMUM, false, 0), Triple(PrivacyLevel.MAXIMUM, true, 1))) {
            this@RoomChatSetupsTest.level.value = level
            val dao: DeviceDao = mock {
                on { observeIsLinked() } doReturn flowOf(linked)
                on { observeChatSetups() } doReturn flowOf(emptyList())
            }

            assertEquals(null, setups(dao = dao).observe("c").first())

            verify(dao, times(reads)).observeChatSetups()
        }
    }

    @Test
    fun `a read that fails leaves the composer closed on a linked device at Maximum`() = runTest {
        val dao: DeviceDao = mock {
            on { observeIsLinked() } doReturn flowOf(true)
            on { observeChatSetups() } doReturn flow { throw IllegalStateException("read") }
        }

        assertEquals(ChatSetup.NOT_SET_UP, setups(dao = dao).observe("c").first())
    }

    @Test
    fun `the mark of a new chat goes with the chat`() = runTest {
        chat("kept")
        database.deviceDao().putRev(SyncRevEntity("${NEW_CHAT_SCOPE}kept", 1))
        database.deviceDao().putRev(SyncRevEntity("${NEW_CHAT_SCOPE}gone", 1))

        database.deviceDao().removeMarksOfGoneChats()

        assertEquals(1L, database.deviceDao().revOf("${NEW_CHAT_SCOPE}kept"))
        assertEquals(null, database.deviceDao().revOf("${NEW_CHAT_SCOPE}gone"))
    }

    @Test
    fun `the note of a moved root goes with the chat it leads to`() = runTest {
        chat("kept")
        val dao = database.deviceDao()
        val notes = listOf("did:a did:b", "did:b did:peer:our-kept", "did:c did:d", "did:d did:gone")
        notes.forEach { dao.putRev(SyncRevEntity("$MOVED_ROOT_SCOPE$it", 1)) }

        // One link of a chain at a time, from its end
        repeat(2) { dao.removeMovedRootsOfGoneChats() }

        assertEquals(listOf(true, true, false, false), notes.map { dao.revOf("$MOVED_ROOT_SCOPE$it") != null })
    }
}
