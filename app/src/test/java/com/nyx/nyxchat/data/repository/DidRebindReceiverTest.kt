package com.nyx.nyxchat.data.repository

import android.database.sqlite.SQLiteFullException
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.rebind.ChatMove
import com.nyx.nyxchat.domain.rebind.ChatMoves
import com.nyx.nyxchat.domain.rebind.GroupMoveLeave
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class DidRebindReceiverTest {

    private val conversationDao: ConversationDao = mock()
    private val contactDao: ContactDao = mock()
    private val messageDao: MessageDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val groupInviteDao: GroupInviteDao = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val mediatorDids: MediatorDidRepository = mock()
    private val deviceLists: DeviceListsRepository = mock()
    private val advertiser: MediatorAuthAdvertiser = mock()
    private val groups: GroupRepository = mock()
    private var moves: GroupMoveLeave = GroupMoveLeave.None
    private var unanswered: ChatMove? = null
    private val events = mutableListOf<String>()
    private var backupMarks = 0
    private val chatMoves = object : ChatMoves {
        override suspend fun <T> holdingMoves(block: suspend () -> T): T = block()

        override suspend fun unanswered(conversationId: String) = unanswered

        override suspend fun giveUp(conversationId: String) {
            events += "give up"
        }
    }
    private val receiver = DidRebindReceiver(conversationDao, contactDao, messageDao, groupMemberDao, groupInviteDao, mock<GroupRosterOutboxDao>(), mock<GroupLeaveOutboxDao>(), mock<GroupRemoveOutboxDao>(), dagger.Lazy { moves }, mock<PayFunding>(), RosterLock(), naviaRepository, mediatorDids, deviceLists, dagger.Lazy<ChatMoves> { chatMoves }, dagger.Lazy { advertiser }, dagger.Lazy { groups }, { backupMarks++ })

    private suspend fun givenChat(ours: String = OURS) {
        val chat = Conversation(
            id = CHAT,
            name = "Peer",
            participants = listOf(
                Participant(ours, "", null, ParticipantRole.MEMBER, 0L, true),
                Participant(OLD, "Peer", null, ParticipantRole.MEMBER, 0L, false),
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
        )
        whenever(conversationDao.findPeerConversationCandidates(OLD)).thenReturn(listOf(ConversationMapper.toEntity(chat)))
        whenever(conversationDao.findAnyConversationCandidates(any())).thenReturn(emptyList())
        whenever(groupMemberDao.findMemberByGroupDid(any())).thenReturn(null)
        whenever(mediatorDids.getOwnMediatorDid()).thenReturn("did:peer:2.Ez6LSmediator")
        whenever(messageDao.getQuotingRowsOf(any())).thenReturn(emptyList())
        naviaRepository.stub {
            onBlocking { rebindRatchetPeer(any(), any(), any(), any(), any()) } doSuspendableAnswer {
                it.getArgument<suspend () -> Unit>(4)()
                Result.Success(Unit)
            }
        }
    }

    private fun frame(rk: JSONObject, to: String = OURS): String = JSONObject()
        .put("type", "https://didcomm.org/navia/1.0/did-rebind")
        .put("channel", "ratchet")
        .put("from", OLD)
        .put("to", org.json.JSONArray().put(to))
        .put("body", JSONObject().put("did", NEW).put("rk", rk))
        .toString()

    @Test
    fun `a rebind without the post-quantum prekey is refused and one with it starts a session from the whole bundle`() = runTest {
        givenChat()
        val classicalOnly = TEST_PEER_BUNDLE.encoded().apply { remove(PeerBundle.FIELD_KEM) }

        receiver.applyReceived(frame(classicalOnly))
        verify(naviaRepository, never()).rebindRatchetPeer(any(), any(), any(), any(), any())

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))
        val bundle = argumentCaptor<PeerBundle>()
        verify(naviaRepository, times(1)).rebindRatchetPeer(eq(OURS), eq(OLD), eq(NEW), bundle.capture(), any())
        assertEquals(PeerBundle.KEM_BYTES, bundle.firstValue.kem.size)
    }

    @Test
    fun `the contact's participant keeps the DID it moved away from and the time of its move`() = runTest {
        givenChat()
        whenever(messageDao.getQuotingRowsOf(any())).thenReturn(emptyList())
        whenever(naviaRepository.rebindRatchetPeer(any(), any(), any(), any(), any())).doSuspendableAnswer {
            it.getArgument<suspend () -> Unit>(4)()
            Result.Success(Unit)
        }

        receiver.applyReceived(JSONObject(frame(TEST_PEER_BUNDLE.encoded())).put("created_time", 1_700_000_000L).toString())

        val stored = argumentCaptor<String>()
        verify(conversationDao).updateParticipants(eq(CHAT), stored.capture())
        val contact = ConversationMapper.deserializeParticipants(stored.firstValue).single { !it.isCurrentUser }
        assertEquals(listOf(NEW, OLD, 1_700_000_000_000L), listOf(contact.userId, contact.formerDid, contact.formerUntil))
    }

    @Test
    fun `the list that comes with a rebind is handed to the device lists in the write that moves the chat, and a move without it fails`() = runTest {
        givenChat()
        val list = byteArrayOf(5, 6, 7)
        val body = JSONObject(frame(TEST_PEER_BUNDLE.encoded())).getJSONObject("body").put("devices", com.nyx.nyxchat.utils.Base64Url.encode(list))

        receiver.applyReceived(JSONObject(frame(TEST_PEER_BUNDLE.encoded())).put("body", body).toString())

        verify(deviceLists).applyRebound(eq(OURS), eq(OLD), eq(NEW), org.mockito.kotlin.argThat { contentEquals(list) })

        whenever(deviceLists.applyRebound(any(), any(), any(), any())).thenThrow(SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)"))
        assertTrue(runCatching { receiver.applyReceived(JSONObject(frame(TEST_PEER_BUNDLE.encoded())).put("body", body).toString()) }.isFailure)
    }

    @Test
    fun `a contact's move takes the contact row and the group members they are tied to along to the new did`() = runTest {
        givenChat()

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))

        verify(contactDao).setDid(CHAT, NEW)
        verify(groupInviteDao).repointInviteePairwise(OLD, NEW)
        verify(groupInviteDao).repointInviterPairwise(OLD, NEW)
    }

    @Test
    fun `after a contact's move is applied our did is advertised as changed, and after a refused one it is not`() = runTest {
        givenChat()
        val classicalOnly = TEST_PEER_BUNDLE.encoded().apply { remove(PeerBundle.FIELD_KEM) }

        receiver.applyReceived(frame(classicalOnly))
        verify(advertiser, never()).advertiseLater(any())
        assertEquals(0, backupMarks)

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))
        verify(advertiser).advertiseLater(OURS)
        assertEquals("a backup from before the move is out of date", 1, backupMarks)
    }

    @Test
    fun `a rebind with no list leaves the device lists to retire the old root's devices`() = runTest {
        givenChat()

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))

        verify(deviceLists).applyRebound(OURS, OLD, NEW, null)
    }

    @Test
    fun `a rebind that came through a device did is dropped`() = runTest {
        givenChat()

        receiver.applyReceived(JSONObject(frame(TEST_PEER_BUNDLE.encoded())).put("via", "did:peer:2.Ez6LSdevice").toString())

        verify(naviaRepository, never()).rebindRatchetPeer(any(), any(), any(), any(), any())
    }

    @Test
    fun `a rebind that is refused touches no device list`() = runTest {
        givenChat()
        val classicalOnly = TEST_PEER_BUNDLE.encoded().apply { remove(PeerBundle.FIELD_KEM) }

        receiver.applyReceived(frame(classicalOnly))

        verify(deviceLists, never()).applyRebound(any(), any(), any(), any())
    }

    @Test
    fun `a replay finds no chat with the old did and changes nothing`() = runTest {
        givenChat()
        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))
        whenever(conversationDao.findPeerConversationCandidates(OLD)).thenReturn(emptyList())

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))

        verify(naviaRepository, times(1)).rebindRatchetPeer(any(), any(), any(), any(), any())
    }

    @Test
    fun `when both ends moved at once, the end whose old did sorts first keeps its move and the other takes the contact's first`() = runTest {
        data class Case(val ours: String, val keepsOwn: Boolean)
        // OLD sorts after FIRST and before OURS
        listOf(Case(FIRST, keepsOwn = true), Case(OURS, keepsOwn = false)).forEach { case ->
            events.clear()
            givenChat(case.ours)
            whenever(naviaRepository.rebindRatchetPeer(any(), any(), any(), any(), any())).thenAnswer {
                events += "apply"
                Result.Success(Unit)
            }
            unanswered = ChatMove(case.ours, OURS_NEW)

            receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded(), to = case.ours))

            assertEquals("$case", if (case.keepsOwn) emptyList() else listOf("apply", "give up"), events)
        }
    }

    @Test
    fun `a contact who took our move before we saw their answer moves on through our new did, and our move stays`() = runTest {
        givenChat()
        unanswered = ChatMove(OURS, OURS_NEW)

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded(), to = OURS_NEW))

        assertEquals(emptyList<String>(), events)
        verify(naviaRepository).rebindRatchetPeer(eq(OURS_NEW), eq(OLD), eq(NEW), any(), any())
    }

    private suspend fun givenGroup() {
        val group = Conversation(
            id = GROUP,
            name = "Group",
            participants = listOf(
                Participant(OURS, "", null, ParticipantRole.MEMBER, 0L, true),
                Participant(OLD, "Peer", null, ParticipantRole.MEMBER, 0L, false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            mutedUntil = null,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        )
        // The peer query holds direct and whistle rows only, as its SQL does: a group is found by the any-type query
        whenever(conversationDao.findPeerConversationCandidates(OLD)).thenReturn(emptyList())
        whenever(conversationDao.findAnyConversationCandidates(any())).thenReturn(emptyList())
        whenever(conversationDao.findAnyConversationCandidates(OLD)).thenReturn(listOf(ConversationMapper.toEntity(group)))
        whenever(groupMemberDao.findMemberByGroupDid(any())).thenReturn(null)
        whenever(groupMemberDao.getOurGroupDid(GROUP)).thenReturn(OURS)
        whenever(groupMemberDao.getMember(GROUP, OLD)).thenReturn(GroupMemberEntity(groupId = GROUP, groupDid = OLD, displayName = "Peer", addedAt = 0L))
        whenever(mediatorDids.getOwnMediatorDid()).thenReturn("did:peer:2.Ez6LSmediator")
        whenever(messageDao.getQuotingRowsOf(any())).thenReturn(emptyList())
        whenever(conversationDao.getConversationById(GROUP)).thenReturn(ConversationMapper.toEntity(group))
        whenever(groupMemberDao.getMembersForGroupSnapshot(GROUP)).thenReturn(emptyList())
        whenever(naviaRepository.rebindRatchetPeer(any(), any(), any(), any(), any())).thenAnswer {
            kotlinx.coroutines.runBlocking { (it.arguments[4] as suspend () -> Unit)() }
            Result.Success(Unit)
        }
    }

    @Test
    fun `a group member's move files the row, its messages and the queue under the new did and keeps the old one as a tombstone`() = runTest {
        givenGroup()

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))

        verify(groupMemberDao).renameMemberDid(GROUP, OLD, NEW)
        val tombstone = argumentCaptor<GroupMemberEntity>()
        verify(groupMemberDao).insertMember(tombstone.capture())
        assertEquals(OLD, tombstone.firstValue.groupDid)
        assertEquals("MOVED", tombstone.firstValue.leftReason)
        verify(messageDao).reassignWireSender(GROUP, OLD, NEW)
        // A leave may have named the new DID as the admin before it was known here
        verify(groups).settleAdmin(GROUP)
        verify(conversationDao).updateConversation(any())
    }

    @Test
    fun `a move from a DID that is not a current member of the group changes nothing`() = runTest {
        givenGroup()
        whenever(groupMemberDao.getMember(GROUP, OLD)).thenReturn(GroupMemberEntity(groupId = GROUP, groupDid = OLD, displayName = "Peer", addedAt = 0L, leftAt = 1L, leftReason = "MOVED"))

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))

        verify(naviaRepository, never()).rebindRatchetPeer(any(), any(), any(), any(), any())
        verify(groupMemberDao, never()).renameMemberDid(any(), any(), any())
    }

    @Test
    fun `a move addressed to the new did of our own pending move is taken, and one to a did that is not ours is not`() = runTest {
        givenGroup()
        moves = object : GroupMoveLeave {
            override suspend fun ownMoveEnds(groupId: String) = listOf(OURS, OURS_NEW)

            override suspend fun beforeLeave(groupId: String) = Unit

            override suspend fun leaveRoutes(groupId: String, ourDid: String, recipients: List<String>) = emptyMap<String, List<com.nyx.nyxchat.domain.rebind.LeaveRoute>>()
        }

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded(), to = "did:peer:2.Ez6LSstranger"))
        verify(naviaRepository, never()).rebindRatchetPeer(any(), any(), any(), any(), any())

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded(), to = OURS_NEW))
        verify(naviaRepository).rebindRatchetPeer(eq(OURS_NEW), eq(OLD), eq(NEW), any(), any())
    }

    @Test
    fun `a roster that named the new did first does not refuse the move, the old row only becomes the tombstone`() = runTest {
        givenGroup()
        val named = GroupMemberEntity(groupId = GROUP, groupDid = NEW, displayName = "Peer", addedAt = 0L)
        whenever(groupMemberDao.getMember(GROUP, NEW)).thenReturn(named)
        whenever(groupMemberDao.findMemberByGroupDid(NEW)).thenReturn(named)

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))

        verify(groupMemberDao).retireInto(eq(GROUP), eq(OLD), eq(NEW), any())
        verify(groupMemberDao, never()).renameMemberDid(any(), any(), any())
    }

    @Test
    fun `a move to a did that another group holds is refused`() = runTest {
        givenGroup()
        whenever(groupMemberDao.findMemberByGroupDid(NEW)).thenReturn(GroupMemberEntity(groupId = "other", groupDid = NEW, displayName = "x", addedAt = 0L))

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))

        verify(naviaRepository, never()).rebindRatchetPeer(any(), any(), any(), any(), any())
    }

    @Test
    fun `a move to the DID the contact of another chat moved away from is refused`() = runTest {
        givenChat()
        val participants = listOf(
            Participant(OURS_NEW, "", null, ParticipantRole.MEMBER, 0L, true),
            Participant(FIRST, "Other", null, ParticipantRole.MEMBER, 0L, false, formerDid = NEW, formerUntil = 1L),
        )
        val other = Conversation(id = "chat-2", name = "Other", participants = participants, lastMessage = null, unreadCount = 0, isPinned = false, mutedUntil = null, createdAt = 0L, updatedAt = 0L, type = ConversationType.DIRECT, status = ConversationStatus.ACTIVE, avatarUrl = null)
        whenever(conversationDao.findAnyConversationCandidates(NEW)).thenReturn(listOf(ConversationMapper.toEntity(other)))

        receiver.applyReceived(frame(TEST_PEER_BUNDLE.encoded()))

        verify(naviaRepository, never()).rebindRatchetPeer(any(), any(), any(), any(), any())
    }

    private companion object {
        const val OURS_NEW = "did:peer:2.Ez6LSoursnew"
        const val FIRST = "did:peer:2.Ez6LSfirst"
        const val GROUP = "group-1"
        const val CHAT = "chat-1"
        const val OURS = "did:peer:2.Ez6LSours"
        const val OLD = "did:peer:2.Ez6LSold"
        const val NEW = "did:peer:2.Ez6LSnew"
    }
}
