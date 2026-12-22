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
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The system lines a group writes when its membership changes, over an in-memory database: one
 * line, in the transaction that changes the member table, only on the outcome that wrote the
 * change, stamped with the time the mediator received the frame, and without a trace on the
 * conversation's timestamp or unread count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplMemberLinesTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
        const val DAVE_GROUP_DID = "did:key:zDaveGroupDid000000000"
        const val MALLORY_GROUP_DID = "did:key:zMalloryGroupDid00000"
        const val NONCE = "nonce-1"
        const val RECEIVED_AT = 5_000_000L
        const val CONVERSATION_AT = 4_000L
    }

    private lateinit var database: TestAppDatabase
    private lateinit var repository: GroupRepositoryImpl

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val socket = mock<WebSocketRepository>()
        whenever(socket.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(socket.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        val navia = mock<NaviaManager>()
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
            naviaManager = navia,
            naviaRepository = mock<NaviaRepository>(),
            webSocketRepository = socket,
            userRepository = mock<UserRepository>(),
            transaction = database.transactionRunner(),
            mediatorAuthAdvertiser = mock<MediatorAuthAdvertiser>(),
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(navia),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should write one line per membership change, once, and none for what changed nothing`() = runTest {
        // Given a group Bob created, with Bob and Carol in it
        givenGroup(creator = BOB_GROUP_DID, others = listOf(BOB_GROUP_DID to "Bobo", CAROL_GROUP_DID to "Caty"))

        // action, expected lines after it
        val steps: List<Pair<suspend () -> Unit, List<SystemLine.MemberChanged>>> = listOf(
            suspend {
                repository.recordMemberLeft(GROUP_ID, CAROL_GROUP_DID, RECEIVED_AT).getOrThrow()
                Unit
            } to
                listOf(line(SystemLine.MemberEvent.LEFT, CAROL_GROUP_DID)),
            suspend {
                repository.recordMemberLeft(GROUP_ID, CAROL_GROUP_DID, RECEIVED_AT).getOrThrow()
                Unit
            } to
                listOf(line(SystemLine.MemberEvent.LEFT, CAROL_GROUP_DID)),
            suspend {
                repository.recordMemberLeft(GROUP_ID, MALLORY_GROUP_DID, RECEIVED_AT).getOrThrow()
                Unit
            } to
                listOf(line(SystemLine.MemberEvent.LEFT, CAROL_GROUP_DID)),
            suspend {
                repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, OUR_GROUP_DID, RECEIVED_AT).getOrThrow()
                Unit
            } to
                listOf(line(SystemLine.MemberEvent.LEFT, CAROL_GROUP_DID)),
        )
        for ((action, expected) in steps) {
            action()
            assertEquals(expected, memberLines())
        }
        assertEquals(RECEIVED_AT, lineRows().single().timestamp)
    }

    @Test
    fun `should write one removed line, by the creator, and none for a repeat or an unknown member`() = runTest {
        givenGroup(creator = BOB_GROUP_DID, others = listOf(BOB_GROUP_DID to "Bobo", CAROL_GROUP_DID to "Caty"))
        val removed = line(SystemLine.MemberEvent.REMOVED, CAROL_GROUP_DID, by = BOB_GROUP_DID)

        repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID, RECEIVED_AT).getOrThrow()
        assertEquals(listOf(removed), memberLines())

        repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID, RECEIVED_AT).getOrThrow()
        repository.recordMemberLeft(GROUP_ID, CAROL_GROUP_DID, RECEIVED_AT).getOrThrow()
        assertEquals(listOf(removed), memberLines())

        repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, MALLORY_GROUP_DID, RECEIVED_AT).getOrThrow()
        assertEquals(listOf(removed), memberLines())
        assertEquals(RECEIVED_AT, lineRows().single().timestamp)
        assertConversationUntouched()
    }

    @Test
    fun `should write the removal we make as the creator with our DID as the remover`() = runTest {
        givenGroup(creator = OUR_GROUP_DID, others = listOf(BOB_GROUP_DID to "Bobo", CAROL_GROUP_DID to "Caty"))

        repository.removeMember(GROUP_ID, CAROL_GROUP_DID).getOrThrow()
        repository.removeMember(GROUP_ID, CAROL_GROUP_DID)

        assertEquals(listOf(line(SystemLine.MemberEvent.REMOVED, CAROL_GROUP_DID, by = OUR_GROUP_DID)), memberLines())
        assertConversationUntouched()
    }

    @Test
    fun `should write one joined line for an accept of our invite and none for the same accept again`() = runTest {
        givenGroup(creator = OUR_GROUP_DID, others = listOf(BOB_GROUP_DID to "Bobo"))
        database.groupInviteDao().insertGroupInvite(
            GroupInviteEntity(
                id = "outgoing-1",
                groupId = GROUP_ID,
                inviteePairwiseDid = "did:key:zInviteePairwise00000",
                inviterGroupDid = OUR_GROUP_DID,
                nonce = NONCE,
                contactName = "Dave",
                createdAt = 1_000L,
                status = "PENDING",
            ),
        )

        repository.markInviteAccepted(NONCE, DAVE_GROUP_DID, "Dave", receivedAt = RECEIVED_AT).getOrThrow()
        assertEquals(listOf(line(SystemLine.MemberEvent.JOINED, DAVE_GROUP_DID)), memberLines())

        repository.markInviteAccepted(NONCE, DAVE_GROUP_DID, "Dave", receivedAt = RECEIVED_AT)
        assertEquals(listOf(line(SystemLine.MemberEvent.JOINED, DAVE_GROUP_DID)), memberLines())
        assertEquals(RECEIVED_AT, lineRows().single().timestamp)
        assertConversationUntouched()
    }

    @Test
    fun `should write a joined line only for a member the roster lists after us, and only once`() = runTest {
        // Given Bob sends the roster; Carol predates us and Dave joined after us
        givenGroup(creator = BOB_GROUP_DID, others = listOf(BOB_GROUP_DID to "Bobo"))
        val roster = listOf(
            GroupMember("Bobo", BOB_GROUP_DID, isAdmin = true),
            GroupMember("Caty", CAROL_GROUP_DID),
            GroupMember("Alice", OUR_GROUP_DID),
            GroupMember("Dave", DAVE_GROUP_DID),
        )

        repository.updateGroupMembers(GROUP_ID, BOB_GROUP_DID, roster, RECEIVED_AT).getOrThrow()
        assertEquals(listOf(line(SystemLine.MemberEvent.JOINED, DAVE_GROUP_DID)), memberLines())
        assertEquals(RECEIVED_AT, lineRows().single().timestamp)

        repository.updateGroupMembers(GROUP_ID, BOB_GROUP_DID, roster, RECEIVED_AT).getOrThrow()
        assertEquals(listOf(line(SystemLine.MemberEvent.JOINED, DAVE_GROUP_DID)), memberLines())
        assertConversationUntouched()
    }

    @Test
    fun `should write no line for a roster whose new member is listed before us`() = runTest {
        givenGroup(creator = BOB_GROUP_DID, others = listOf(BOB_GROUP_DID to "Bobo"))

        repository.updateGroupMembers(
            GROUP_ID,
            BOB_GROUP_DID,
            listOf(GroupMember("Bobo", BOB_GROUP_DID, isAdmin = true), GroupMember("Dave", DAVE_GROUP_DID), GroupMember("Alice", OUR_GROUP_DID)),
            RECEIVED_AT,
        ).getOrThrow()

        assertEquals(emptyList<SystemLine.MemberChanged>(), memberLines())
    }

    @Test
    fun `should write no line and keep the change when the group has no conversation here`() = runTest {
        givenGroup(creator = BOB_GROUP_DID, others = listOf(BOB_GROUP_DID to "Bobo", CAROL_GROUP_DID to "Caty"), withConversation = false)

        val outcome = repository.recordMemberLeft(GROUP_ID, CAROL_GROUP_DID, RECEIVED_AT)

        assertEquals(true, outcome.isSuccess)
        assertEquals("LEFT", database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftReason)
    }

    private fun line(event: SystemLine.MemberEvent, did: String, by: String? = null) = SystemLine.MemberChanged(event, did, by)

    private suspend fun lineRows() = database.messageDao().getMessagesForConversation(GROUP_ID).first().filter { it.type == MessageType.SYSTEM.name }

    private suspend fun memberLines(): List<SystemLine.MemberChanged> = lineRows().mapNotNull { SystemLineCodec.decode(it.content) as? SystemLine.MemberChanged }

    private suspend fun assertConversationUntouched() {
        val conversation = database.conversationDao().getConversationById(GROUP_ID)!!
        assertEquals(CONVERSATION_AT, conversation.timestamp)
        assertEquals(0, conversation.unreadCount)
    }

    private suspend fun givenGroup(creator: String, others: List<Pair<String, String>>, withConversation: Boolean = true) {
        val members = database.groupMemberDao()
        members.insertMember(member(OUR_GROUP_DID, "Alice", isSelf = true, addedAt = 1_000L, adminDid = creator))
        others.forEachIndexed { index, (did, name) -> members.insertMember(member(did, name, isSelf = false, addedAt = 2_000L + index)) }
        if (!withConversation) return

        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = GROUP_ID,
                    name = "Projekat",
                    participants = listOf(participant(OUR_GROUP_DID, "Alice", isCurrentUser = true)) + others.map { (did, name) -> participant(did, name) },
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 1_000L,
                    updatedAt = CONVERSATION_AT,
                    type = ConversationType.GROUP,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                ),
            ),
        )
    }

    private fun member(did: String, name: String, isSelf: Boolean, addedAt: Long, adminDid: String? = null) = GroupMemberEntity(
        groupId = GROUP_ID,
        groupDid = did,
        displayName = name,
        isSelf = isSelf,
        addedAt = addedAt,
        addedByDid = null,
        adminDid = adminDid,
    )

    private fun participant(did: String, name: String, isCurrentUser: Boolean = false) = Participant(
        userId = did,
        displayName = name,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 1_000L,
        isCurrentUser = isCurrentUser,
    )
}
