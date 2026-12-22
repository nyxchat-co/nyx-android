package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A group member shows the picture of the contact an invite tied its group DID to, and no one else's. */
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

    @Test
    fun `a member an invite tied to a contact shows the contact's picture and an unlinked one shows none`() = runTest {
        val participants = listOf(Participant(CONTACT_DID, "Ana", null, ParticipantRole.MEMBER, 0L, false))
        val chat = ConversationMapper.toEntity(Conversation(CONTACT_CHAT, null, participants, null, 0, false, 0, 0, ConversationType.DIRECT, ConversationStatus.ACTIVE, null))
        database.conversationDao().insertConversation(chat.copy(hasAvatar = true, avatarRev = 5))
        database.groupInviteDao().insertGroupInvite(GroupInviteEntity("i1", GROUP_ID, CONTACT_DID, "did:key:zUs", "nonce", "Ana", 0L, "ACCEPTED", accepterGroupDid = LINKED))
        for (did in listOf(LINKED, UNLINKED)) database.groupMemberDao().insertMember(GroupMemberEntity(GROUP_ID, did, "Name", addedAt = 0))

        val members = repository.getGroupMembers(GROUP_ID).first().associateBy { it.groupDid }

        assertEquals(AvatarRef(CONTACT_CHAT, 5), members.getValue(LINKED).picture)
        assertNull(members.getValue(UNLINKED).picture)
    }
}
