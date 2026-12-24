package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.routed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A group member shows the picture and the nickname of the contact an invite tied its group DID to; neither leaves the phone or the hidden chats. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplMemberPictureTest {

    private companion object {
        const val GROUP_ID = "group-1"
        const val CONTACT_CHAT = "direct-1"
        const val CONTACT_DID = "did:key:zContact"
        const val LINKED = "did:key:zLinkedGroupDid"
        const val UNLINKED = "did:key:zUnlinkedGroupDid"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var repository: GroupRepositoryImpl

    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = GroupRepositoryImpl(
            groupInviteDao = database.groupInviteDao(),
            groupMemberDao = database.groupMemberDao(),
            groupRosterOutboxDao = database.groupRosterOutboxDao(),
            groupLeaveOutboxDao = database.groupLeaveOutboxDao(),
            groupRemoveOutboxDao = database.groupRemoveOutboxDao(),
            groupInviteAnswerOutboxDao = database.groupInviteAnswerOutboxDao(),
            groupPendingRemovalDao = database.groupPendingRemovalDao(),
            groupPendingFrameDao = database.groupPendingFrameDao(),
            endedGroupMembershipDao = database.endedGroupMembershipDao(),
            conversationDao = database.conversationDao(),
            messageDao = database.messageDao(),
            naviaManager = naviaManager,
            naviaRepository = mock<NaviaRepository>(),
            webSocketRepository = webSocketRepository,
            userRepository = mock<UserRepository>(),
            transaction = database.transactionRunner(),
            mediatorAuthAdvertiser = mock<MediatorAuthAdvertiser>(),
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(naviaManager),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun givenContact(hidden: Boolean = false) {
        val participants = listOf(Participant(CONTACT_DID, "Ana", null, ParticipantRole.MEMBER, 0L, false))
        val chat = ConversationMapper.toEntity(Conversation(CONTACT_CHAT, null, participants, null, 0, false, 0, 0, ConversationType.DIRECT, ConversationStatus.ACTIVE, null))
        database.conversationDao().insertConversation(chat.copy(hasAvatar = true, avatarRev = 5, isHidden = hidden))
        database.contactDao().insertContact(ContactEntity(CONTACT_CHAT, "Ana", CONTACT_DID, nickname = "Mum"))
        database.groupInviteDao().insertGroupInvite(GroupInviteEntity("i1", GROUP_ID, CONTACT_DID, "did:key:zUs", "nonce", "Ana", 0L, "ACCEPTED", accepterGroupDid = LINKED))
        for (did in listOf(LINKED, UNLINKED)) database.groupMemberDao().insertMember(GroupMemberEntity(GROUP_ID, did, "Name", addedAt = 0))
    }

    private suspend fun members() = repository.getGroupMembers(GROUP_ID).first().associateBy { it.groupDid }

    @Test
    fun `a member an invite tied to a contact shows the contact's picture and nickname, and an unlinked one shows neither`() = runTest {
        givenContact()

        assertEquals(GroupMember("Name", LINKED, picture = AvatarRef(CONTACT_CHAT, 5), chatId = CONTACT_CHAT, nickname = "Mum"), members()[LINKED])
        assertEquals(GroupMember("Name", UNLINKED), members()[UNLINKED])
        assertEquals(mapOf(LINKED to "Mum"), repository.getMemberNicknames())
    }

    @Test
    fun `a new picture, a new nickname and hiding the chat reach an open member list`() = runTest {
        givenContact()
        val linked = repository.getGroupMembers(GROUP_ID).map { all -> all.single { it.groupDid == LINKED } }

        val seen = async(Dispatchers.Default) { linked.first { it.picture?.rev == 6L && it.nickname == "Mama" } }
        database.conversationDao().getConversationById(CONTACT_CHAT)!!.let { database.conversationDao().updateConversation(it.copy(avatarRev = 6)) }
        database.contactDao().setNickname(CONTACT_CHAT, "Mama")
        assertEquals(CONTACT_CHAT, seen.await().avatarSeed)

        val hidden = async(Dispatchers.Default) { linked.first { it.nickname == null } }
        database.conversationDao().setHidden(listOf(CONTACT_CHAT), true)
        assertEquals(GroupMember("Name", LINKED), hidden.await())
    }

    @Test
    fun `the contact of a hidden or deleted chat is a member like any other we have no chat with`() = runTest {
        givenContact(hidden = true)
        givenInviteFromContact()

        for (deleted in listOf(false, true)) {
            if (deleted) database.conversationDao().deleteConversationById(CONTACT_CHAT)

            assertEquals(GroupMember("Name", LINKED), members()[LINKED])
            assertEquals(LINKED, members().getValue(LINKED).avatarSeed)
            assertEquals(emptyMap<String, String>(), repository.getMemberNicknames())
            assertEquals("Anna", repository.getPendingIncomingInvites().first().single().shownInviterName)
        }
    }

    @Test
    fun `an invite shows the inviter's nickname and keeps their own name for the group`() = runTest {
        givenContact()
        givenInviteFromContact()

        val invite = repository.getPendingIncomingInvites().first().single()
        assertEquals("Mum", invite.shownInviterName)
        assertEquals("Ana", invite.inviterName)
        assertEquals("Ana", database.groupInviteDao().getPendingIncomingInvitesSnapshot().single().inviterName)
    }

    @Test
    fun `the member list we send names a contact by their own name`() = runTest {
        givenContact()
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false)
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        database.groupMemberDao().insertMember(GroupMemberEntity(GROUP_ID, "did:key:zUs", "Me", isSelf = true, addedAt = 0))
        database.groupRosterOutboxDao().enqueue(listOf(GroupRosterOutboxEntity(GROUP_ID, UNLINKED, 0)))

        repository.broadcastMemberList(GROUP_ID)

        val sent = argumentCaptor<String>()
        verify(naviaManager).packRouted(sent.capture(), any(), any())
        assertTrue(sent.firstValue, "\"Name\"" in sent.firstValue && LINKED in sent.firstValue)
        assertFalse("Mum" in sent.firstValue)
    }

    private suspend fun givenInviteFromContact() = repository.storeIncomingInvite(
        IncomingGroupInvite("group-2", "did:key:zInviterGroupDid", CONTACT_DID, "Anna", "nonce-2", receivedAt = 1, groupName = "Trip"),
    ).getOrThrow()
}
