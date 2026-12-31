package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Covers conversation-level operations: deleting a conversation, muting it, the unread stream
 * that feeds the bottom-bar badge, the PENDING rows an INVITE-ACCEPT can bind to, folding the
 * leftover ones into the row that went live, and which row a sender's message is routed to.
 *
 * The delete is the interesting one — a group conversation's id doubles as the protocol
 * `group_id`, so its rows live in four more tables that the cascade does not reach: members,
 * outgoing and incoming invites, and the roster outbox.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MessageRepositoryImplConversationTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val messageDao: MessageDao = mock()
    private val chatDeleteOutboxDao: com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val groupInviteDao: GroupInviteDao = mock()
    private val groupRosterOutboxDao: GroupRosterOutboxDao = mock()
    private val contactDao: ContactDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock()

    /**
     * Runs the block inline — the atomicity itself belongs to Room, not to this logic — while
     * tracking nesting so a test can assert the writes happen *inside* the transaction.
     */
    private var transactionDepth = 0

    /** How many transactions were opened, so a test can assert that none was. */
    private var transactionsOpened = 0
    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R {
            transactionsOpened++
            transactionDepth++
            return try {
                block()
            } finally {
                transactionDepth--
            }
        }
    }

    private val repository = MessageRepositoryImpl(
        messageDao = messageDao,
        conversationDao = conversationDao,
        groupMemberDao = groupMemberDao,
        groupInviteDao = groupInviteDao,
        groupRosterOutboxDao = groupRosterOutboxDao,
        contactDao = contactDao,
        naviaManager = naviaManager,
        webSocketRepository = webSocketRepository,
        groupRepository = groupRepository,
        transaction = transaction,
        mediatorAuthAdvertiser = mock(),
        chatDeleteOutboxDao = chatDeleteOutboxDao,
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
    )

    @Before
    fun setUp() {
        // A group lists no other member, and no other row lists a DID, unless a test says
        // otherwise. A mock's suspend function answers null, which the delete would read as a list.
        runBlocking {
            whenever(groupMemberDao.getOtherMemberDids(any())).thenReturn(emptyList())
            whenever(groupMemberDao.getGroupDidsOutside(any())).thenReturn(emptyList())
            whenever(conversationDao.getParticipantsOfOtherConversations(any())).thenReturn(emptyList())
        }
    }

    @Test
    fun `should delete messages and the conversation row for a direct chat`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(conversationEntity(ConversationType.DIRECT))

        // When
        repository.deleteConversation(CONVERSATION_ID)

        // Then
        verify(messageDao).deleteMessagesForConversation(CONVERSATION_ID)
        verify(conversationDao).deleteConversationById(CONVERSATION_ID)
        // What waits for our other devices of its messages goes with them
        verify(messageDao).deleteSyncCopiesIn(CONVERSATION_ID)
        verify(messageDao).deleteRelayedDeletesIn(CONVERSATION_ID)
    }

    @Test
    fun `should queue the peer's delete for an active direct chat only, with both DIDs`() = runTest {
        val participants = listOf(
            com.nyx.nyxchat.domain.model.Participant(SELF_DID, "Me", null, com.nyx.nyxchat.domain.model.ParticipantRole.MEMBER, 0L, true),
            com.nyx.nyxchat.domain.model.Participant(PEER_DID, "Peer", null, com.nyx.nyxchat.domain.model.ParticipantRole.MEMBER, 0L, false),
        )
        val direct = conversationEntity(ConversationType.DIRECT).copy(
            participants = com.nyx.nyxchat.data.local.database.mapper.ConversationMapper.toEntity(
                com.nyx.nyxchat.domain.model.Conversation(CONVERSATION_ID, null, participants, null, 0, false, 0L, 0L, ConversationType.DIRECT, com.nyx.nyxchat.domain.model.ConversationStatus.ACTIVE, null),
            ).participants,
        )
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(direct)

        repository.deleteConversation(CONVERSATION_ID, forEveryone = true)
        repository.deleteConversation(CONVERSATION_ID)

        val queued = org.mockito.kotlin.argumentCaptor<com.nyx.nyxchat.data.local.database.entity.ChatDeleteOutboxEntity>()
        verify(chatDeleteOutboxDao, org.mockito.kotlin.times(1)).enqueue(queued.capture())
        assertEquals(SELF_DID to PEER_DID, queued.firstValue.ourDid to queued.firstValue.peerDid)
    }

    @Test
    fun `should leave the group tables alone when deleting a direct chat`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(conversationEntity(ConversationType.DIRECT))

        // When
        repository.deleteConversation(CONVERSATION_ID)

        // Then
        verifyNoInteractions(groupMemberDao)
        verifyNoInteractions(groupInviteDao)
        verifyNoInteractions(groupRosterOutboxDao)
    }

    @Test
    fun `should also clear members and invites when deleting a group`() = runTest {
        // Given - a group conversation, whose id is the protocol group_id
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(conversationEntity(ConversationType.GROUP))

        // When
        repository.deleteConversation(CONVERSATION_ID)

        // Then
        verify(groupMemberDao).deleteAllMembersForGroup(CONVERSATION_ID)
        verify(groupInviteDao).deleteInvitesForGroup(CONVERSATION_ID)
        verify(groupInviteDao).deleteIncomingInvitesForGroup(CONVERSATION_ID)
        verify(conversationDao).deleteConversationById(CONVERSATION_ID)
    }

    @Test
    fun `should drop the group's queued rosters inside the delete transaction`() = runTest {
        // Given - a group whose roster is still owed to some members
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(conversationEntity(ConversationType.GROUP))
        var depthAtClear = 0
        whenever(groupRosterOutboxDao.clearGroup(CONVERSATION_ID)).then {
            depthAtClear = transactionDepth
            2
        }

        // When
        repository.deleteConversation(CONVERSATION_ID)

        // Then - no member group DID of a deleted group stays at rest, and the queue goes with the
        // member rows or not at all
        verify(groupRosterOutboxDao).clearGroup(CONVERSATION_ID)
        assertEquals(1, depthAtClear)
    }

    @Test
    fun `should send nothing to the network when deleting a group`() = runTest {
        // Given - leaving a group is a separate feature with its own protocol frame
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(conversationEntity(ConversationType.GROUP))

        // When
        repository.deleteConversation(CONVERSATION_ID)

        // Then - the peers keep their copy; this is a local delete
        verifyNoInteractions(webSocketRepository)
        verifyNoInteractions(naviaManager)
    }

    @Test
    fun `should do nothing when the conversation is already gone`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(null)

        // When
        repository.deleteConversation(CONVERSATION_ID)

        // Then
        verify(messageDao, never()).deleteMessagesForConversation(CONVERSATION_ID)
        verify(conversationDao, never()).deleteConversationById(CONVERSATION_ID)
    }

    @Test
    fun `should write the end of the mute through to the conversation row`() = runTest {
        // When
        repository.setConversationMuted(CONVERSATION_ID, mutedUntil = 9_000L)
        repository.setConversationMuted(CONVERSATION_ID, mutedUntil = null)

        // Then
        verify(conversationDao).updateMutedUntil(CONVERSATION_ID, 9_000L)
        verify(conversationDao).updateMutedUntil(CONVERSATION_ID, null)
    }

    @Test
    fun `should forward the unread count stream`() = runTest {
        // Given
        whenever(conversationDao.observeUnreadCount()).thenReturn(flowOf(5))

        // When
        val count = repository.observeUnreadCount().first()

        // Then
        assertEquals(5, count)
    }

    @Test
    fun `should perform the delete inside a transaction`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(conversationEntity(ConversationType.GROUP))
        var depthAtFinalWrite = 0
        whenever(conversationDao.deleteConversationById(CONVERSATION_ID)).then {
            depthAtFinalWrite = transactionDepth
            Unit
        }

        // When
        repository.deleteConversation(CONVERSATION_ID)

        // Then - seven writes across seven tables have to land or not land together
        assertEquals(1, depthAtFinalWrite)
        assertEquals("Transaction should be closed afterwards", 0, transactionDepth)
    }

    @Test
    fun `should propagate a mid-delete failure and leave the conversation row alone`() = runTest {
        // Given - a group whose member cleanup blows up partway through
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(conversationEntity(ConversationType.GROUP))
        whenever(groupMemberDao.deleteAllMembersForGroup(CONVERSATION_ID))
            .thenThrow(RuntimeException("database is locked"))

        // When / Then - the throw is what makes Room roll the transaction back, so it must escape
        val thrown = assertThrows(RuntimeException::class.java) {
            runBlocking { repository.deleteConversation(CONVERSATION_ID) }
        }
        assertEquals("database is locked", thrown.message)

        // The conversation row is never reached, so nothing is orphaned behind a deleted parent
        verify(conversationDao, never()).deleteConversationById(CONVERSATION_ID)
        assertEquals("Transaction should be closed afterwards", 0, transactionDepth)
    }

    // PENDING rows an INVITE-ACCEPT can bind to

    @Test
    fun `should list every PENDING direct row whose peer is the DID`() = runTest {
        // Given the same QR code scanned twice, one row per pairwise DID of ours
        whenever(conversationDao.findDirectConversationCandidates(PEER_DID)).thenReturn(
            listOf(
                directRow("first-scan", ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID),
                directRow("second-scan", ConversationStatus.PENDING, self = OTHER_SELF_DID, peer = PEER_DID),
            ),
        )

        // When
        val found = repository.findPendingDirectConversations(PEER_DID)

        // Then
        assertEquals(listOf("first-scan", "second-scan"), found.map { it.id })
    }

    @Test
    fun `should leave an ACTIVE row out of the PENDING rows`() = runTest {
        // Given
        whenever(conversationDao.findDirectConversationCandidates(PEER_DID)).thenReturn(
            listOf(
                directRow("live", ConversationStatus.ACTIVE, self = SELF_DID, peer = PEER_DID),
                directRow("waiting", ConversationStatus.PENDING, self = OTHER_SELF_DID, peer = PEER_DID),
            ),
        )

        // When
        val found = repository.findPendingDirectConversations(PEER_DID)

        // Then
        assertEquals(listOf("waiting"), found.map { it.id })
    }

    @Test
    fun `should not match a DID that only appears in a display name`() = runTest {
        // Given a peer that named itself after the DID; the SQL LIKE still lists the row
        whenever(conversationDao.findDirectConversationCandidates(PEER_DID)).thenReturn(
            listOf(
                directRow(
                    "impostor",
                    ConversationStatus.PENDING,
                    self = SELF_DID,
                    peer = "did:peer:2.Ez6LSsomeoneElse",
                    peerName = PEER_DID,
                ),
            ),
        )

        // When
        val found = repository.findPendingDirectConversations(PEER_DID)

        // Then
        assertEquals(emptyList<String>(), found.map { it.id })
    }

    @Test
    fun `should not match a row where the DID is our own`() = runTest {
        // Given a row where the DID is the current user's, not the peer's
        whenever(conversationDao.findDirectConversationCandidates(PEER_DID)).thenReturn(
            listOf(directRow("ours", ConversationStatus.PENDING, self = PEER_DID, peer = "did:peer:2.Ez6LSsomeoneElse")),
        )

        // When
        val found = repository.findPendingDirectConversations(PEER_DID)

        // Then
        assertEquals(emptyList<String>(), found.map { it.id })
    }

    @Test
    fun `should list nothing for a blank DID without querying`() = runTest {
        // When
        val found = repository.findPendingDirectConversations("")

        // Then - a blank LIKE pattern would match every direct row
        assertEquals(emptyList<String>(), found.map { it.id })
        verify(conversationDao, never()).findDirectConversationCandidates("")
    }

    // routing a message by its sender

    @Test
    fun `should route to the row that is not PENDING when a PENDING row for the peer comes first`() = runTest {
        // Given a leftover PENDING row from a second scan that could not be removed, listed ahead
        // of the ACTIVE row for the same peer (the SQL has no ORDER BY, so rowid order)
        whenever(conversationDao.findPeerConversationCandidates(PEER_DID)).thenReturn(
            listOf(
                directRow("leftover", ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID),
                directRow("live", ConversationStatus.ACTIVE, self = OTHER_SELF_DID, peer = PEER_DID),
            ),
        )

        // When
        val found = repository.findConversationByParticipantDid(PEER_DID)

        // Then the peer's message lands in the chat the user can see, not in the hidden row
        assertEquals("live", found?.id)
    }

    @Test
    fun `should still route to a PENDING row when it is the only one for the peer`() = runTest {
        // Given
        whenever(conversationDao.findPeerConversationCandidates(PEER_DID)).thenReturn(
            listOf(directRow("waiting", ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID)),
        )

        // When
        val found = repository.findConversationByParticipantDid(PEER_DID)

        // Then
        assertEquals("waiting", found?.id)
    }

    @Test
    fun `should not route to a row that only names the DID when a PENDING row really has it`() = runTest {
        // Given an ACTIVE row whose peer only calls itself by the DID, ahead of the real one
        whenever(conversationDao.findPeerConversationCandidates(PEER_DID)).thenReturn(
            listOf(
                directRow(
                    "impostor",
                    ConversationStatus.ACTIVE,
                    self = SELF_DID,
                    peer = "did:peer:2.Ez6LSsomeoneElse",
                    peerName = PEER_DID,
                ),
                directRow("waiting", ConversationStatus.PENDING, self = OTHER_SELF_DID, peer = PEER_DID),
            ),
        )

        // When
        val found = repository.findConversationByParticipantDid(PEER_DID)

        // Then the preference for a live row never outranks the exact participant match
        assertEquals("waiting", found?.id)
    }

    // folding a leftover PENDING row into the live one

    @Test
    fun `should move a leftover row's messages to the live row and then delete it`() = runTest {
        // Given a leftover PENDING row that caught two of the peer's messages before the accept
        givenRows(
            directRow(SIBLING_ID, ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID, unreadCount = 2, timestamp = 5_000L),
            directRow(LIVE_ID, ConversationStatus.ACTIVE, self = OTHER_SELF_DID, peer = PEER_DID),
        )
        var depthAtMove = 0
        whenever(messageDao.moveMessagesToConversation(SIBLING_ID, LIVE_ID)).then {
            depthAtMove = transactionDepth
            2
        }
        var depthAtDelete = 0
        whenever(conversationDao.deleteConversationById(SIBLING_ID)).then {
            depthAtDelete = transactionDepth
            Unit
        }

        // When
        val removed = repository.removePendingDirectConversation(SIBLING_ID, moveMessagesTo = LIVE_ID)

        // Then the messages survive in the live chat, unread and ordered by their time
        assertEquals(true, removed)
        verify(messageDao).moveMessagesToConversation(SIBLING_ID, LIVE_ID)
        verify(messageDao).moveAttachmentsToConversation(SIBLING_ID, LIVE_ID)
        verify(conversationDao).addMovedMessageActivity(LIVE_ID, 2, 5_000L)
        verify(messageDao, never()).deleteMessagesForConversation(any())
        verify(contactDao).deleteContactById(SIBLING_ID)
        verify(conversationDao).deleteConversationById(SIBLING_ID)
        // and the status check, the move and the delete are one transaction
        assertEquals(1, depthAtMove)
        assertEquals(1, depthAtDelete)
        assertEquals("Transaction should be closed afterwards", 0, transactionDepth)
    }

    @Test
    fun `should leave the live row's activity alone when the leftover row holds no messages`() = runTest {
        // Given
        givenRows(
            directRow(SIBLING_ID, ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID),
            directRow(LIVE_ID, ConversationStatus.ACTIVE, self = OTHER_SELF_DID, peer = PEER_DID),
        )
        whenever(messageDao.moveMessagesToConversation(SIBLING_ID, LIVE_ID)).thenReturn(0)

        // When
        val removed = repository.removePendingDirectConversation(SIBLING_ID, moveMessagesTo = LIVE_ID)

        // Then
        assertEquals(true, removed)
        verify(conversationDao, never()).addMovedMessageActivity(any(), any(), any())
        verify(conversationDao).deleteConversationById(SIBLING_ID)
    }

    @Test
    fun `should keep a row that went ACTIVE after the caller listed it`() = runTest {
        // Given two accepts for the same peer handled at once: by the time this delete runs, the
        // other accept has activated the row the caller read as PENDING
        givenRows(
            directRow(SIBLING_ID, ConversationStatus.ACTIVE, self = SELF_DID, peer = PEER_DID),
            directRow(LIVE_ID, ConversationStatus.ACTIVE, self = OTHER_SELF_DID, peer = PEER_DID),
        )

        // When
        val removed = repository.removePendingDirectConversation(SIBLING_ID, moveMessagesTo = LIVE_ID)

        // Then an accept never removes an ACTIVE row, and nothing of it moves
        assertEquals(false, removed)
        verify(messageDao, never()).moveMessagesToConversation(any(), any())
        verify(messageDao, never()).moveAttachmentsToConversation(any(), any())
        verify(messageDao, never()).deleteMessagesForConversation(any())
        verify(contactDao, never()).deleteContactById(any())
        verify(conversationDao, never()).deleteConversationById(any())
    }

    @Test
    fun `should not fold a row into a conversation with another peer`() = runTest {
        // Given
        givenRows(
            directRow(SIBLING_ID, ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID),
            directRow(LIVE_ID, ConversationStatus.ACTIVE, self = OTHER_SELF_DID, peer = "did:peer:2.Ez6LSsomeoneElse"),
        )

        // When
        val removed = repository.removePendingDirectConversation(SIBLING_ID, moveMessagesTo = LIVE_ID)

        // Then the peer's messages never end up in somebody else's chat
        assertEquals(false, removed)
        verify(messageDao, never()).moveMessagesToConversation(any(), any())
        verify(conversationDao, never()).deleteConversationById(any())
    }

    @Test
    fun `should not fold a row whose target is gone`() = runTest {
        // Given
        givenRows(directRow(SIBLING_ID, ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID))

        // When
        val removed = repository.removePendingDirectConversation(SIBLING_ID, moveMessagesTo = LIVE_ID)

        // Then the move would break the foreign key, so the row stays
        assertEquals(false, removed)
        verify(messageDao, never()).moveMessagesToConversation(any(), any())
        verify(conversationDao, never()).deleteConversationById(any())
    }

    @Test
    fun `should report nothing removed for a row that is already gone`() = runTest {
        // When
        val removed = repository.removePendingDirectConversation(SIBLING_ID, moveMessagesTo = LIVE_ID)

        // Then
        assertEquals(false, removed)
        verify(conversationDao, never()).deleteConversationById(any())
    }

    @Test
    fun `should leave the row in place when moving its messages fails`() = runTest {
        // Given
        givenRows(
            directRow(SIBLING_ID, ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID),
            directRow(LIVE_ID, ConversationStatus.ACTIVE, self = OTHER_SELF_DID, peer = PEER_DID),
        )
        whenever(messageDao.moveMessagesToConversation(SIBLING_ID, LIVE_ID)).thenThrow(RuntimeException("database is locked"))

        // When / Then - the throw is what rolls the transaction back, so it must escape
        assertThrows(RuntimeException::class.java) {
            runBlocking { repository.removePendingDirectConversation(SIBLING_ID, moveMessagesTo = LIVE_ID) }
        }
        verify(conversationDao, never()).deleteConversationById(any())
        assertEquals("Transaction should be closed afterwards", 0, transactionDepth)
    }

    @Test
    fun `should refuse to fold a row into itself without opening a transaction`() = runTest {
        // Given a PENDING row that exists, so only the guard stands between this call and a fold
        // that moves the row's messages onto itself and then deletes the row with them
        givenRows(directRow(SIBLING_ID, ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID, unreadCount = 1))

        // When
        val removed = repository.removePendingDirectConversation(SIBLING_ID, moveMessagesTo = SIBLING_ID)

        // Then nothing is read or written, and no transaction is opened
        assertEquals(false, removed)
        assertEquals(0, transactionsOpened)
        verifyNoInteractions(conversationDao)
        verifyNoInteractions(messageDao)
        verifyNoInteractions(contactDao)
    }

    @Test
    fun `should drop a PENDING row only while it holds no message`() = runTest {
        // Given
        givenRows(
            directRow(SIBLING_ID, ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID),
            directRow("written", ConversationStatus.PENDING, self = SELF_DID, peer = PEER_DID),
            directRow(LIVE_ID, ConversationStatus.ACTIVE, self = OTHER_SELF_DID, peer = PEER_DID),
        )
        val message: MessageEntity = mock()
        whenever(messageDao.getLatestMessageForConversation("written")).thenReturn(message)

        // When / Then
        assertEquals(listOf(true, false, false), listOf(SIBLING_ID, "written", LIVE_ID).map { repository.removeEmptyPendingDirect(it) })
        verify(conversationDao).deleteConversationById(SIBLING_ID)
        verify(conversationDao, never()).deleteConversationById("written")
        verify(conversationDao, never()).deleteConversationById(LIVE_ID)
    }

    private suspend fun givenRows(vararg rows: ConversationEntity) {
        rows.forEach { whenever(conversationDao.getConversationById(it.id)).thenReturn(it) }
    }

    private fun directRow(
        id: String,
        status: ConversationStatus,
        self: String,
        peer: String,
        peerName: String = "Bojana",
        unreadCount: Int = 0,
        timestamp: Long = 0L,
    ) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = null,
            participants = listOf(
                Participant(peer, peerName, null, ParticipantRole.MEMBER, 0L, false),
                Participant(self, "Sara", null, ParticipantRole.MEMBER, 0L, true),
            ),
            lastMessage = null,
            unreadCount = unreadCount,
            isPinned = false,
            createdAt = timestamp,
            updatedAt = timestamp,
            type = ConversationType.DIRECT,
            status = status,
            avatarUrl = null,
        ),
    )

    private fun conversationEntity(type: ConversationType) = ConversationEntity(
        id = CONVERSATION_ID,
        displayName = "Test",
        participants = "[]",
        unreadCount = 0,
        isPinned = false,
        timestamp = 1_000L,
        type = type.name,
        status = "ACTIVE",
    )

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val PEER_DID = "did:peer:2.Ez6LSpeerFromTheQrCode"
        const val SELF_DID = "did:peer:2.Ez6LSourFirstPairwiseDid"
        const val OTHER_SELF_DID = "did:peer:2.Ez6LSourSecondPairwiseDid"
        const val SIBLING_ID = "conversation-first-scan"
        const val LIVE_ID = "conversation-second-scan"
        const val THREAD_DID = "did:peer:2.Ez6LSorganisationThreadDid"
        const val MEMBER_DID = "did:peer:2.Ez6LSmemberGroupDid"
        const val OTHER_MEMBER_DID = "did:peer:2.Ez6LSotherMemberGroupDid"
    }
}
