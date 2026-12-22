package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.routed
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What [MessageRepositoryImpl] does with the mediator's refusals of a forward (`F1-wire-cutover`
 * the attachments protocol): an `update_required` NACK keeps the send queued and never fails it, and a `rate_limited`
 * NACK holds the send for its `retry_after_s`, at most one hour, and sends the copy again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplMediatorRefusalTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val DIRECT_ID = "direct-conversation-1"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid0000000"
        const val MESSAGE_ID = "message-uuid-1"
        const val CONTENT = "zdravo"
    }

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }
    private val updateRequired = MutableStateFlow<UpdateRequired?>(null)

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setup() {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        runBlocking { whenever(messageDao.transitionStatus(any(), any(), any())).thenReturn(1) }
        runBlocking { messageDao.stubEmptyRecipientRows() }
        runBlocking { whenever(webSocketRepository.awaitConnected(any())).thenReturn(true) }
        repository = MessageRepositoryImpl(
            messageDao = messageDao,
            conversationDao = conversationDao,
            groupMemberDao = mock(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = mock(),
            contactDao = mock(),
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
    }

    // update_required

    @Test
    fun `a direct send the mediator NACKs as update_required stays SENDING and is never failed`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed"))).thenThrow(MediatorNackedException(NackCode.UPDATE_REQUIRED, null))

        // When
        val result = repository.sendMessage(directMessage())

        // Then the row is queued, not settled either way
        assertEquals(MessageStatus.SENDING, result.status)
        verify(messageDao, never()).transitionStatus(any(), any(), eq(MessageStatus.FAILED.name))
        verify(messageDao, never()).transitionStatus(any(), any(), eq(MessageStatus.SENT.name))
        verify(messageDao, never()).updateMessageStatus(any(), any())
    }

    @Test
    fun `a send while the mediator refuses this build packs and writes nothing, and stays SENDING`() = runTest {
        // Given an earlier NACK or the AUTH ACK raised the state
        updateRequired.value = UpdateRequired(minClient = 57)
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())

        // When
        val result = repository.sendMessage(directMessage())

        // Then
        assertEquals(MessageStatus.SENDING, result.status)
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(messageDao, never()).transitionStatus(any(), any(), eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `a send while the mediator refuses this build goes out as a probe once the probe is due, and clears the state when ACKed`() = runTest {
        // Given the state was raised a while ago, so the probe is due
        updateRequired.value = UpdateRequired(minClient = 57)
        whenever(webSocketRepository.claimUpdateRequiredProbe()).thenReturn(true)
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        val result = repository.sendMessage(directMessage())

        // Then it is packed and written like any send, and the mediator's ACK settles it
        verify(webSocketRepository).sendRouted(routed("packed"))
        assertEquals(MessageStatus.SENT, result.status)
    }

    @Test
    fun `a group send while the mediator refuses this build packs nothing and leaves its rows alone`() = runTest {
        // Given
        updateRequired.value = UpdateRequired(minClient = null)
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))

        // When
        val result = repository.sendMessage(groupMessage())

        // Then
        assertEquals(MessageStatus.SENDING, result.status)
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(messageDao, never()).failSendingRecipients(any(), any())
        verify(messageDao, never()).transitionStatus(any(), any(), eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `a group fan-out whose first copy is NACKed as update_required tries no further copy and fails no row`() = runTest {
        // Given
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed"))).thenThrow(MediatorNackedException(NackCode.UPDATE_REQUIRED, null))

        // When
        repository.sendMessage(groupMessage())

        // Then the second copy is not written, and no recipient row is failed
        verify(webSocketRepository, times(1)).sendRouted(routed("packed"))
        verify(messageDao, never()).failSendingRecipients(any(), any())
        verify(messageDao, never()).transitionStatus(any(), any(), eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `the stale sweep settles nothing while the mediator refuses this build`() = runTest {
        // Given a row that has been SENDING for a long time
        updateRequired.value = UpdateRequired(minClient = 57)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(MessageMapper.toEntity(directMessage())))

        // When
        val settled = repository.failStaleSendingMessages(olderThan = 10_000L)

        // Then it is waiting for the update, not stranded
        assertEquals(0, settled)
        verify(messageDao, never()).getStaleSendingMessages(any())
        verify(messageDao, never()).transitionStatus(any(), any(), any())
    }

    @Test
    fun `the stale sweep settles a stranded row once the build is accepted`() = runTest {
        // Given
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(MessageMapper.toEntity(directMessage())))
        whenever(messageDao.getMessagesWithStaleSendingRecipients(any())).thenReturn(emptyList())

        // When
        val settled = repository.failStaleSendingMessages(olderThan = 10_000L)

        // Then
        assertEquals(1, settled)
    }

    // rate_limited

    @Test
    fun `a rate_limited NACK holds the send for retry_after_s and sends the copy again as SENT`() = runTest {
        // Given the first forward is refused for 12 s, the repack is accepted
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("first"), routed("second"))
        whenever(webSocketRepository.sendRouted(routed("first"))).thenThrow(MediatorNackedException(NackCode.RATE_LIMITED, 12))

        // When
        val sending = async { repository.sendMessage(directMessage()) }
        runCurrent()

        // Then it waits the 12 s, not a moment less
        verify(naviaManager, times(1)).packRouted(any(), any(), any())
        advanceTimeBy(11_999)
        runCurrent()
        verify(naviaManager, times(1)).packRouted(any(), any(), any())
        advanceTimeBy(2)
        runCurrent()

        // And the repacked copy goes out under a new forward and settles SENT
        verify(webSocketRepository).sendRouted(routed("second"))
        assertEquals(MessageStatus.SENT, sending.await().status)
    }

    @Test
    fun `a retry_after_s beyond the hold limit is not waited out and the send ends FAILED at once`() = runTest {
        // Given the mediator answers a full queue with an hour
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("first"), routed("second"))
        whenever(webSocketRepository.sendRouted(routed("first"))).thenThrow(
            MediatorNackedException(NackCode.RATE_LIMITED, AppConstants.Mediator.RATE_LIMIT_HOLD_MAX_SECONDS + 1),
        )

        // When
        val result = repository.sendMessage(directMessage())

        // Then nothing slept, the copy was written once, and the outbox owns it
        assertEquals(MessageStatus.FAILED, result.status)
        verify(naviaManager, times(1)).packRouted(any(), any(), any())
        verify(webSocketRepository, times(1)).sendRouted(routed("first"))
    }

    @Test
    fun `a retry_after_s at the hold limit is still waited out`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("first"), routed("second"))
        whenever(webSocketRepository.sendRouted(routed("first"))).thenThrow(
            MediatorNackedException(NackCode.RATE_LIMITED, AppConstants.Mediator.RATE_LIMIT_HOLD_MAX_SECONDS),
        )

        // When
        val sending = async { repository.sendMessage(directMessage()) }
        runCurrent()
        advanceTimeBy(AppConstants.Mediator.RATE_LIMIT_HOLD_MAX_SECONDS * 1_000L - 1)
        runCurrent()
        verify(naviaManager, times(1)).packRouted(any(), any(), any())
        advanceTimeBy(2)
        runCurrent()

        // Then
        assertEquals(MessageStatus.SENT, sending.await().status)
    }

    @Test
    fun `an outbox resend that is rate limited ends FAILED without a hold`() = runTest {
        // Given a FAILED row the sweep replays, and a mediator that asks for 12 s
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(
            MessageMapper.toEntity(directMessage().copy(status = MessageStatus.FAILED)),
        )
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("first"), routed("second"))
        whenever(webSocketRepository.sendRouted(routed("first"))).thenThrow(MediatorNackedException(NackCode.RATE_LIMITED, 12))

        // When it runs to its end on the test scheduler without any time passing
        val result = repository.resendMessage(MESSAGE_ID)

        // Then the sweep is free to go on to the next message: one write, no sleep
        verify(webSocketRepository, times(1)).sendRouted(routed("first"))
        verify(naviaManager, times(1)).packRouted(any(), any(), any())
        assertEquals(MessageStatus.FAILED, result?.status)
    }

    @Test
    fun `a rate_limited NACK without retry_after_s waits the default`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("first"), routed("second"))
        whenever(webSocketRepository.sendRouted(routed("first"))).thenThrow(MediatorNackedException(NackCode.RATE_LIMITED, null))

        // When
        val sending = async { repository.sendMessage(directMessage()) }
        runCurrent()
        advanceTimeBy(AppConstants.Mediator.RATE_LIMIT_HOLD_DEFAULT_SECONDS * 1_000L - 1)
        runCurrent()
        verify(naviaManager, times(1)).packRouted(any(), any(), any())
        advanceTimeBy(2)
        runCurrent()

        // Then
        assertEquals(MessageStatus.SENT, sending.await().status)
    }

    @Test
    fun `a send the mediator keeps rate limiting ends FAILED after the allowed holds, for the outbox`() = runTest {
        // Given every forward is refused
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed"))).thenThrow(MediatorNackedException(NackCode.RATE_LIMITED, 5))

        // When
        val result = repository.sendMessage(directMessage())

        // Then the first try plus one per hold, and then FAILED
        verify(webSocketRepository, times(1 + AppConstants.Mediator.RATE_LIMIT_MAX_HOLDS)).sendRouted(routed("packed"))
        assertEquals(MessageStatus.FAILED, result.status)
    }

    @Test
    fun `a group copy the mediator rate limits is sent again while the accepted ones are not`() = runTest {
        // Given Bob's copy is refused once, Carol's is accepted
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID))).thenReturn(routed("bob-1"), routed("bob-2"))
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenReturn(routed("carol-1"))
        whenever(webSocketRepository.sendRouted(routed("bob-1"))).thenThrow(MediatorNackedException(NackCode.RATE_LIMITED, 3))

        // When
        val result = repository.sendMessage(groupMessage())

        // Then
        assertEquals(MessageStatus.SENT, result.status)
        verify(webSocketRepository, times(1)).sendRouted(routed("carol-1"))
        verify(webSocketRepository, times(1)).sendRouted(routed("bob-2"))
    }

    @Test
    fun `any other NACK ends the copy unsent without a hold`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed"))).thenThrow(MediatorNackedException(NackCode.FORBIDDEN, null))

        // When
        val result = repository.sendMessage(directMessage())

        // Then one write, FAILED
        verify(webSocketRepository, times(1)).sendRouted(routed("packed"))
        assertEquals(MessageStatus.FAILED, result.status)
    }

    private suspend fun givenGroupConversation() {
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupConversationEntity())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
    }

    private fun groupMessage() = Message(
        id = MESSAGE_ID,
        conversationId = GROUP_ID,
        senderId = OUR_GROUP_DID,
        content = CONTENT,
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private fun directMessage() = Message(
        id = MESSAGE_ID,
        conversationId = DIRECT_ID,
        senderId = "did:key:zOurPairwise000000000",
        content = CONTENT,
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private fun groupConversationEntity(): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = listOf(
                participant(OUR_GROUP_DID, "Alice", isCurrentUser = true),
                participant(BOB_GROUP_DID, "Bobo", isCurrentUser = false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun directConversationEntity(): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = DIRECT_ID,
            name = "Bob",
            participants = listOf(
                participant("did:key:zOurPairwise000000000", "Alice", isCurrentUser = true),
                participant("did:key:zBobPairwise000000000", "Bob", isCurrentUser = false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.DIRECT,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun participant(did: String, name: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = name,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )
}
