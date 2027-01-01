package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.MailboxRegistry
import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.rebind.ChatMove
import com.nyx.nyxchat.domain.rebind.RebindLists
import com.nyx.nyxchat.domain.rebind.RebindProgress
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.ReceiveDidSource
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class DidRebindSenderTest {

    private val conversationDao: ConversationDao = mock()
    private val messageDao: MessageDao = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val naviaManager: NaviaManager = mock()
    private val receiveDids: ReceiveDidFactory = mock()
    private val registry: MailboxRegistry = mock<MailboxRegistry>().also {
        runBlocking {
            whenever(it.owesTell(any())).thenReturn(false)
            whenever(it.owesSync(any())).thenReturn(false)
        }
    }
    private val links: MailboxLinks = mock()
    private val advertiser: MediatorAuthAdvertiser = mock()
    private val settle: MainSocketSettler = mock()
    private val pay: PayFunding = mock()
    private val routing: MediatorRoutingRepository = mock()
    private val invites: InviteRepository = mock()
    private val chatDeleteOutbox: ChatDeleteOutboxDao = mock()
    private val groupLeaveOutbox: GroupLeaveOutboxDao = mock()
    private val groupRemoveOutbox: GroupRemoveOutboxDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val lists: RebindLists = mock()
    private var isWriting = false
    private var now = START

    private var main = true
    private val callEngaged = MutableStateFlow(false)
    private var peerDevices = emptyList<String>()
    private var linkDids = emptyList<String>()
    private var backupMarks = 0
    private var movesHeld = false

    private var sender = newSender()

    /** A sender that remembers no earlier pass. */
    private val groups: com.nyx.nyxchat.domain.repository.GroupRepository = mock()

    private fun newSender() = DidRebindSender(
        conversationDao,
        messageDao,
        naviaRepository,
        naviaManager,
        receiveDids,
        registry,
        links,
        MediatorOriginConfig("https://mediator.example.org"),
        advertiser,
        dagger.Lazy { settle },
        pay,
        routing,
        invites,
        chatDeleteOutbox,
        groupLeaveOutbox,
        groupRemoveOutbox,
        groupMemberDao,
        object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R {
                isWriting = true
                try {
                    return block()
                } finally {
                    isWriting = false
                }
            }
        },
        RosterLock(),
        dagger.Lazy { groups },
        relink = { com.nyx.nyxchat.domain.devices.RelinkHold { movesHeld } },
        devices = object : com.nyx.nyxchat.domain.devices.PeerDevices {
            override suspend fun fanOut(roots: List<String>) = roots.associateWith { it }

            override suspend fun linkedOf(root: String) = if (root == PEER) peerDevices else emptyList()

            override suspend fun rootOf(did: String) = did
        },
        lists = lists,
        account = object : com.nyx.nyxchat.domain.devices.LinkedDevices {
            override fun observe() = kotlinx.coroutines.flow.emptyFlow<List<com.nyx.nyxchat.domain.devices.AccountDevice>>()

            override suspend fun isMain() = main
        },
        deviceDids = object : com.nyx.nyxchat.domain.devices.DeviceReceiveDids {
            override suspend fun linkDids() = linkDids

            override suspend fun speakingAs(dids: List<String>) = dids
        },
        engagedCall = object : EngagedCallHook {
            override val isCallEngaged = callEngaged
        },
        backup = { backupMarks++ },
    ).also { it.clock = { now } }

    private fun chat(ours: String, hidden: Boolean = false, id: String = CHAT) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = "Peer",
            participants = listOf(
                Participant(ours, "", null, ParticipantRole.MEMBER, 0L, true),
                Participant(PEER, "Peer", null, ParticipantRole.MEMBER, 0L, false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            mutedUntil = null,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.DIRECT,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
            isHidden = hidden,
        ),
    )

    private suspend fun givenUnmovedChat() {
        whenever(receiveDids.usesMailboxes()).thenReturn(true)
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(listOf(chat(OLD)))
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(chat(OLD))
        whenever(conversationDao.getConversationsByType(any())).thenReturn(emptyList())
        whenever(registry.all()).thenReturn(emptyList())
        whenever(registry.isMailbox(any())).thenReturn(false)
        whenever(receiveDids.create(any(), any(), eq(CHAT), eq(OLD))).thenReturn(NEW)
        whenever(naviaRepository.mintRatchetBundle(NEW)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER))).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
        whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.Acked)
    }

    private suspend fun givenRebinding(confirmedAt: Long, closeAt: Long) {
        whenever(receiveDids.usesMailboxes()).thenReturn(true)
        whenever(registry.all()).thenReturn(emptyList())
        whenever(registry.hasAny()).thenReturn(false)
        whenever(messageDao.getQuotingRowsOf(any())).thenReturn(emptyList())
        whenever(registry.rebinding()).thenReturn(
            listOf(MailboxEntity(did = NEW, conversation = CHAT, wakeKey = "k", state = "ACTIVE", replaces = OLD, rebindSentAt = START, confirmedAt = confirmedAt, oldCloseAt = closeAt)),
        )
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(chat(OLD))
    }

    @Test
    fun `the rebind is packed from the old did and leaves on the new mailbox's link with the whole bundle`() = runTest {
        givenUnmovedChat()

        assertTrue(sender.moveNext())

        val envelope = argumentCaptor<String>()
        verify(naviaRepository).packRouted(envelope.capture(), eq(OLD), eq(PEER))
        val message = JSONObject(envelope.firstValue)
        assertEquals("https://didcomm.org/navia/1.0/did-rebind", message.getString("type"))
        assertEquals(NEW, message.getJSONObject("body").getString("did"))
        assertEquals(TEST_PEER_BUNDLE.encoded().toString(), message.getJSONObject("body").getJSONObject("rk").toString())
        val frame = argumentCaptor<RoutedFrame>()
        verify(links).sendVia(eq(NEW), frame.capture(), any())
        verify(registry).markRebindSent(NEW, OLD, START)
        assertEquals("a backup from before the move is out of date", 1, backupMarks)
    }

    @Test
    fun `a chat whose rebind went out and was not answered counts as waiting for the contact`() = runTest {
        data class Case(val sentAt: Long, val confirmedAt: Long, val moved: Int, val waiting: Int)
        whenever(registry.quietMoves()).thenReturn(emptySet())
        whenever(receiveDids.usesMailboxes()).thenReturn(true)
        whenever(registry.hasAny()).thenReturn(true)
        listOf(
            Case(sentAt = 0L, confirmedAt = 0L, moved = 0, waiting = 0),
            Case(sentAt = START, confirmedAt = 0L, moved = 0, waiting = 1),
            Case(sentAt = START, confirmedAt = START, moved = 1, waiting = 0),
        ).forEach { case ->
            val ours = if (case.confirmedAt != 0L) NEW else OLD
            whenever(conversationDao.getActiveDirectConversations()).thenReturn(listOf(chat(ours)))
            whenever(registry.isMailbox(any())).thenAnswer { it.arguments[0] == NEW }
            whenever(registry.rebinding()).thenReturn(
                listOf(MailboxEntity(did = NEW, conversation = CHAT, wakeKey = "k", state = "ACTIVE", replaces = OLD, rebindSentAt = case.sentAt, confirmedAt = case.confirmedAt)),
            )

            assertEquals("$case", RebindProgress(case.moved, 1, case.waiting), sender.progress())
        }
    }

    @Test
    fun `a hidden chat is left out of the progress the banner and the settings card show`() = runTest {
        whenever(registry.quietMoves()).thenReturn(emptySet())
        whenever(receiveDids.usesMailboxes()).thenReturn(true)
        whenever(registry.hasAny()).thenReturn(true)
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(
            listOf(chat(NEW), chat(OLD, id = "chat-2"), chat(OLD, hidden = true, id = "chat-hidden"), chat(NEW, hidden = true, id = "chat-hidden-2")),
        )
        whenever(registry.isMailbox(any())).thenAnswer { it.arguments[0] == NEW }
        whenever(registry.rebinding()).thenReturn(
            listOf(
                MailboxEntity(did = "new-2", conversation = "chat-2", wakeKey = "k", state = "ACTIVE", replaces = OLD, rebindSentAt = START, confirmedAt = 0L),
                MailboxEntity(did = "new-3", conversation = "chat-hidden", wakeKey = "k", state = "ACTIVE", replaces = OLD, rebindSentAt = START, confirmedAt = 0L),
            ),
        )

        assertEquals(RebindProgress(moved = 1, total = 2, waiting = 1), sender.progress())
    }

    @Test
    fun `a linked device shows no move of chats, at either level`() = runTest {
        main = false
        whenever(registry.quietMoves()).thenReturn(emptySet())
        whenever(registry.hasAny()).thenReturn(false)
        whenever(registry.rebinding()).thenReturn(emptyList())
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(listOf(chat(OLD)))

        for (maximum in listOf(true, false)) {
            whenever(receiveDids.usesMailboxes()).thenReturn(maximum)

            assertEquals("maximum=$maximum", RebindProgress(0, 0), sender.progress())
        }
    }

    @Test
    fun `a chat whose contact did not follow is a quiet one and no longer a waiting one, in both directions`() = runTest {
        whenever(registry.hasAny()).thenReturn(true)
        whenever(registry.quietMoves()).thenReturn(setOf("moved", "silent", "box-silent"))
        whenever(registry.isMailbox(any())).thenAnswer { it.arguments[0] != OLD }
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(listOf(chat(NEW, id = "moved"), chat(OLD, id = "silent"), chat(OLD, id = "asked")))
        whenever(registry.rebinding()).thenReturn(listOf(forwardRow(sentAt = START).copy(conversation = "silent"), forwardRow(sentAt = START).copy(conversation = "asked")))
        whenever(receiveDids.usesMailboxes()).thenReturn(true)
        assertEquals(RebindProgress(moved = 1, total = 3, waiting = 1, quiet = 1), sender.progress())

        whenever(conversationDao.getActiveDirectConversations()).thenReturn(listOf(chat(OLD, id = "moved"), chat(BOX, id = "box-silent")))
        whenever(registry.rebinding()).thenReturn(listOf(boxRow(sentAt = START, conversation = "box-silent")))
        whenever(receiveDids.usesMailboxes()).thenReturn(false)
        assertEquals(RebindProgress(moved = 1, total = 2, back = true, quiet = 1), sender.progress())
    }

    @Test
    fun `the answer to a first rebind says whether the chat is a quiet one`() = runTest {
        givenUnmovedChat()
        listOf(
            AckResult.Acked to false,
            AckResult.TimedOut to false,
            AckResult.Nacked(NackCode.GONE, null) to true,
            AckResult.Nacked(NackCode.PAYMENT_REQUIRED, null) to true,
            AckResult.Nacked(NackCode.RATE_LIMITED, 5) to null,
            AckResult.NotConnected to null,
        ).forEach { (answer, quiet) ->
            clearInvocations(registry)
            whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(answer)

            sender.moveNext()

            if (quiet == null) verify(registry, never()).setQuietMove(any(), any()) else verify(registry).setQuietMove(CHAT, quiet)
        }
    }

    @Test
    fun `a rebind with no answer for 14 days makes the chat a quiet one, and the answer ends that`() = runTest {
        givenMovingBack(boxRow(sentAt = START - 15 * DAY))
        sender.settle()
        verify(registry).setQuietMove(CHAT, true)

        whenever(naviaManager.awaitsRatchetSession(MAIN, PEER)).thenReturn(false)
        sender.settle()
        verify(registry).setQuietMove(CHAT, false)
    }

    /** Two chats whose rebinds have had no answer for longer than the resend waits. */
    private suspend fun givenTwoUnanswered() {
        givenRebinding(confirmedAt = 0L, closeAt = 0L)
        now = START + 15 * DAY
        whenever(registry.rebinding()).thenReturn(
            listOf(NEW to CHAT, "$NEW-2" to "$CHAT-2").map { (did, chat) -> MailboxEntity(did = did, conversation = chat, wakeKey = "k", state = "ACTIVE", replaces = OLD, rebindSentAt = START) },
        )
        whenever(conversationDao.getConversationById("$CHAT-2")).thenReturn(chat(OLD, id = "$CHAT-2"))
        whenever(naviaManager.awaitsRatchetSession(any(), eq(PEER))).thenReturn(true)
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER))).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
        whenever(links.sendVia(any(), any(), any())).thenReturn(AckResult.Acked)
    }

    @Test
    fun `resends that fall due together leave one mailbox at a time, and an arriving frame sends none`() = runTest {
        givenTwoUnanswered()

        sender.onArrival(NEW, PEER)
        verify(links, never()).sendVia(any(), any(), any())

        sender.settle()
        sender.settle()
        verify(links, times(1)).sendVia(any(), any(), any())

        now += 2 * DAY
        sender.settle()
        verify(links, times(2)).sendVia(any(), any(), any())
    }

    @Test
    fun `a move given up for a crossed one leaves the chat on its did, to be moved again`() = runTest {
        givenRebinding(confirmedAt = 0L, closeAt = 0L)

        assertEquals(ChatMove(OLD, NEW), sender.unanswered(CHAT))
        sender.giveUp(CHAT)

        verify(registry).clearRebind(NEW)
        verify(receiveDids).discard(NEW)
        verify(lists).dropped(NEW)
    }

    @Test
    fun `no chat moves while a linked device waits to be unlinked or asked about`() = runTest {
        givenUnmovedChat()
        movesHeld = true
        assertFalse(sender.moveNext())

        movesHeld = false
        assertTrue(sender.moveNext())
    }

    @Test
    fun `a linked device moves no chat`() = runTest {
        givenUnmovedChat()
        main = false

        assertFalse(sender.moveNext())

        verify(receiveDids, never()).create(any(), any(), any(), any())
        verify(links, never()).sendVia(any(), any(), any())
    }

    @Test
    fun `the mailbox of a link pair is not collected as an orphan`() = runTest {
        givenNoRebinds()
        val link = MailboxEntity(did = BOX_A, conversation = null, wakeKey = "a", state = "ACTIVE", oldCloseAt = START - 1)
        whenever(registry.all()).thenReturn(listOf(link))
        whenever(routing.conversationReceiveDids()).thenReturn(emptyList())
        whenever(invites.pendingInviteDidsStrict()).thenReturn(emptyList())
        linkDids = listOf(BOX_A)

        sender.settle()

        verify(receiveDids, never()).discard(any())
    }

    @Test
    fun `the rebind of an account with linked devices carries the list signed under the new root`() = runTest {
        givenUnmovedChat()
        val list = byteArrayOf(1, 2, 3, 4)
        whenever(lists.listFor(OLD, NEW)).thenReturn(list)

        sender.moveNext()

        val envelope = argumentCaptor<String>()
        verify(naviaRepository).packRouted(envelope.capture(), eq(OLD), eq(PEER))
        assertEquals(com.nyx.nyxchat.utils.Base64Url.encode(list), JSONObject(envelope.firstValue).getJSONObject("body").getString("devices"))
    }

    @Test
    fun `the rebind of an account with no linked device carries no list`() = runTest {
        givenUnmovedChat()

        sender.moveNext()

        val envelope = argumentCaptor<String>()
        verify(naviaRepository).packRouted(envelope.capture(), eq(OLD), eq(PEER))
        assertFalse(JSONObject(envelope.firstValue).getJSONObject("body").has("devices"))
    }

    @Test
    fun `a rebind the mediator did not take drops the list signed for it`() = runTest {
        givenUnmovedChat()
        whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.NotConnected)

        sender.moveNext()

        verify(lists).dropped(NEW)
    }

    @Test
    fun `the devices follow the chat to the new root when the contact answered`() = runTest {
        givenRebinding(confirmedAt = 0L, closeAt = 0L)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(false)

        sender.settle()

        verify(lists).moved(OLD, NEW)
    }

    @Test
    fun `the contact's linked devices hear of a chat's move only once the contact answered`() = runTest {
        // A move given up after a crossing must not leave a device of the contact on a mailbox that is gone
        givenUnmovedChat()
        peerDevices = listOf(PEER_DEVICE)
        whenever(naviaManager.awaitsRatchetSession(OLD, PEER_DEVICE)).thenReturn(false)
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER_DEVICE))).thenReturn(Result.Success(RoutedFrame("copy", "ack")))

        assertTrue(sender.moveNext())
        verify(naviaRepository, never()).packRouted(any(), eq(OLD), eq(PEER_DEVICE))

        givenRebinding(confirmedAt = 0L, closeAt = 0L)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(false)
        sender.settle()

        verify(naviaRepository).packRouted(any(), eq(OLD), eq(PEER_DEVICE))
        verify(links).sendVia(eq(NEW), eq(RoutedFrame("copy", "ack")), any())
    }

    @Test
    fun `at the maximum level the contact's devices hear of a move in a turn of its own, not as the answer arrives`() = runTest {
        givenRebinding(confirmedAt = 0L, closeAt = 0L)
        peerDevices = listOf(PEER_DEVICE)
        whenever(naviaRepository.mintRatchetBundle(NEW)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(false)
        whenever(naviaManager.awaitsRatchetSession(OLD, PEER_DEVICE)).thenReturn(false)
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER_DEVICE))).thenReturn(Result.Success(RoutedFrame("copy", "ack")))

        sender.settle(onArrival = true)

        verify(links, never()).sendVia(eq(NEW), eq(RoutedFrame("copy", "ack")), any())
        verify(registry).setOwedTell(CHAT, true)

        givenRebinding(confirmedAt = now, closeAt = now + 3 * 24 * 60 * 60 * 1000L)
        whenever(registry.owesTell(CHAT)).thenReturn(true)
        sender.settle()

        verify(links).sendVia(eq(NEW), eq(RoutedFrame("copy", "ack")), any())
        verify(registry).setOwedTell(CHAT, false)
    }

    @Test
    fun `a rebind the mediator did not take closes the new mailbox again`() = runTest {
        givenUnmovedChat()
        whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.NotConnected)

        assertFalse(sender.moveNext())

        verify(receiveDids).discard(NEW)
        verify(registry).clearRebind(NEW)
        verify(registry, never()).markRebindSent(any(), any(), any())
    }

    @Test
    fun `the chat stays on the old did until the contact answers on the new one`() = runTest {
        givenRebinding(confirmedAt = 0L, closeAt = 0L)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(true)

        sender.settle()

        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(registry, never()).markRebindConfirmed(any(), any(), any())
    }

    @Test
    fun `the answer moves the chat and owes a resend, and the old did closes only after its delay`() = runTest {
        givenRebinding(confirmedAt = 0L, closeAt = 0L)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(false)

        sender.settle()

        verify(conversationDao).updateParticipants(eq(CHAT), any())
        verify(messageDao).reassignWireSender(CHAT, OLD, NEW)
        verify(naviaRepository).oweRatchetResend(NEW, PEER)
        verify(pay).moveMarks(PEER, OLD, NEW)
        val closeAt = argumentCaptor<Long>()
        verify(registry).markRebindConfirmed(eq(NEW), eq(START), closeAt.capture())
        assertTrue(closeAt.firstValue - START in 2 * DAY..5 * DAY)

        givenRebinding(confirmedAt = START, closeAt = START + 3 * DAY)
        now = START + DAY
        sender.settle()
        verify(advertiser, never()).advertiseClosing(eq(OLD), any())

        now = START + 3 * DAY
        whenever(advertiser.advertiseClosing(eq(OLD), any())).thenReturn(Result.Success(Unit))
        sender.settle()
        verify(advertiser).advertiseClosing(eq(OLD), any())
        verify(registry).clearRebind(NEW)
    }

    @Test
    fun `the old did keeps its keys and its row while the close was not sent, and closes on a later try after a pause`() = runTest {
        givenRebinding(confirmedAt = START, closeAt = START + DAY)
        now = START + DAY
        whenever(advertiser.advertiseClosing(eq(OLD), any())).thenReturn(Result.Error(AppError.NetworkError("WebSocket not connected")))

        sender.settle()

        verify(naviaManager, never()).removeDidKeysIfOpen(OLD)
        verify(registry, never()).clearRebind(NEW)
        // The main socket is brought up so the close can go out
        verify(settle, atLeastOnce()).invoke()

        sender.settle()
        verify(advertiser, times(1)).advertiseClosing(eq(OLD), any())

        now += 60_000L
        whenever(advertiser.advertiseClosing(eq(OLD), any())).thenReturn(Result.Success(Unit))
        sender.settle()

        verify(naviaManager).removeDidKeysIfOpen(OLD)
        verify(registry).clearRebind(NEW)
    }

    private fun closing(did: String, dueAt: Long) = MailboxEntity(did = did, conversation = null, wakeKey = did, state = "CLOSING", oldCloseAt = dueAt)

    private suspend fun givenNoRebinds() {
        whenever(chatDeleteOutbox.hasQueuedFrom(any())).thenReturn(false)
        whenever(groupLeaveOutbox.hasQueuedFrom(any())).thenReturn(false)
        whenever(groupRemoveOutbox.hasQueuedFrom(any())).thenReturn(false)
        whenever(registry.rebinding()).thenReturn(emptyList())
        whenever(registry.hasAny()).thenReturn(false)
    }

    /** A first pass, so the rows given next are not taken for ones that went overdue while the app was closed. */
    private suspend fun firstPass() {
        sender.settle()
        now += 10_000L
    }

    @Test
    fun `a close that fell due while the app was closed gets a new due time hours ahead, and closes nothing`() = runTest {
        givenNoRebinds()
        whenever(registry.all()).thenReturn(listOf(closing(BOX_A, START - HOUR), closing(BOX_B, START - HOUR)))

        sender.settle()

        for (box in listOf(BOX_A, BOX_B)) {
            val due = argumentCaptor<Long>()
            verify(registry).setCloseAt(eq(box), due.capture())
            assertTrue(due.firstValue - START in HOUR..12 * HOUR)
        }
        verify(receiveDids, never()).close(any())
    }

    @Test
    fun `a due close leaves, and a second one in the same gap gets a new due time instead of following it`() = runTest {
        givenNoRebinds()
        whenever(receiveDids.close(any())).thenReturn(true)
        whenever(registry.all()).thenReturn(listOf(closing(BOX_A, START + 5_000L), closing(BOX_B, START + 20_000L)))
        firstPass()

        sender.settle()
        verify(receiveDids).close(BOX_A)

        now += 15_000L
        sender.settle()
        verify(receiveDids, never()).close(BOX_B)

        // It was due and did not leave: the next pass moves it out
        now += 15_000L
        sender.settle()
        val due = argumentCaptor<Long>()
        verify(registry).setCloseAt(eq(BOX_B), due.capture())
        assertTrue(due.firstValue - now in HOUR..12 * HOUR)
    }

    @Test
    fun `a close that fails is tried again hours later, and does not stand in front of the others`() = runTest {
        givenNoRebinds()
        whenever(receiveDids.close(BOX_A)).thenReturn(false)
        whenever(registry.all()).thenReturn(listOf(closing(BOX_A, START + 5_000L)))
        firstPass()

        sender.settle()

        val retry = argumentCaptor<Long>()
        verify(registry).setCloseAt(eq(BOX_A), retry.capture())
        assertTrue(retry.firstValue - now in HOUR..6 * HOUR)
    }

    @Test
    fun `a mailbox keeps its row while a chat delete still has to leave from it`() = runTest {
        givenNoRebinds()
        whenever(registry.all()).thenReturn(listOf(closing(BOX_A, START + 5_000L)))
        whenever(chatDeleteOutbox.hasQueuedFrom(BOX_A)).thenReturn(true)
        firstPass()

        sender.settle()
        verify(receiveDids, never()).close(any())
    }

    @Test
    fun `a mailbox no chat or invite holds is closed after a day, and one that is held is left alone`() = runTest {
        givenNoRebinds()
        val lost = MailboxEntity(did = BOX_A, conversation = null, wakeKey = "a", state = "ACTIVE")
        val held = MailboxEntity(did = BOX_B, conversation = null, wakeKey = "b", state = "ACTIVE")
        whenever(registry.all()).thenReturn(listOf(lost, held))
        whenever(routing.conversationReceiveDids()).thenReturn(emptyList())
        whenever(invites.pendingInviteDidsStrict()).thenReturn(listOf(BOX_B))

        sender.settle()
        verify(registry).setCloseAt(BOX_A, START + DAY)
        verify(receiveDids, never()).discard(any())

        whenever(registry.all()).thenReturn(listOf(lost.copy(oldCloseAt = START + DAY), held))
        now = START + DAY
        sender.settle()
        verify(receiveDids).discard(BOX_A)
        verify(receiveDids, never()).discard(BOX_B)
    }

    @Test
    fun `a chat that is gone leaves its mailbox a day`() = runTest {
        givenNoRebinds()
        val row = MailboxEntity(did = BOX_A, conversation = CHAT, wakeKey = "c", state = "ACTIVE")
        whenever(registry.all()).thenReturn(listOf(row))
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(null)

        sender.settle()
        verify(registry).setCloseAt(BOX_A, START + DAY)

        whenever(registry.all()).thenReturn(listOf(row.copy(oldCloseAt = START + DAY)))
        now = START + DAY
        sender.settle()
        verify(receiveDids).discard(BOX_A)
    }

    @Test
    fun `a mailbox is not collected when the invites cannot be read`() = runTest {
        givenNoRebinds()
        val lost = MailboxEntity(did = BOX_A, conversation = null, wakeKey = "a", state = "ACTIVE", oldCloseAt = START - 1)
        whenever(registry.all()).thenReturn(listOf(lost))
        whenever(routing.conversationReceiveDids()).thenReturn(emptyList())
        whenever(invites.pendingInviteDidsStrict()).thenThrow(IllegalStateException("store"))

        sender.settle()

        verify(receiveDids, never()).discard(any())
    }

    private fun leftover(oldCloseAt: Long = 0L) = MailboxEntity(did = NEW, conversation = CHAT, wakeKey = "k", state = "ACTIVE", replaces = OLD, oldCloseAt = oldCloseAt)

    @Test
    fun `a rebind mailbox the process ended before sending is sent only after it has stood a while`() = runTest {
        givenUnmovedChat()
        whenever(registry.hasAny()).thenReturn(false)
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(chat(OLD))
        whenever(registry.rebinding()).thenReturn(listOf(leftover()))

        sender.settle()
        verify(registry).setCloseAt(NEW, START + 10 * 60_000L)
        verify(naviaRepository, never()).packRouted(any(), any(), any())

        whenever(registry.rebinding()).thenReturn(listOf(leftover(START + 10 * 60_000L)))
        now = START + 10 * 60_000L
        sender.settle()

        verify(registry).markRebindSent(NEW, OLD, now)
        verify(registry, never()).markRebindConfirmed(any(), any(), any())
    }

    @Test
    fun `a rebind that is being sent is not sent again by the pass`() = runTest {
        givenUnmovedChat()
        whenever(registry.hasAny()).thenReturn(false)
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(chat(OLD))
        // Old enough to be a leftover, were it not in hand
        whenever(registry.rebinding()).thenReturn(listOf(leftover(START - 1)))
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        whenever(links.sendVia(eq(NEW), any(), any())).thenAnswer {
            kotlinx.coroutines.runBlocking { release.await() }
            AckResult.Acked
        }
        val moving = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { sender.moveNext() }
        while (org.mockito.Mockito.mockingDetails(links).invocations.none { it.method.name == "sendVia" }) kotlinx.coroutines.delay(5)

        sender.settle()
        release.complete(Unit)
        moving.join()

        verify(naviaRepository, times(1)).packRouted(any(), eq(OLD), eq(PEER))
    }

    // groups

    private fun group(ours: String, status: ConversationStatus = ConversationStatus.ACTIVE) = ConversationMapper.toEntity(
        Conversation(
            id = GROUP,
            name = "Group",
            participants = listOf(
                Participant(ours, "", null, ParticipantRole.MEMBER, 0L, true),
                Participant(PEER, "Peer", null, ParticipantRole.MEMBER, 0L, false),
                Participant(PEER_2, "Other", null, ParticipantRole.MEMBER, 0L, false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            mutedUntil = null,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.GROUP,
            status = status,
            avatarUrl = null,
        ),
    )

    private fun selfRow(did: String) = GroupMemberEntity(groupId = GROUP, groupDid = did, displayName = "Me", isSelf = true, addedAt = 0L)

    private suspend fun givenUnmovedGroup() {
        whenever(receiveDids.usesMailboxes()).thenReturn(true)
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(emptyList())
        whenever(conversationDao.getConversationsByType("GROUP")).thenReturn(listOf(group(OLD)))
        whenever(groupMemberDao.getSelfMember(GROUP)).thenReturn(selfRow(OLD))
        whenever(groupMemberDao.getOtherMemberDids(GROUP)).thenReturn(listOf(PEER, PEER_2))
        whenever(registry.all()).thenReturn(emptyList())
        whenever(registry.isMailbox(any())).thenReturn(false)
        whenever(receiveDids.create(any(), any(), eq(GROUP), eq(OLD))).thenReturn(NEW)
        whenever(naviaRepository.mintRatchetBundle(NEW)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), eq(OLD), any())).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
        whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.Acked)
    }

    private suspend fun givenGroupRebinding(sentAt: Long = START, confirmedAt: Long = 0L, closeAt: Long = 0L, ours: String = OLD) {
        whenever(receiveDids.usesMailboxes()).thenReturn(true)
        whenever(registry.all()).thenReturn(emptyList())
        whenever(registry.hasAny()).thenReturn(false)
        whenever(messageDao.getQuotingRowsOf(any())).thenReturn(emptyList())
        whenever(registry.rebinding()).thenReturn(
            listOf(MailboxEntity(did = NEW, conversation = GROUP, wakeKey = "k", state = "ACTIVE", replaces = OLD, rebindSentAt = sentAt, confirmedAt = confirmedAt, oldCloseAt = closeAt)),
        )
        whenever(conversationDao.getConversationById(GROUP)).thenReturn(group(OLD))
        whenever(groupMemberDao.getSelfMember(GROUP)).thenReturn(selfRow(ours))
        whenever(groupMemberDao.getOtherMemberDids(GROUP)).thenReturn(listOf(PEER, PEER_2))
        whenever(groupMemberDao.getMember(GROUP, OLD)).thenReturn(selfRow(OLD))
        whenever(chatDeleteOutbox.hasQueuedFrom(any())).thenReturn(false)
        whenever(groupLeaveOutbox.hasQueuedFrom(any())).thenReturn(false)
        whenever(groupRemoveOutbox.hasQueuedFrom(any())).thenReturn(false)
    }

    @Test
    fun `a group moves with one rebind to each member from the old did, all on the new mailbox's link`() = runTest {
        givenUnmovedGroup()

        assertTrue(sender.moveNext())

        verify(naviaRepository).packRouted(any(), eq(OLD), eq(PEER))
        verify(naviaRepository).packRouted(any(), eq(OLD), eq(PEER_2))
        verify(links, times(2)).sendVia(eq(NEW), any(), any())
        verify(links, never()).sendVia(eq(OLD), any(), any())
        verify(registry).markRebindSent(NEW, OLD, START)
    }

    @Test
    fun `one move starts at a time, and a group already on a mailbox is not moved again`() = runTest {
        givenUnmovedGroup()
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(listOf(chat(OLD)))
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(chat(OLD))
        whenever(receiveDids.create(any(), any(), eq(CHAT), eq(OLD))).thenReturn(NEW)
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER))).thenReturn(Result.Success(RoutedFrame("frame", "ack")))

        assertEquals(2, sender.unmoved().size)
        sender.moveNext()
        verify(receiveDids, times(1)).create(any(), any(), any(), any())

        whenever(registry.all()).thenReturn(listOf(MailboxEntity(did = NEW, conversation = GROUP, wakeKey = "k", state = "ACTIVE", replaces = OLD)))
        assertEquals(listOf(CHAT), sender.unmoved().map { it.id })
    }

    @Test
    fun `a group whose rebind no member took closes the new mailbox again`() = runTest {
        givenUnmovedGroup()
        whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.NotConnected)

        assertFalse(sender.moveNext())

        verify(receiveDids).discard(NEW)
        verify(registry, never()).markRebindSent(any(), any(), any())
    }

    @Test
    fun `one member the mediator did not take does not hold the group half moved`() = runTest {
        givenUnmovedGroup()
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER))).thenReturn(Result.Success(RoutedFrame("f1", "a1")))
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER_2))).thenReturn(Result.Success(RoutedFrame("f2", "a2")))
        whenever(links.sendVia(eq(NEW), eq(RoutedFrame("f1", "a1")), any())).thenReturn(AckResult.NotConnected)

        assertTrue(sender.moveNext())

        // The second member was still tried after the first failed, and the send counts
        verify(links, times(2)).sendVia(eq(NEW), any(), any())
        verify(registry).markRebindSent(NEW, OLD, START)
        verify(receiveDids, never()).discard(NEW)
    }

    @Test
    fun `the group moves as soon as the rebinds are sent, and owes a resend only to who has a session`() = runTest {
        givenGroupRebinding()
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(false)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER_2)).thenReturn(true)
        whenever(groupMemberDao.getMembersForGroupSnapshot(GROUP)).thenReturn(listOf(selfRow(NEW)))
        // Whether the group's write was open at each call: the devices' part of a move is queued in it and sent after it
        val inTheWrite = mutableListOf<Pair<String, Boolean>>()
        whenever(lists.moved(OLD, NEW)).thenAnswer { inTheWrite.add("moved" to isWriting).let { } }
        whenever(lists.afterMoved()).thenAnswer { inTheWrite.add("after" to isWriting).let { } }

        sender.settle()

        assertEquals(listOf("moved" to true, "after" to false), inTheWrite)
        verify(groupMemberDao).renameMemberDid(GROUP, OLD, NEW)
        verify(messageDao).reassignWireSender(GROUP, OLD, NEW)
        verify(messageDao).reassignReactor(GROUP, listOf(OLD), NEW)
        verify(groupRemoveOutbox).reown(GROUP, OLD, NEW)
        verify(conversationDao).updateConversation(any())
        verify(pay).moveMarks(PEER, OLD, NEW)
        verify(pay).moveMarks(PEER_2, OLD, NEW)
        verify(naviaRepository).oweRatchetResend(NEW, PEER)
        verify(naviaRepository, never()).oweRatchetResend(NEW, PEER_2)
        val closeAt = argumentCaptor<Long>()
        verify(registry).markRebindConfirmed(eq(NEW), eq(START), closeAt.capture())
        assertTrue(closeAt.firstValue - START in 2 * HOUR..12 * HOUR)
        // An admin who left may have named the new DID before our row had it
        verify(groups).settleAdmin(GROUP)
    }

    @Test
    fun `the old group did closes after its due time and not before, and not while a leave is owed from it`() = runTest {
        givenGroupRebinding(confirmedAt = START, closeAt = START + 5 * HOUR, ours = NEW)
        whenever(advertiser.advertiseClosing(eq(OLD), any())).thenReturn(Result.Success(Unit))
        whenever(naviaManager.awaitsRatchetSession(eq(NEW), any())).thenReturn(false)

        now = START + 4 * HOUR
        sender.settle()
        verify(advertiser, never()).advertiseClosing(eq(OLD), any())

        now = START + 6 * HOUR
        whenever(groupLeaveOutbox.hasQueuedFrom(OLD)).thenReturn(true)
        sender.settle()
        verify(advertiser, never()).advertiseClosing(eq(OLD), any())

        whenever(groupLeaveOutbox.hasQueuedFrom(OLD)).thenReturn(false)
        sender.settle()
        verify(advertiser).advertiseClosing(eq(OLD), any())
        verify(registry).clearRebind(NEW)
    }

    @Test
    fun `a member without a session gets the rebind again on a growing backoff, and one who has it is not asked`() = runTest {
        givenGroupRebinding(confirmedAt = START, closeAt = START + 40 * DAY, ours = NEW)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(false)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER_2)).thenReturn(true)
        whenever(naviaRepository.mintRatchetBundle(NEW)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER_2))).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
        whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.Acked)

        now = START + 30 * 60_000L
        sender.settle()
        verify(links, never()).sendVia(eq(NEW), any(), any())

        now = START + HOUR
        sender.settle()
        verify(links, times(1)).sendVia(eq(NEW), any(), any())

        now = START + HOUR + HOUR
        sender.settle()
        verify(links, times(1)).sendVia(eq(NEW), any(), any())

        now = START + 4 * HOUR
        sender.settle()
        verify(links, times(2)).sendVia(eq(NEW), any(), any())
        verify(naviaRepository, never()).packRouted(any(), eq(OLD), eq(PEER))
        // The member whose session appeared is owed what left from the old DID in between, once
        verify(naviaRepository, times(1)).oweRatchetResend(NEW, PEER)
    }

    @Test
    fun `the old group did stays open for a member without a session for up to 30 days, then closes`() = runTest {
        givenGroupRebinding(confirmedAt = START, closeAt = START + HOUR, ours = NEW)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(false)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER_2)).thenReturn(true)
        whenever(advertiser.advertiseClosing(eq(OLD), any())).thenReturn(Result.Success(Unit))

        now = START + 29 * DAY
        sender.settle()
        verify(advertiser, never()).advertiseClosing(eq(OLD), any())

        now = START + 30 * DAY
        sender.settle()
        verify(advertiser).advertiseClosing(eq(OLD), any())
    }

    @Test
    fun `a frame from a member who has not answered gets the rebind again minutes later, once a day`() = runTest {
        givenGroupRebinding(confirmedAt = START, closeAt = START + HOUR, ours = NEW)
        sender.scope = backgroundScope
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER_2)).thenReturn(true)
        whenever(naviaRepository.mintRatchetBundle(NEW)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), eq(OLD), eq(PEER_2))).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
        whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.Acked)

        sender.onArrival(OLD, PEER_2)
        sender.onArrival(OLD, PEER_2)
        verify(links, never()).sendVia(eq(NEW), any(), any())
        testScheduler.advanceTimeBy(11 * 60_000L)
        testScheduler.runCurrent()
        verify(links, times(1)).sendVia(eq(NEW), any(), any())

        now = START + DAY + 1
        sender.onArrival(OLD, PEER_2)
        testScheduler.advanceTimeBy(11 * 60_000L)
        testScheduler.runCurrent()
        verify(links, times(2)).sendVia(eq(NEW), any(), any())
    }

    @Test
    fun `a rebind sent again after the lock is dropped quietly`() = runTest {
        givenGroupRebinding(confirmedAt = START, closeAt = START + HOUR, ours = NEW)
        sender.scope = backgroundScope
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER_2)).thenReturn(true)
        whenever(naviaRepository.mintRatchetBundle(NEW)).thenThrow(KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE))

        sender.onArrival(OLD, PEER_2)
        testScheduler.advanceTimeBy(11 * 60_000L)
        testScheduler.runCurrent()

        verify(naviaRepository).mintRatchetBundle(NEW)
        verify(links, never()).sendVia(eq(NEW), any(), any())
    }

    @Test
    fun `a leave from a moving group goes from the new did to who has a session, and from both to the rest, the second one later`() = runTest {
        givenGroupRebinding()
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER)).thenReturn(false)
        whenever(naviaManager.awaitsRatchetSession(NEW, PEER_2)).thenReturn(true)

        val routes = sender.leaveRoutes(GROUP, OLD, listOf(PEER, PEER_2))

        assertEquals(listOf(NEW), routes.getValue(PEER).map { it.did })
        assertEquals(listOf(OLD, NEW), routes.getValue(PEER_2).map { it.did })
        assertEquals(0L, routes.getValue(PEER_2).first().delayMs)
        assertTrue(routes.getValue(PEER_2).last().delayMs >= 2 * 60_000L)
        assertEquals(listOf(OLD, NEW), sender.ownMoveEnds(GROUP))
        sender.beforeLeave(GROUP)
        verify(links).dial(NEW)
    }

    @Test
    fun `a group left before it moved keeps the new mailbox while a leave is queued from it`() = runTest {
        givenGroupRebinding()
        whenever(groupMemberDao.getSelfMember(GROUP)).thenReturn(null)
        whenever(groupLeaveOutbox.hasQueuedFrom(NEW)).thenReturn(true)

        sender.settle()

        verify(receiveDids, never()).discard(NEW)
        verify(registry, never()).clearRebind(NEW)
    }

    @Test
    fun `a group left before it moved lets the new mailbox go and moves nothing`() = runTest {
        givenGroupRebinding()
        whenever(groupMemberDao.getSelfMember(GROUP)).thenReturn(null)
        whenever(naviaManager.awaitsRatchetSession(eq(NEW), any())).thenReturn(false)

        sender.settle()

        verify(receiveDids).discard(NEW)
        verify(registry).clearRebind(NEW)
        verify(groupMemberDao, never()).renameMemberDid(any(), any(), any())
        verify(registry, never()).markRebindConfirmed(any(), any(), any())
    }

    @Test
    fun `a group left after it moved still closes its old did`() = runTest {
        givenGroupRebinding(confirmedAt = START, closeAt = START + HOUR)
        whenever(groupMemberDao.getSelfMember(GROUP)).thenReturn(null)
        whenever(groupMemberDao.getOtherMemberDids(GROUP)).thenReturn(emptyList())
        whenever(advertiser.advertiseClosing(eq(OLD), any())).thenReturn(Result.Success(Unit))
        now = START + 2 * HOUR

        sender.settle()

        verify(advertiser).advertiseClosing(eq(OLD), any())
        verify(receiveDids, never()).discard(NEW)
    }

    // moves back to the main account

    private fun boxRow(sentAt: Long = 0L, confirmedAt: Long = 0L, closeAt: Long = 0L, movesTo: String? = MAIN, conversation: String = CHAT, state: String = "ACTIVE") = MailboxEntity(did = BOX, conversation = conversation, wakeKey = "k", state = state, movesTo = movesTo, rebindSentAt = sentAt, confirmedAt = confirmedAt, oldCloseAt = closeAt)

    private suspend fun givenChatOnMailbox() {
        whenever(receiveDids.usesMailboxes()).thenReturn(false)
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(listOf(chat(BOX)))
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(chat(BOX))
        whenever(conversationDao.getConversationsByType(any())).thenReturn(emptyList())
        whenever(registry.all()).thenReturn(listOf(MailboxEntity(did = BOX, conversation = CHAT, wakeKey = "k", state = "ACTIVE")))
        whenever(registry.isMailbox(BOX)).thenReturn(true)
        whenever(registry.startMoveBack(BOX, MAIN)).thenReturn(true)
        whenever(links.dial(eq(BOX), any())).thenReturn(true)
        whenever(registry.hasAny()).thenReturn(true)
        whenever(naviaManager.generateDid(any(), any())).thenReturn(MAIN)
        whenever(naviaRepository.mintRatchetBundle(MAIN)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), eq(BOX), any())).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
        whenever(links.sendVia(eq(BOX), any(), any())).thenReturn(AckResult.Acked)
        whenever(advertiser.advertise(eq(MAIN), any(), any())).thenReturn(Result.Success(Unit))
        whenever(advertiser.advertiseClosing(eq(MAIN), any())).thenReturn(Result.Success(Unit))
    }

    private suspend fun givenMovingBack(row: MailboxEntity, ours: String = BOX, maximum: Boolean = false) {
        whenever(receiveDids.usesMailboxes()).thenReturn(maximum)
        whenever(registry.all()).thenReturn(emptyList())
        whenever(registry.hasAny()).thenReturn(true)
        whenever(messageDao.getQuotingRowsOf(any())).thenReturn(emptyList())
        whenever(registry.rebinding()).thenReturn(listOf(row))
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(chat(ours))
        whenever(naviaManager.awaitsRatchetSession(any(), any())).thenReturn(true)
        whenever(chatDeleteOutbox.hasQueuedFrom(any())).thenReturn(false)
        whenever(groupLeaveOutbox.hasQueuedFrom(any())).thenReturn(false)
        whenever(groupRemoveOutbox.hasQueuedFrom(any())).thenReturn(false)
        whenever(naviaRepository.mintRatchetBundle(MAIN)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), eq(BOX), any())).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
        whenever(links.sendVia(eq(BOX), any(), any())).thenReturn(AckResult.Acked)
        whenever(advertiser.advertise(eq(MAIN), any(), any())).thenReturn(Result.Success(Unit))
        whenever(advertiser.advertiseClosing(any(), any())).thenReturn(Result.Success(Unit))
    }

    @Test
    fun `a move back records its did before any frame, advertises it on the main socket, and sends the whole bundle from the mailbox on its own link`() = runTest {
        givenChatOnMailbox()

        assertTrue(sender.moveNext())

        val envelope = argumentCaptor<String>()
        val order = inOrder(registry, settle, advertiser, naviaRepository, links, pay)
        order.verify(registry).startMoveBack(BOX, MAIN)
        order.verify(settle).bringUp()
        order.verify(advertiser).advertise(eq(MAIN), eq(AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)), any())
        order.verify(naviaRepository).packRouted(envelope.capture(), eq(BOX), eq(PEER))
        order.verify(links).sendVia(eq(BOX), any(), any())
        order.verify(registry).markBackSent(BOX, START)
        order.verify(pay).fund(emptyList(), com.nyx.nyxchat.domain.pay.MarkKind.IN, MAIN, false)
        val body = JSONObject(envelope.firstValue).getJSONObject("body")
        assertEquals(MAIN, body.getString("did"))
        assertEquals(TEST_PEER_BUNDLE.encoded().toString(), body.getJSONObject("rk").toString())
        verify(links, never()).sendVia(eq(MAIN), any(), any())
        verify(receiveDids, never()).create(any(), any(), any(), any())
    }

    @Test
    fun `a move back whose rebind the mediator did not take is undone and closes its new did`() = runTest {
        givenChatOnMailbox()
        whenever(links.sendVia(eq(BOX), any(), any())).thenReturn(AckResult.NotConnected)

        assertFalse(sender.moveNext())

        verify(registry).clearMoveBack(BOX)
        verify(advertiser).advertiseClosing(eq(MAIN), any())
        verify(naviaManager).removeDidKeysIfOpen(MAIN)
        verify(lists).dropped(MAIN)
        verify(registry, never()).markBackSent(any(), any())
        verify(receiveDids, never()).discard(BOX)
        verify(pay, never()).fund(any(), any(), anyOrNull(), any())
    }

    @Test
    fun `a move back whose rebind timed out counts as sent and is not undone`() = runTest {
        givenChatOnMailbox()
        whenever(links.sendVia(eq(BOX), any(), any())).thenReturn(AckResult.TimedOut)

        assertTrue(sender.moveNext())

        verify(registry).markBackSent(BOX, START)
        verify(registry, never()).clearMoveBack(any())
        verify(naviaManager, never()).removeDidKeysIfOpen(MAIN)
    }

    @Test
    fun `a rebind forward whose send failed after the write counts as sent and is not undone`() = runTest {
        givenUnmovedChat()
        whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.Failed("reset"))

        assertTrue(sender.moveNext())

        verify(registry).markRebindSent(NEW, OLD, START)
        verify(registry, never()).clearRebind(any())
        verify(receiveDids, never()).discard(NEW)
    }

    @Test
    fun `a move back whose mailbox link does not dial makes no did and spends no token`() = runTest {
        givenChatOnMailbox()
        whenever(links.dial(eq(BOX), any())).thenReturn(false)

        assertFalse(sender.moveNext())

        verify(naviaManager, never()).generateDid(any(), any())
        verify(registry, never()).startMoveBack(any(), any())
        verify(pay, never()).fund(any(), any(), anyOrNull(), any())
    }

    @Test
    fun `a pass during the making of a move back leaves its row alone`() = runTest {
        givenChatOnMailbox()
        whenever(receiveDids.usesMailboxes()).thenReturn(false, true)
        whenever(registry.rebinding()).thenReturn(listOf(boxRow()))
        whenever(registry.startMoveBack(BOX, MAIN)).thenAnswer {
            kotlinx.coroutines.runBlocking { sender.settle() }
            true
        }

        assertTrue(sender.moveNext())

        verify(registry, never()).clearMoveBack(any())
        verify(naviaManager, never()).removeDidKeysIfOpen(any())
        verify(registry).markBackSent(BOX, START)
    }

    @Test
    fun `a confirmed move back whose chat is gone hands the mailbox to the closer and keeps the main did and its keys`() = runTest {
        givenMovingBack(boxRow(sentAt = START - 2 * HOUR, confirmedAt = START - HOUR, closeAt = START + DAY))
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(null)

        sender.settle()

        verify(registry).closeMovedBack(eq(BOX), any())
        verify(receiveDids).discard(BOX)
        verify(naviaManager, never()).removeDidKeysIfOpen(any())
        verify(advertiser, never()).advertiseClosing(any(), any())
        verify(registry, never()).clearMoveBack(any())
    }

    @Test
    fun `a frame of the contact on the new main did settles a sent move back at once`() = runTest {
        givenMovingBack(boxRow(sentAt = START - HOUR))
        whenever(naviaManager.awaitsRatchetSession(MAIN, PEER)).thenReturn(false)

        sender.onArrival(MAIN, PEER)

        verify(registry).markRebindConfirmed(eq(BOX), eq(START), any())
    }

    @Test
    fun `the contact's devices hear of a move back from the mailbox on its link and never on the main socket`() = runTest {
        givenMovingBack(boxRow(sentAt = START - HOUR))
        peerDevices = listOf(PEER_DEVICE)
        whenever(naviaManager.awaitsRatchetSession(MAIN, PEER)).thenReturn(false)
        whenever(naviaManager.awaitsRatchetSession(BOX, PEER_DEVICE)).thenReturn(false)
        whenever(naviaRepository.packRouted(any(), eq(BOX), eq(PEER_DEVICE))).thenReturn(Result.Success(RoutedFrame("copy", "ack")))

        sender.settle()

        verify(links).sendVia(eq(BOX), eq(RoutedFrame("copy", "ack")), any())
        verify(links, never()).sendVia(eq(MAIN), any(), any())
    }

    private enum class Outcome { NOTHING, UNDONE, SENT, HASTENED }

    private data class Flip(val name: String, val row: MailboxEntity, val maximum: Boolean, val outcome: Outcome)

    private fun forwardRow(sentAt: Long, confirmedAt: Long = 0L, closeAt: Long = START - 1) = MailboxEntity(did = NEW, conversation = CHAT, wakeKey = "k", state = "ACTIVE", replaces = OLD, rebindSentAt = sentAt, confirmedAt = confirmedAt, oldCloseAt = closeAt)

    @Test
    fun `a level change settles every kind of move in flight as the table says, and a sent rebind is never given up before 35 days`() = runTest {
        val flips = listOf(
            Flip("forward, made, not sent, level lower: cancelled", forwardRow(sentAt = 0L), maximum = false, Outcome.UNDONE),
            Flip("forward, made, not sent, maximum: sent", forwardRow(sentAt = 0L), maximum = true, Outcome.SENT),
            Flip("forward, sent 15 days ago, lower: no resend", forwardRow(sentAt = START - 15 * DAY), maximum = false, Outcome.NOTHING),
            Flip("forward, sent 34 days ago, lower: kept", forwardRow(sentAt = START - 34 * DAY), maximum = false, Outcome.NOTHING),
            Flip("forward, sent 36 days ago, lower: undone", forwardRow(sentAt = START - 36 * DAY), maximum = false, Outcome.UNDONE),
            Flip("forward, sent 15 days ago, maximum: sent again", forwardRow(sentAt = START - 15 * DAY), maximum = true, Outcome.SENT),
            Flip("forward, sent 36 days ago, maximum: sent again", forwardRow(sentAt = START - 36 * DAY), maximum = true, Outcome.SENT),
            Flip("forward, confirmed, old did open, lower: close hastened", forwardRow(sentAt = START - DAY, confirmedAt = START - HOUR, closeAt = START + 3 * DAY), maximum = false, Outcome.HASTENED),
            Flip("forward, confirmed, old did open, maximum: as before", forwardRow(sentAt = START - DAY, confirmedAt = START - HOUR, closeAt = START + 3 * DAY), maximum = true, Outcome.NOTHING),
            Flip("back, made, not sent, lower: sent", boxRow(sentAt = 0L, closeAt = START - 1), maximum = false, Outcome.SENT),
            Flip("back, made, not sent, maximum: undone", boxRow(sentAt = 0L, closeAt = START - 1), maximum = true, Outcome.UNDONE),
            Flip("back, sent 15 days ago, lower: sent again", boxRow(sentAt = START - 15 * DAY), maximum = false, Outcome.SENT),
            Flip("back, sent 36 days ago, lower: sent again, not given up", boxRow(sentAt = START - 36 * DAY), maximum = false, Outcome.SENT),
            Flip("back, sent 15 days ago, maximum: no resend", boxRow(sentAt = START - 15 * DAY), maximum = true, Outcome.NOTHING),
            Flip("back, sent 34 days ago, maximum: kept", boxRow(sentAt = START - 34 * DAY), maximum = true, Outcome.NOTHING),
            Flip("back, sent 36 days ago, maximum: undone", boxRow(sentAt = START - 36 * DAY), maximum = true, Outcome.UNDONE),
        )
        for (flip in flips) {
            // Each row on its own: at the maximum level one sender writes a single mailbox at a time
            sender = newSender()
            val forward = flip.row.replaces != null
            givenMovingBack(flip.row, ours = if (forward) OLD else BOX, maximum = flip.maximum)
            if (forward) {
                whenever(naviaRepository.mintRatchetBundle(NEW)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
                whenever(naviaRepository.packRouted(any(), eq(OLD), any())).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
                whenever(links.sendVia(eq(NEW), any(), any())).thenReturn(AckResult.Acked)
            }
            clearInvocations(registry, links, advertiser, receiveDids, lists)
            backupMarks = 0

            sender.settle()

            val calls = org.mockito.Mockito.mockingDetails(registry).invocations
            val sent = org.mockito.Mockito.mockingDetails(links).invocations.any { it.method.name == "sendVia" }
            val undone = calls.any { it.method.name == if (forward) "clearRebind" else "clearMoveBack" }
            val hastened = calls.any { it.method.name == "setCloseAt" && (it.arguments[1] as Long) - START in 60_000L..10 * 60_000L }
            val outcome = when {
                undone -> Outcome.UNDONE
                sent -> Outcome.SENT
                hastened -> Outcome.HASTENED
                else -> Outcome.NOTHING
            }
            assertEquals(flip.name, flip.outcome, outcome)
            assertEquals("${flip.name}: only a first send puts the backups out of date", if (sent && flip.row.rebindSentAt == 0L) 1 else 0, backupMarks)
        }
    }

    @Test
    fun `the answer moves a chat back, sends the marks to the main socket, owes a resend, and keeps the mailbox until its due time`() = runTest {
        givenMovingBack(boxRow(sentAt = START - HOUR))
        whenever(naviaManager.awaitsRatchetSession(MAIN, PEER)).thenReturn(false)

        sender.settle()

        verify(conversationDao).updateParticipants(eq(CHAT), any())
        verify(messageDao).reassignWireSender(CHAT, BOX, MAIN)
        verify(naviaRepository).oweRatchetResend(MAIN, PEER)
        verify(pay).moveMarks(PEER, BOX, null)
        val closeAt = argumentCaptor<Long>()
        verify(registry).markRebindConfirmed(eq(BOX), eq(START), closeAt.capture())
        assertTrue(closeAt.firstValue - START in 2 * DAY..5 * DAY)
        verify(receiveDids, never()).discard(BOX)

        givenMovingBack(boxRow(sentAt = START - HOUR, confirmedAt = START, closeAt = START + 3 * DAY), ours = MAIN)
        now = START + DAY
        sender.settle()
        verify(registry, never()).clearMoveBack(BOX)

        now = START + 3 * DAY
        sender.settle()
        val order = inOrder(registry, receiveDids)
        order.verify(registry).closeMovedBack(eq(BOX), any())
        order.verify(receiveDids).discard(BOX)
    }

    @Test
    fun `the orphan pass leaves a mailbox that carries a move back, and a move whose chat is gone is undone`() = runTest {
        val row = boxRow(sentAt = START - HOUR)
        givenMovingBack(row)
        whenever(registry.all()).thenReturn(listOf(row))
        whenever(conversationDao.getConversationById(CHAT)).thenReturn(null)

        sender.settle()

        verify(registry, never()).setCloseAt(eq(BOX), any())
        verify(receiveDids, never()).discard(BOX)
        verify(registry).clearMoveBack(BOX)
    }

    @Test
    fun `a move back that crossed the contact's is given up with its new did closed and its keys removed`() = runTest {
        givenMovingBack(boxRow(sentAt = START - HOUR))

        assertEquals(ChatMove(BOX, MAIN), sender.unanswered(CHAT))
        sender.giveUp(CHAT)

        verify(registry).clearMoveBack(BOX)
        verify(advertiser).advertiseClosing(eq(MAIN), any())
        verify(naviaManager).removeDidKeysIfOpen(MAIN)
        verify(receiveDids, never()).discard(BOX)
    }

    @Test
    fun `a group moves back with one rebind per member from its mailbox on the mailbox's link, and the mailbox is held while a member has no session on the new did`() = runTest {
        whenever(receiveDids.usesMailboxes()).thenReturn(false)
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(emptyList())
        whenever(conversationDao.getConversationsByType("GROUP")).thenReturn(listOf(group(BOX)))
        whenever(groupMemberDao.getSelfMember(GROUP)).thenReturn(selfRow(BOX))
        whenever(groupMemberDao.getOtherMemberDids(GROUP)).thenReturn(listOf(PEER, PEER_2))
        whenever(registry.all()).thenReturn(listOf(MailboxEntity(did = BOX, conversation = GROUP, wakeKey = "k", state = "ACTIVE")))
        whenever(registry.startMoveBack(BOX, MAIN)).thenReturn(true)
        whenever(links.dial(eq(BOX), any())).thenReturn(true)
        whenever(registry.hasAny()).thenReturn(true)
        whenever(naviaManager.generateDid(any(), any())).thenReturn(MAIN)
        whenever(naviaRepository.mintRatchetBundle(MAIN)).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), eq(BOX), any())).thenReturn(Result.Success(RoutedFrame("frame", "ack")))
        whenever(links.sendVia(eq(BOX), any(), any())).thenReturn(AckResult.Acked)
        whenever(advertiser.advertise(eq(MAIN), any(), any())).thenReturn(Result.Success(Unit))

        assertTrue(sender.moveNext())

        verify(naviaRepository).packRouted(any(), eq(BOX), eq(PEER))
        verify(naviaRepository).packRouted(any(), eq(BOX), eq(PEER_2))
        verify(links, times(2)).sendVia(eq(BOX), any(), any())
        verify(links, never()).sendVia(eq(MAIN), any(), any())
        verify(advertiser, times(1)).advertise(eq(MAIN), any(), any())
        verify(registry).markBackSent(BOX, START)

        val moved = boxRow(sentAt = START, confirmedAt = START, closeAt = START + HOUR, conversation = GROUP)
        givenMovingBack(moved, maximum = false)
        whenever(conversationDao.getConversationById(GROUP)).thenReturn(group(BOX))
        whenever(groupMemberDao.getSelfMember(GROUP)).thenReturn(selfRow(MAIN))
        whenever(groupMemberDao.getOtherMemberDids(GROUP)).thenReturn(listOf(PEER, PEER_2))
        whenever(naviaManager.awaitsRatchetSession(MAIN, PEER)).thenReturn(false)
        whenever(naviaManager.awaitsRatchetSession(MAIN, PEER_2)).thenReturn(true)

        now = START + 2 * HOUR
        sender.settle()
        verify(registry, never()).closeMovedBack(eq(BOX), any())

        now = START + 31 * DAY
        sender.settle()
        verify(registry).closeMovedBack(eq(BOX), any())
        verify(receiveDids).discard(BOX)
    }

    @Test
    fun `no move starts while a call is engaged`() = runTest {
        givenChatOnMailbox()
        callEngaged.value = true

        assertFalse(sender.moveNext())

        verify(registry, never()).startMoveBack(any(), any())
        verify(naviaManager, never()).generateDid(any(), any())
    }

    @Test
    fun `only a free active mailbox of a chat that still has its own did on it is eligible to move back`() = runTest {
        fun row(did: String, conversation: String, state: String = "ACTIVE", replaces: String? = null, movesTo: String? = null) = MailboxEntity(did = did, conversation = conversation, wakeKey = did, state = state, replaces = replaces, movesTo = movesTo)
        whenever(receiveDids.usesMailboxes()).thenReturn(false)
        whenever(registry.hasAny()).thenReturn(true)
        whenever(conversationDao.getConversationsByType(any())).thenReturn(emptyList())
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(
            listOf(chat(BOX_A, id = "free"), chat(BOX_B, id = "forward"), chat(BOX_C, id = "back"), chat("did:peer:2.Ez6LSd", id = "closing"), chat("did:peer:2.Ez6LSe", id = "other"), chat(OLD, id = "main")),
        )
        whenever(registry.all()).thenReturn(
            listOf(
                row(BOX_A, "free"),
                row(BOX_B, "forward", replaces = OLD),
                row(BOX_C, "back", movesTo = MAIN),
                row("did:peer:2.Ez6LSd", "closing", state = "CLOSING"),
                row("did:peer:2.Ez6LSzzz", "other"),
            ),
        )

        assertEquals(listOf("free"), sender.unmovedBack().map { it.id })
        assertEquals(1, sender.waiting())
    }

    @Test
    fun `below the maximum level the progress counts the chats that are not on a mailbox, and the back moves that wait for the contact`() = runTest {
        whenever(registry.quietMoves()).thenReturn(emptySet())
        whenever(receiveDids.usesMailboxes()).thenReturn(false)
        whenever(registry.hasAny()).thenReturn(true)
        whenever(conversationDao.getActiveDirectConversations()).thenReturn(listOf(chat(BOX, id = "a"), chat(OLD, id = "b"), chat(BOX_A, id = "c", hidden = true)))
        whenever(registry.isMailbox(any())).thenAnswer { it.arguments[0] != OLD }
        whenever(registry.rebinding()).thenReturn(listOf(boxRow(sentAt = START, conversation = "a"), forwardRow(sentAt = START).copy(conversation = "b")))

        assertEquals(RebindProgress(moved = 1, total = 2, waiting = 1, back = true), sender.progress())
    }

    private companion object {
        const val CHAT = "chat-1"
        const val GROUP = "group-1"
        const val PEER_2 = "did:peer:2.Ez6LSpeertwo"
        const val OLD = "did:peer:2.Ez6LSold"
        const val NEW = "did:peer:2.Ez6LSnew"
        const val BOX = "did:peer:2.Ez6LSbox"
        const val MAIN = "did:peer:2.Ez6LSmain"
        const val PEER = "did:peer:2.Ez6LSpeer"
        const val PEER_DEVICE = "did:peer:2.Ez6LSpeerdevice"
        const val BOX_A = "did:peer:2.Ez6LSa"
        const val BOX_B = "did:peer:2.Ez6LSb"
        const val BOX_C = "did:peer:2.Ez6LSc"
        const val START = 1_000_000L
        const val DAY = 24L * 60 * 60 * 1000
        const val HOUR = 60L * 60 * 1000
    }

    @Test
    fun `a clock set back holds back neither a resend nor a rebind that was never sent`() = runTest {
        givenTwoUnanswered()
        now = START - 30 * DAY
        sender.settle()
        verify(links, times(1)).sendVia(any(), any(), any())

        // The turn taken before the clock moved ends with it
        now = START - 60 * DAY
        sender.settle()
        verify(links, times(2)).sendVia(any(), any(), any())

        whenever(registry.rebinding()).thenReturn(listOf(leftover(START + 10 * 60_000L)))
        sender.settle()
        verify(registry).setCloseAt(NEW, now + 10 * 60_000L)
    }
}
