package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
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
import com.nyx.nyxchat.domain.pay.MemoryWallet
import com.nyx.nyxchat.domain.pay.PayParking
import com.nyx.nyxchat.domain.pay.ScriptedFunds
import com.nyx.nyxchat.domain.pay.engineOf
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.routed
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a `payment_required` NACK of a forward comes to (`docs/protocols/pay.md`, "Refusal"): the
 * recipient is funded with a real engine and a scripted mediator, and the copy is sent once more under a
 * new forward id; with no token the send ends where the outbox picks it up and the chat says why.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplPaymentTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val DIRECT_ID = "direct-conversation-1"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid0000000"
        const val OUR_DID = "did:key:zOurPairwise000000000"
        const val BOB_DID = "did:key:zBobPairwise000000000"
        const val MESSAGE_ID = "message-uuid-1"
        const val CONTENT = "zdravo"
        const val EPOCH = "2026-12"
    }

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private val wallet = MemoryWallet()
    private val funds = ScriptedFunds(epoch = EPOCH)
    private val parking = PayParking()
    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setup() {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow<UpdateRequired?>(null))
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
            chatDeleteOutboxDao = mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
            pay = engineOf(wallet = wallet, funds = funds, parking = parking),
        )
    }

    @Test
    fun `a direct send refused for payment funds the peer and our own DID, then goes out again as SENT`() = runTest {
        wallet.give(EPOCH, 3)
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("first"), routed("second"))
        whenever(webSocketRepository.sendRouted(routed("first"))).thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null))

        val result = repository.sendMessage(directMessage())

        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(listOf(BOB_DID, OUR_DID), funds.frames.single().map { it.did })
        verify(webSocketRepository).sendRouted(routed("second"))
        assertEquals(2, wallet.spentCount(EPOCH))
    }

    @Test
    fun `a direct send refused for payment with no token fails, writes once and parks the peer`() = runTest {
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("first"), routed("second"))
        whenever(webSocketRepository.sendRouted(routed("first"))).thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null))

        val result = repository.sendMessage(directMessage())

        assertEquals(MessageStatus.FAILED, result.status)
        verify(webSocketRepository, times(1)).sendRouted(any())
        assertTrue(funds.frames.isEmpty())
        assertEquals(setOf(BOB_DID), parking.needsSubscription.value)
    }

    @Test
    fun `a send that is still refused after it was funded is not funded again`() = runTest {
        wallet.give(EPOCH, 5)
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("first"), routed("second"))
        whenever(webSocketRepository.sendRouted(any())).thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null))

        val result = repository.sendMessage(directMessage())

        assertEquals(MessageStatus.FAILED, result.status)
        assertEquals(1, funds.frames.size)
        verify(webSocketRepository, times(2)).sendRouted(any())
    }

    @Test
    fun `a group copy refused for payment is funded and resent while the others go through`() = runTest {
        wallet.give(EPOCH, 4)
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), eq(OUR_GROUP_DID), eq(BOB_GROUP_DID))).thenReturn(routed("bob1"), routed("bob2"))
        whenever(naviaManager.packRouted(any(), eq(OUR_GROUP_DID), eq(CAROL_GROUP_DID))).thenReturn(routed("carol"))
        whenever(webSocketRepository.sendRouted(routed("bob1"))).thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null))

        val result = repository.sendMessage(groupMessage())

        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(listOf(BOB_GROUP_DID, OUR_GROUP_DID), funds.frames.single().map { it.did })
        verify(webSocketRepository).sendRouted(routed("bob2"))
        verify(webSocketRepository).sendRouted(routed("carol"))
    }

    @Test
    fun `a group copy with no token to fund it stays unsent for the outbox and parks for the next group frame`() = runTest {
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("bob1"))
        whenever(webSocketRepository.sendRouted(routed("bob1"))).thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null))

        val result = repository.sendMessage(groupMessage())

        assertEquals(MessageStatus.FAILED, result.status)
        verify(messageDao).failSendingRecipients(eq(MESSAGE_ID), any())
        assertTrue(parking.needsSubscription.value.isEmpty())
        val retry = async { parking.retries.first() }
        runCurrent()
        parking.inboundGroupFrame()
        runCurrent()
        assertTrue(retry.isCompleted)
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
        senderId = OUR_DID,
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
                participant(OUR_DID, "Alice", isCurrentUser = true),
                participant(BOB_DID, "Bob", isCurrentUser = false),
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
