package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.whistle.FakeWhistleWire
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.MailboxRetries
import com.nyx.nyxchat.domain.whistle.model.LinkedWhistle
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.model.WhistleInboundResult
import com.nyx.nyxchat.domain.whistle.model.WhistleOpenResend
import com.nyx.nyxchat.domain.whistle.repository.OrgDirectoryRepository
import com.nyx.nyxchat.routed
import com.nyx.nyxchat.testUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [WhistleRepositoryImpl] — the handshake in `docs/protocols/whistles.md`, "Handshake messages".
 *
 * Three properties are what these tests exist to hold:
 *
 * 1. **Nothing identifying leaves the device.** The `whistle-open` body is asserted field by
 *    field, including the fields that must *not* be there.
 * 2. **An accept has to prove it belongs.** Nonce, organisation and recipient are each checked
 *    independently, because any one of them left unchecked lets somebody who learned a whistle DID
 *    take over the thread.
 * 3. **A half-open whistle is rolled back.** A user who was told the send failed must not be left
 *    with a conversation that quietly exists.
 *
 * Robolectric supplies Android's `org.json`, which is the parser the production code builds
 * envelopes with.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleRepositoryImplTest {

    private val orgDirectoryRepository: OrgDirectoryRepository = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val wire = FakeWhistleWire()
    private val messageRepository: MessageRepository = mock()
    private val conversationDao: ConversationDao = mock()
    private val messageDao: MessageDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val userRepository: UserRepository = mock()
    private val whistleAttachments: WhistleAttachmentsRepository = mock()
    private val mediatorDidRepository: com.nyx.nyxchat.domain.repository.MediatorDidRepository = mock()
    private val ratchetSessions: com.nyx.nyxchat.domain.ratchet.RatchetSessions = mock()

    /** The DIDs whose failed messages a link-up had replayed, and the reach each replay ran under. */
    private val replayed = mutableListOf<Pair<String, String?>>()

    private val repository = WhistleRepositoryImpl(
        orgDirectoryRepository = orgDirectoryRepository,
        naviaRepository = naviaRepository,
        whistleWire = wire,
        messageRepository = messageRepository,
        conversationDao = conversationDao,
        messageDao = messageDao,
        groupMemberDao = groupMemberDao,
        userRepository = userRepository,
        whistleAttachments = whistleAttachments,
        mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
        mediatorDidRepository = mediatorDidRepository,
        ratchetSessions = dagger.Lazy { ratchetSessions },
        retries = dagger.Lazy { MailboxRetries { replayed += it to MailboxReach.current()?.mailbox } },
    )

    @Before
    fun setUp() = runTest {
        whenever(orgDirectoryRepository.getOrganization(ORG_ID)).thenReturn(Result.Success(organization()))
        whenever(orgDirectoryRepository.observeDirectory()).thenReturn(flowOf(cachedDirectory()))
        whenever(naviaRepository.generateWhistleDID(any(), any())).thenReturn(Result.Success(WHISTLE_DID))
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(messageDao.getQuotingRowsOf(any())).thenReturn(emptyList())
        // The ratchet step runs the caller's writes in its transaction, as the real one does
        whenever(naviaRepository.rebindRatchetPeer(any(), any(), any(), any(), any())).doSuspendableAnswer {
            it.getArgument<suspend () -> Unit>(4)()
            Result.Success(Unit)
        }
        whenever(naviaRepository.getSecureData(any(), any())).thenReturn(Result.Success(null))
        whenever(naviaRepository.storeSecureData(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.updateSecureData(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.removeSecureData(any(), any())).thenReturn(Result.Success(Unit))
        whenever(messageRepository.createConversation(any())).thenAnswer { it.arguments[0] as Conversation }
        whenever(userRepository.getCurrentUser()).thenReturn(null)
        whenever(messageDao.findBySenderAndWireId(any(), any())).thenReturn(null)
        whenever(groupMemberDao.findMemberByGroupDid(any())).thenReturn(null)
        whenever(conversationDao.findAnyConversationCandidates(any())).thenReturn(emptyList())
        whenever(conversationDao.findPeerConversationCandidates(any())).thenReturn(emptyList())
        whenever(conversationDao.findWhistleConversationCandidates(any())).thenReturn(emptyList())
        whenever(conversationDao.getConversationsByType(any())).thenReturn(emptyList())
    }

    // opening

    @Test
    fun `should open a whistle and return the new conversation id`() = runTest {
        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then
        assertTrue(result is Result.Success)
        val conversationId = (result as Result.Success).data
        assertEquals(capturedConversation().id, conversationId)
    }

    @Test
    fun `opening sends nothing and only wakes the whistle's link, whether or not it is up`() = runTest {
        // Given a link that is down: Tor is not ready
        wire.up = false

        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then the whistle exists and waits for the link; no socket, no pack, no wait
        assertTrue(result is Result.Success)
        assertEquals(listOf(WHISTLE_DID), wire.wakes)
        assertTrue(wire.sent.isEmpty())
        assertTrue(wire.unconfirmed.isEmpty())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should mint a whistle account routed through the mediator, never an ordinary DID`() = runTest {
        // When
        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then a whistle DID with no routing keys would have no delivery path back
        val routingKeys = argumentCaptor<List<String>>()
        verify(naviaRepository).generateWhistleDID(any(), routingKeys.capture())
        assertEquals(1, routingKeys.firstValue.size)
        verify(naviaRepository, never()).generateDID(any(), any())
    }

    @Test
    fun `should mint the whistle DID with the configured mediator origin as its service endpoint`() = runTest {
        // When
        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then
        verify(naviaRepository).generateWhistleDID(eq("https://mediator.example.org"), any())
    }

    @Test
    fun `should open nothing when the mediator origin is not configured`() = runTest {
        // When
        val result = repositoryWith(naviaRepository, MediatorOriginConfig(null)).openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then no DID is minted, no link is woken, and no conversation is left behind
        assertTrue(result is Result.Error)
        verify(naviaRepository, never()).generateWhistleDID(any(), any())
        assertTrue(wire.wakes.isEmpty())
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should build the open envelope exactly as the protocol defines it`() = runTest {
        // When
        openAndLinkUp()

        // Then
        val envelope = JSONObject(capturedPackedEnvelope())
        assertEquals("https://didcomm.org/navia-whistle/2.0/open", envelope.getString("type"))
        assertEquals(WHISTLE_DID, envelope.getString("from"))
        assertEquals(1, envelope.getJSONArray("to").length())
        assertEquals(OPENER_DID, envelope.getJSONArray("to").getString(0))
        assertEquals(OPENER_DID, wire.sent.single().to)
        assertEquals(WHISTLE_DID, wire.sent.single().whistleDid)

        val body = envelope.getJSONObject("body")
        assertEquals(ORG_ID, body.getString("org_id"))
        assertEquals("2.0", body.getString("protocol"))
        // No text: the opener DID's key lives on the gateway, so nothing the source writes goes there
        assertFalse(body.has("text"))
        assertFalse(capturedPackedEnvelope().contains(FIRST_MESSAGE))
    }

    @Test
    fun `should put nothing identifying in the open body`() = runTest {
        // Given a device with a profile name that must never travel
        whenever(userRepository.getCurrentUser()).thenReturn(user("Bojana"))

        // When
        openAndLinkUp()

        // Then the body carries exactly three fields and no text, clock, name or device information
        val body = JSONObject(capturedPackedEnvelope()).getJSONObject("body")
        assertEquals(setOf("org_id", "nonce", "protocol"), body.keys().asSequence().toSet())
        assertFalse(capturedPackedEnvelope().contains("Bojana"))
    }

    @Test
    fun `should carry a 32-byte base64url nonce`() = runTest {
        // When
        openAndLinkUp()

        // Then 32 bytes unpadded base64url is 43 characters, and the alphabet is URL-safe
        val nonce = JSONObject(capturedPackedEnvelope()).getJSONObject("body").getString("nonce")
        assertEquals(43, nonce.length)
        assertTrue(nonce.matches(Regex("^[A-Za-z0-9_-]{43}$")))
        assertEquals(32, java.util.Base64.getUrlDecoder().decode(nonce).size)
    }

    @Test
    fun `should put the organisation's logo on the conversation and on no participant`() = runTest {
        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        val conversation = capturedConversation()
        assertEquals(LOGO_URL, conversation.avatarUrl)
        assertEquals(listOf<String?>(null, null), conversation.participants.map { it.avatarUrl })
    }

    @Test
    fun `should create a pending whistle conversation naming the organisation`() = runTest {
        // When
        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then
        val conversation = capturedConversation()
        assertEquals(ConversationType.WHISTLE, conversation.type)
        assertEquals(ConversationStatus.PENDING, conversation.status)
        assertEquals(ORG_NAME, conversation.name)
        assertEquals(ORG_ID, conversation.orgId)
        assertEquals(LOGO_URL, conversation.avatarUrl)

        // Me on the fresh whistle DID, the organisation on its public opener DID until it accepts
        assertEquals(WHISTLE_DID, conversation.participants.single { it.isCurrentUser }.userId)
        assertEquals(OPENER_DID, conversation.participants.single { !it.isCurrentUser }.userId)
    }

    @Test
    fun `should store the first message queued as sending under an id of its own`() = runTest {
        // When
        openAndLinkUp()

        // Then the row has its own id, not the open's, and waits for the accept to name a thread DID
        val stored = capturedMessages().single()
        assertNotEquals(JSONObject(capturedPackedEnvelope()).getString("id"), stored.id)
        assertTrue(UUID_V4.matches(stored.id))
        assertEquals(FIRST_MESSAGE, stored.content)
        assertEquals(MessageStatus.SENDING.name, stored.status)
        assertEquals(WHISTLE_DID, stored.senderId)
    }

    @Test
    fun `should record the pending whistle keyed by its nonce before anything is sent`() = runTest {
        // When
        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then
        val nonce = capturedStoredNonce()
        val record = JSONObject(capturedSecureWrite(nonce))
        assertEquals(WHISTLE_DID, record.getString("whistle_did"))
        assertEquals(ORG_ID, record.getString("org_id"))
        assertEquals(OPENER_DID, record.getString("opener_did"))
        assertEquals(capturedConversation().id, record.getString("conversation_id"))
        assertFalse(record.getBoolean("open_confirmed"))
        assertEquals(0, record.getInt("open_attempts"))
        assertTrue(wire.sent.isEmpty())
    }

    // opening: refusals

    @Test
    fun `should refuse to open a whistle to an inactive organisation`() = runTest {
        // Given an organisation that verified fine but has stopped taking whistles
        whenever(orgDirectoryRepository.getOrganization(ORG_ID))
            .thenReturn(Result.Success(organization(active = false)))

        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then nothing is minted or sent
        assertTrue((result as Result.Error).exception is AppError.OrganizationInactive)
        verifyNoInteractions(naviaRepository)
        assertTrue(wire.wakes.isEmpty())
    }

    @Test
    fun `should surface a directory that cannot be reached`() = runTest {
        // Given
        whenever(orgDirectoryRepository.getOrganization(ORG_ID))
            .thenReturn(Result.Error(AppError.DirectoryUnavailable()))

        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
        assertTrue(wire.wakes.isEmpty())
    }

    @Test
    fun `should surface a directory entry that did not verify`() = runTest {
        // Given
        whenever(orgDirectoryRepository.getOrganization(ORG_ID))
            .thenReturn(Result.Error(AppError.DirectorySignatureInvalid()))

        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
        assertTrue(wire.wakes.isEmpty())
    }

    @Test
    fun `should drop the pending record and wake nothing when the conversation cannot be created`() = runTest {
        // Given a database that refuses the conversation row
        doThrow(IllegalStateException("disk full")).whenever(messageRepository).createConversation(any())

        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then the pending record goes with it, and nothing reaches the organisation.
        // The capture runs before the verifications below, for the reason given above.
        assertTrue((result as Result.Error).exception is AppError.DatabaseError)
        val nonce = capturedStoredNonce()

        verify(naviaRepository).removeSecureData(eq("pending_whistles"), eq(nonce))
        assertTrue(wire.wakes.isEmpty())
        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `should rethrow cancellation while creating the whistle conversation`() = runTest {
        // Given a caller that goes away while the conversation row is written
        doThrow(CancellationException("caller went away")).whenever(messageRepository).createConversation(any())

        // When / Then the cancellation reaches the caller instead of becoming an error result
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE) }
        }
        assertTrue(wire.wakes.isEmpty())
    }

    @Test
    fun `should roll the whistle back when its first message cannot be stored`() = runTest {
        // Given a message table that refuses the row
        whenever(messageDao.insertNewMessage(any())).thenThrow(IllegalStateException("disk full"))

        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then the user is not left with a thread without its message
        assertTrue((result as Result.Error).exception is AppError.DatabaseError)
        val conversationId = capturedConversation().id
        verify(conversationDao).deleteConversationById(conversationId)
        assertTrue(wire.wakes.isEmpty())
    }

    @Test
    fun `should store the first message before the link is woken`() = runTest {
        // When
        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then an accept that beats the write still finds the row to flush
        verify(messageDao).insertNewMessage(any())
        assertEquals(listOf(WHISTLE_DID), wire.wakes)
    }

    // wire limits (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle")

    @Test
    fun `should store the first message without U+0000`() = runTest {
        // When the text carries U+0000, which the gateway drops a whole basic message for
        repository.openWhistle(ORG_ID, OPENER_DID, "There is\u0000 something\u0000 you should know.")

        // Then the queued row is already the text the organisation will read
        assertEquals(FIRST_MESSAGE, capturedMessages().single().content)
    }

    @Test
    fun `should store open text free of U+0000 exactly as written`() = runTest {
        // Given text with every kind of character the gateway stores fine
        val text = "Line one\nline two\ttabbed \u0001 🙂 é"

        // When
        repository.openWhistle(ORG_ID, OPENER_DID, text)

        // Then
        assertEquals(text, capturedMessages().single().content)
    }

    @Test
    fun `should refuse open text made of U+0000 and whitespace alone before anything is minted`() = runTest {
        // When stripping U+0000 would leave an empty text, which the gateway refuses as missing
        val result = repository.openWhistle(ORG_ID, OPENER_DID, "\u0000 \u0000")

        // Then the refusal comes before the directory, the DID, the conversation and the socket
        assertTrue((result as Result.Error).exception is AppError.ValidationError)
        verifyNoInteractions(orgDirectoryRepository)
        verifyNoInteractions(naviaRepository)
        assertTrue(wire.wakes.isEmpty())
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should mint the open message id as a 36-character UUID v4`() = runTest {
        // When
        openAndLinkUp()

        // Then the id sits well inside the 1-128 printable ASCII characters every receiver accepts
        val id = JSONObject(capturedPackedEnvelope()).getString("id")
        assertEquals(36, id.length)
        assertTrue(UUID_V4.matches(id))
    }

    @Test
    fun `should mint the close message id as a 36-character UUID v4`() = runTest {
        // Given
        givenActiveThread()

        // When
        repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then
        val id = JSONObject(capturedPackedEnvelope()).getString("id")
        assertEquals(36, id.length)
        assertTrue(UUID_V4.matches(id))
    }

    // accept

    @Test
    fun `should rebind the organisation to its thread DID and activate the conversation`() = runTest {
        // Given a pending whistle waiting for its accept
        givenPending()

        // When
        repository.handleWhistleAccept(acceptJson())

        // Then the organisation participant moves off the shared opener DID
        val participants = argumentCaptor<String>()
        verify(conversationDao).updateParticipants(eq(CONVERSATION_ID), participants.capture())
        val rebound = ConversationMapper.toDomainModel(pendingEntity().copy(participants = participants.firstValue))
        assertEquals(THREAD_DID, rebound.participants.single { !it.isCurrentUser }.userId)
        assertEquals(WHISTLE_DID, rebound.participants.single { it.isCurrentUser }.userId)

        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.ACTIVE.name)
    }

    @Test
    fun `should keep what the accept says the organisation takes as the thread's record, before the rebind`() = runTest {
        // Given
        givenPending()

        // When - an accept with the members of docs/protocols/attachments.md
        repository.handleWhistleAccept(acceptJson(attachments = true))

        // Then - the accept's body, for the conversation it activates, ahead of the rebind
        val body = argumentCaptor<JSONObject>()
        inOrder(whistleAttachments, conversationDao) {
            verify(whistleAttachments).storeFromAccept(eq(CONVERSATION_ID), body.capture())
            verify(conversationDao).updateParticipants(eq(CONVERSATION_ID), any())
            verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.ACTIVE.name)
        }
        assertEquals(listOf("attachments/1"), body.firstValue.getJSONArray("features").let { list -> (0 until list.length()).map { list.getString(it) } })
        assertEquals(104_857_600L, body.firstValue.getJSONObject("attachments").getLong("max_bytes"))
    }

    @Test
    fun `should keep a record for an accept that says nothing of attachments, and none for an accept it drops or ignores`() = runTest {
        // Given
        givenPending()

        // When - an accept from a gateway before attachments
        repository.handleWhistleAccept(acceptJson())

        // Then - a record all the same: the thread's repository reads it as taking nothing
        verify(whistleAttachments).storeFromAccept(eq(CONVERSATION_ID), any())

        // When - an accept for another organisation, and a redelivery once active
        repository.handleWhistleAccept(acceptJson(orgId = "org_other", attachments = true))
        givenPending(status = ConversationStatus.ACTIVE)
        repository.handleWhistleAccept(acceptJson(attachments = true))

        // Then - nothing more
        verify(whistleAttachments).storeFromAccept(any(), any())
    }

    @Test
    fun `should store a non-empty auto reply under the whistle's own id`() = runTest {
        // Given
        givenPending()

        // When
        repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))

        // Then
        val stored = capturedMessages().single()
        assertEquals(AUTO_REPLY_ID, stored.id)
        assertEquals(AUTO_REPLY_ID, stored.wireId)
        assertEquals(AUTO_REPLY, stored.content)
        assertEquals(THREAD_DID, stored.senderId)
        assertEquals(MessageStatus.DELIVERED.name, stored.status)
    }

    @Test
    fun `should stamp the auto reply with the time the mediator took the accept`() = runTest {
        givenPending()
        val sentAt = System.currentTimeMillis() - 60 * 60 * 1000L
        val accept = JSONObject(acceptJson(autoReply = AUTO_REPLY)).put("received_at", sentAt).toString()

        repository.handleWhistleAccept(accept)

        assertEquals(sentAt, capturedMessages().single().timestamp)
    }

    @Test
    fun `should stamp the close note with the time the mediator took the close`() = runTest {
        givenActiveThread()
        val sentAt = System.currentTimeMillis() - 60 * 60 * 1000L
        val close = JSONObject(closeJson(note = CLOSE_NOTE)).put("received_at", sentAt).toString()

        repository.handleWhistleClose(close)

        assertEquals(sentAt, capturedMessages().single().timestamp)
    }

    @Test
    fun `should store no message when the accept carries no auto reply`() = runTest {
        // Given
        givenPending()

        // When
        repository.handleWhistleAccept(acceptJson(autoReply = null))

        // Then
        verify(messageDao, never()).insertNewMessage(any())
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.ACTIVE.name)
    }

    @Test
    fun `should burn the pending record once the whistle is active`() = runTest {
        // Given
        givenPending()

        // When
        repository.handleWhistleAccept(acceptJson())

        // Then a second accept for the same nonce has nothing left to match
        verify(naviaRepository).removeSecureData("pending_whistles", NONCE)
    }

    @Test
    fun `should drop an accept whose nonce matches nothing`() = runTest {
        // Given no pending record under that nonce
        whenever(naviaRepository.getSecureData("pending_whistles", "someone-elses-nonce"))
            .thenReturn(Result.Success(null))

        // When
        repository.handleWhistleAccept(acceptJson(nonce = "someone-elses-nonce"))

        // Then
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should throw, not drop the accept as unknown, when the secure store cannot be read`() = runTest {
        // Given - a failed read says nothing about the nonce; dropping the accept would settle
        // the inbound frame unjudged and leave the whistle PENDING with its queue never flushed
        whenever(naviaRepository.getSecureData("pending_whistles", NONCE))
            .thenReturn(Result.Error(AppError.DatabaseError("store unreadable")))

        // When
        val failure = runCatching { repository.handleWhistleAccept(acceptJson()) }.exceptionOrNull()

        // Then - the journal sees a failure, and nothing was changed
        assertTrue("Expected the store failure but was $failure", failure is AppError.DatabaseError)
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should drop an accept naming a different organisation`() = runTest {
        // Given a pending whistle to org_demo_news
        givenPending()

        // When an accept claims the same nonce belongs to another organisation
        repository.handleWhistleAccept(acceptJson(orgId = "org_someone_else"))

        // Then
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should drop an accept addressed to a DID that is not the pending whistle DID`() = runTest {
        // Given
        givenPending()

        // When somebody who learned the nonce tries to redirect the thread
        repository.handleWhistleAccept(acceptJson(recipient = "did:peer:2.Ez6LSsomeoneelse"))

        // Then
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should ignore an accept for a whistle that is already active`() = runTest {
        // Given a redelivered accept for a whistle that has already been rebound
        givenPending(status = ConversationStatus.ACTIVE)

        // When
        repository.handleWhistleAccept(acceptJson())

        // Then no second rebind onto whatever DID arrived last
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should ignore an accept whose auto reply has already been stored`() = runTest {
        // Given a redelivery of an accept whose whistle has its auto reply on file
        givenPending()
        whenever(messageDao.findBySenderAndWireId(any(), eq(AUTO_REPLY_ID))).thenReturn(mock())

        // When
        repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))

        // Then
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should drop an accept whose id falls outside section 2`() = runTest {
        // Given a pending whistle, and accepts that reach the handler past the dispatch gate with
        // ids the gateway never sends (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle")
        givenPending()

        // When
        for (id in OUT_OF_RANGE_IDS) {
            repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY, id = id))
        }

        // Then each counts as an accept with no id: nothing is rebound, activated or stored
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should accept an id of 128 printable ASCII characters and store the auto reply under the whistle's id`() = runTest {
        // Given the longest id section 2 allows
        givenPending()
        val longest = "~".repeat(128)

        // When
        repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY, id = longest))

        // Then
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.ACTIVE.name)
        assertEquals(AUTO_REPLY_ID, capturedMessages().single().id)
    }

    @Test
    fun `should drop an accept that is not readable JSON`() = runTest {
        // When
        repository.handleWhistleAccept("{not json")

        // Then
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should report an accept that activated the whistle with its muted and hidden flags`() = runTest {
        // Then - the inbound handler shows "neutral New message", stays silent for a muted whistle and
        // notifies a hidden one as a chat, never as a whistle
        val rows = listOf(false to false, true to false, false to true)

        rows.forEachIndexed { i, (muted, hidden) ->
            givenPending(isMuted = muted, isHidden = hidden)

            val result = repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))

            assertEquals("row $i", WhistleInboundResult.Applied(isMuted = muted, isHidden = hidden), result)
            verify(conversationDao, org.mockito.kotlin.atLeastOnce()).updateStatus(CONVERSATION_ID, ConversationStatus.ACTIVE.name)
        }
    }

    @Test
    fun `should report that the whistle a redelivered accept stored a reply for is hidden`() = runTest {
        // Given an active, hidden whistle whose first delivery died before the auto reply
        givenPending(status = ConversationStatus.ACTIVE, isHidden = true)

        // When
        val result = repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))

        // Then
        assertEquals(WhistleInboundResult.Applied(isMuted = false, isHidden = true), result)
    }

    @Test
    fun `should report an accept it dropped as without effect`() = runTest {
        // Given no pending record under that nonce
        whenever(naviaRepository.getSecureData("pending_whistles", "someone-elses-nonce"))
            .thenReturn(Result.Success(null))

        // Then
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleAccept(acceptJson(nonce = "someone-elses-nonce")))
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleAccept("{not json"))
    }

    @Test
    fun `should report a redelivered accept as without effect`() = runTest {
        // Given an active whistle whose auto reply is already on file
        givenPending(status = ConversationStatus.ACTIVE)
        whenever(messageDao.findBySenderAndWireId(any(), eq(AUTO_REPLY_ID))).thenReturn(mock())

        // Then
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY)))
    }

    @Test
    fun `should drop an accept that carries no ratchet bundle, and start no session`() = runTest {
        // Given a pending whistle
        givenPending()

        // When the accept names a thread DID and no `rk`
        val result = repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY, withBundle = false))

        // Then the whistle stays as it was: no rebind, no session, no auto reply
        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(naviaRepository, never()).startRatchetSession(any(), any(), any())
    }

    @Test
    fun `should drop an accept whose bundle has no ML-KEM key, and start no session`() = runTest {
        givenPending()

        val result = repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY, withoutKem = true))

        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(naviaRepository, never()).startRatchetSession(any(), any(), any())
    }

    @Test
    fun `should drop an accept whose bundle the engine refuses, and not throw to be redelivered`() = runTest {
        givenPending()
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Error(AppError.ValidationError("refused")))

        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY)))
    }

    @Test
    fun `should start the session to the thread DID from the accept's bundle, pinning its key`() = runTest {
        givenPending()

        repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))

        verify(naviaRepository).startRatchetSession(WHISTLE_DID, THREAD_DID, TEST_PEER_BUNDLE)
    }

    // close

    @Test
    fun `should close the conversation when the organisation closes the thread`() = runTest {
        // Given an active whistle whose organisation participant is the thread DID
        givenActiveThread()

        // When
        repository.handleWhistleClose(closeJson(note = CLOSE_NOTE))

        // Then history stays readable; only sending is disabled
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
        // ...and the whistle DID gets its closing advertise (docs/protocols/push.md, "Advertise attributes and hints")
        assertEquals(listOf(WHISTLE_DID), wire.retired)
        val stored = capturedMessages().single()
        // Stored under the thread DID and the close's id as its wire id, with a local key of its own
        assertEquals(CLOSE_ID, stored.wireId)
        assertNotEquals(CLOSE_ID, stored.id)
        assertTrue(UUID_V4.matches(stored.id))
        assertEquals(CLOSE_NOTE, stored.content)
        assertEquals(THREAD_DID, stored.senderId)
        verify(messageDao).findBySenderAndWireId(THREAD_DID, CLOSE_ID)
    }

    @Test
    fun `should store the close note although another sender's message carries the close id`() = runTest {
        // Given an active thread, and a message from someone else whose wire id is the close's id
        givenActiveThread()
        whenever(messageDao.findBySenderAndWireId(eq("did:peer:2.Ez6LSsomeoneElse"), eq(CLOSE_ID))).thenReturn(mock())

        // When
        repository.handleWhistleClose(closeJson(note = CLOSE_NOTE))

        // Then the id is unique per sender, so it does not suppress the organisation's note
        assertEquals(CLOSE_NOTE, capturedMessages().single().content)
    }

    @Test
    fun `should refuse a close from a thread DID that arrived without the ratchet`() = runTest {
        // Given an active whistle, and a close from its thread DID the transport marks bare
        givenActiveThread()
        val bare = JSONObject(closeJson(note = CLOSE_NOTE)).put("channel", "bare").toString()

        // When
        val result = repository.handleWhistleClose(bare)

        // Then only the opener DID may close bare: the thread stays open and no note is stored
        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should take a close from a thread DID that arrived inside the ratchet`() = runTest {
        givenActiveThread()
        val sealed = JSONObject(closeJson(note = CLOSE_NOTE)).put("channel", "ratchet").toString()

        repository.handleWhistleClose(sealed)

        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
    }

    @Test
    fun `should add no second note for a replayed close`() = runTest {
        // Given the note of this close, stored by a first run under the thread DID
        givenActiveThread()
        whenever(messageDao.findBySenderAndWireId(eq(THREAD_DID), eq(CLOSE_ID))).thenReturn(mock())

        // When
        repository.handleWhistleClose(closeJson(note = CLOSE_NOTE))

        // Then
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should store the note before turning the thread CLOSED, so a close that died between them is finished by its replay`() = runTest {
        // Given an active whistle, and a first run killed by the status write
        givenActiveThread()
        whenever(conversationDao.updateStatus(any(), any())).thenThrow(IllegalStateException("process killed"))

        // When the first run dies, and the journal runs the frame again
        val failure = runCatching { repository.handleWhistleClose(closeJson(note = CLOSE_NOTE)) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        val note = capturedMessages().single()
        whenever(conversationDao.updateStatus(any(), any())).thenReturn(Unit)
        whenever(messageDao.findBySenderAndWireId(any(), eq(CLOSE_ID))).thenReturn(note)
        val replayed = repository.handleWhistleClose(closeJson(note = CLOSE_NOTE))

        // Then the note went in once, ahead of the status, and the replay still closed the thread
        assertTrue(replayed is WhistleInboundResult.Applied)
        assertEquals(CLOSE_ID, note.wireId)
        verify(messageDao, times(1)).insertNewMessage(any())
    }

    @Test
    fun `should leave a thread alone when a close arrives after a restore, with an empty journal, for a thread the archive did not carry`() = runTest {
        // Given a restored device: whistle threads are not in an archive, so nothing resolves the
        // thread DID, and no journal row recognises the redelivered frame
        whenever(conversationDao.findWhistleConversationCandidates(any())).thenReturn(emptyList())
        whenever(conversationDao.findPeerConversationCandidates(any())).thenReturn(emptyList())

        // When
        val result = repository.handleWhistleClose(closeJson(note = CLOSE_NOTE))

        // Then it changes nothing and stores nothing
        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should close without a system line when the organisation sent no note`() = runTest {
        // Given
        givenActiveThread()

        // When
        repository.handleWhistleClose(closeJson(note = null))

        // Then
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should ignore a close for a thread it does not know`() = runTest {
        // Given
        whenever(conversationDao.findWhistleConversationCandidates(any())).thenReturn(emptyList())

        // When
        repository.handleWhistleClose(closeJson())

        // Then
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should ignore a close for a thread that is already closed`() = runTest {
        // Given
        givenActiveThread(status = ConversationStatus.CLOSED)

        // When
        repository.handleWhistleClose(closeJson(note = CLOSE_NOTE))

        // Then
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should report a close that ended the thread`() = runTest {
        // Given
        givenActiveThread()

        // Then
        assertEquals(WhistleInboundResult.Applied(isMuted = false, isHidden = false), repository.handleWhistleClose(closeJson(note = CLOSE_NOTE)))
    }

    @Test
    fun `should report that the thread a close ended is hidden`() = runTest {
        // Given - the source hid the active thread
        givenActiveThread(isHidden = true)

        // When
        val result = repository.handleWhistleClose(closeJson(note = CLOSE_NOTE))

        // Then
        assertEquals(WhistleInboundResult.Applied(isMuted = false, isHidden = true), result)
    }

    @Test
    fun `should report that the thread a close ended is muted`() = runTest {
        // Given - the source muted the active thread
        givenActiveThread(isMuted = true)

        // When
        val result = repository.handleWhistleClose(closeJson(note = CLOSE_NOTE))

        // Then - closed all the same, and the inbound handler keeps it silent
        assertEquals(WhistleInboundResult.Applied(isMuted = true, isHidden = false), result)
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
    }

    @Test
    fun `should report a close for an unknown or closed thread as without effect`() = runTest {
        // Given
        givenActiveThread(status = ConversationStatus.CLOSED)

        // Then
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleClose(closeJson(note = CLOSE_NOTE)))
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleClose("{not json"))
    }

    @Test
    fun `should ignore a close whose id falls outside section 2`() = runTest {
        // Given an active thread, and closes that reach the handler past the dispatch gate with ids
        // the gateway never sends (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle")
        givenActiveThread()

        // When
        for (id in OUT_OF_RANGE_IDS) {
            repository.handleWhistleClose(closeJson(note = CLOSE_NOTE, id = id))
        }

        // Then each counts as a close with no id: the thread stays open and no note is stored
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should store the close note under an id of 128 printable ASCII characters`() = runTest {
        // Given the longest id section 2 allows
        givenActiveThread()
        val longest = "~".repeat(128)

        // When
        repository.handleWhistleClose(closeJson(note = CLOSE_NOTE, id = longest))

        // Then
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
        assertEquals(longest, capturedMessages().single().wireId)
    }

    @Test
    fun `should send a close on the whistle's link and mark the conversation closed`() = runTest {
        // Given
        givenActiveThread()

        // When
        val result = repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then the close leaves from the whistle account, on its own link, and the link is retired
        assertTrue(result is Result.Success)
        assertEquals(WHISTLE_DID, wire.sent.single().whistleDid)
        assertEquals(THREAD_DID, wire.sent.single().to)
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
        assertEquals(listOf(WHISTLE_DID), wire.retired)
        verify(naviaRepository, never()).packRouted(any(), any(), any())

        val envelope = JSONObject(capturedPackedEnvelope())
        assertEquals("https://didcomm.org/navia-whistle/1.0/close", envelope.getString("type"))
        assertEquals(WHISTLE_DID, envelope.getString("from"))
        assertEquals(THREAD_DID, envelope.getJSONArray("to").getString(0))
        assertEquals("source_left", envelope.getJSONObject("body").getString("reason"))
    }

    @Test
    fun `should send the erase to the opener DID and succeed when the mediator acked it`() = runTest {
        givenActiveThread()

        val result = repository.eraseAtOrganisation(CONVERSATION_ID)

        assertTrue(result is Result.Success)
        assertEquals(WHISTLE_DID, wire.sent.single().whistleDid)
        assertEquals(OPENER_DID, wire.sent.single().to)
        assertEquals("https://didcomm.org/navia-whistle/1.0/erase", JSONObject(wire.sent.single().envelope).getString("type"))
        verify(messageRepository, never()).deleteConversation(any(), any())
    }

    @Test
    fun `should fail the erase and delete nothing for any answer but an ack`() = runTest {
        givenActiveThread()
        val answers = listOf(AckResult.Nacked(NackCode.INVALID, null), AckResult.TimedOut, AckResult.NotConnected, AckResult.Failed("dropped"))

        answers.forEach { answer ->
            wire.answers.addLast(answer)

            val result = repository.eraseAtOrganisation(CONVERSATION_ID)

            assertTrue("$answer is not an erase", result is Result.Error)
        }

        verify(messageRepository, never()).deleteConversation(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
        assertTrue(wire.retired.isEmpty())
    }

    @Test
    fun `should fail the erase when no opener DID is known and send nothing`() = runTest {
        givenActiveThread()
        whenever(orgDirectoryRepository.observeDirectory()).thenReturn(flowOf(cachedDirectory().copy(orgs = emptyList())))

        val result = repository.eraseAtOrganisation(CONVERSATION_ID)

        assertTrue(result is Result.Error)
        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `should omit thread id and note from a source-side close`() = runTest {
        // Given
        givenActiveThread()

        // When
        repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then the source never stores a thread id and has no note to send
        val body = JSONObject(capturedPackedEnvelope()).getJSONObject("body")
        assertEquals(setOf("reason"), body.keys().asSequence().toSet())
    }

    @Test
    fun `should leave the whistle active when the close is refused`() = runTest {
        // Given
        givenActiveThread()
        wire.answers += AckResult.Nacked(NackCode.FORBIDDEN, null)

        // When
        val result = repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then telling the user it is closed when the organisation was never informed would be a
        // lie, and would disable the only control that could retry
        assertTrue((result as Result.Error).exception is AppError.NetworkError)
        verify(conversationDao, never()).updateStatus(any(), any())
        assertTrue(wire.retired.isEmpty())
    }

    @Test
    fun `should leave the whistle active when the close cannot be sent`() = runTest {
        // Given
        givenActiveThread()
        wire.failWith = IllegalStateException("not connected")

        // When
        val result = repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then
        assertTrue((result as Result.Error).exception is AppError.NetworkError)
        verify(conversationDao, never()).updateStatus(any(), any())
        assertTrue(wire.retired.isEmpty())
    }

    @Test
    fun `should treat closing an already closed whistle as a no-op`() = runTest {
        // Given
        givenActiveThread(status = ConversationStatus.CLOSED)

        // When
        val result = repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then
        assertTrue(result is Result.Success)
        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `should refuse to close a conversation that is not a whistle`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(pendingEntity().copy(type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))

        // When
        val result = repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then
        assertTrue((result as Result.Error).exception is AppError.ValidationError)
        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `should wake the link and wait for it before sending a close`() = runTest {
        // Given a link that is down and comes up when it is woken, a moment later
        givenActiveThread()
        wire.up = false
        val cameUp = CompletableDeferred<Unit>()
        val closing = async {
            repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)
        }
        runCurrent()

        // Then nothing is sent and the conversation is untouched until it has
        assertEquals(listOf(WHISTLE_DID), wire.wakes)
        assertTrue(wire.sent.isEmpty())
        verify(conversationDao, never()).updateStatus(any(), any())

        // When the link authenticates
        wire.up = true
        cameUp.complete(Unit)
        testScheduler.advanceTimeBy(1_000L)

        // Then the close goes out on this same attempt
        assertTrue(closing.await() is Result.Success)
        assertEquals(1, wire.sent.size)
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
    }

    @Test
    fun `should leave the whistle active when the link does not come up before the close`() = runTest {
        // Given a link that is still down when the wait runs out
        givenActiveThread()
        wire.up = false

        // When
        val result = repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then the same outcome as a failed send: an error to retry from and an ACTIVE whistle
        assertTrue((result as Result.Error).exception is AppError.NetworkError)
        assertTrue(wire.sent.isEmpty())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    // thread rebind (`docs/protocols/whistles.md`, "Handshake messages")

    @Test
    fun `should move the ratchet pair and, inside its transaction, the organisation's messages, tombstones, quotes and participant, then wake the link`() = runTest {
        // Given an accepted thread, in which a reply quotes one of the organisation's messages and one quotes our own
        givenActiveThread()
        val quotesOrganisation = quotingRow("q-1", ReplyTo(QUOTED_ID, THREAD_DID, ReplyKind.TEXT, "what they said"))
        val quotesUs = quotingRow("q-2", ReplyTo(QUOTED_ID, WHISTLE_DID, ReplyKind.TEXT, "what we said"))
        whenever(messageDao.getQuotingRowsOf(CONVERSATION_ID)).thenReturn(listOf(quotesOrganisation, quotesUs))

        // When the organisation moves it to a new DID, inside the ratchet
        val result = repository.handleWhistleRebind(rebindJson())

        // Then the ratchet step carries the rest: the messages, the tombstones, the quotes, and the participant last
        val order = inOrder(naviaRepository, messageDao, conversationDao)
        order.verify(naviaRepository).rebindRatchetPeer(eq(WHISTLE_DID), eq(THREAD_DID), eq(NEW_THREAD_DID), eq(TEST_PEER_BUNDLE), any())
        order.verify(messageDao).reassignWireSender(CONVERSATION_ID, THREAD_DID, NEW_THREAD_DID)
        order.verify(messageDao).reassignTombstoneSender(CONVERSATION_ID, THREAD_DID, NEW_THREAD_DID)
        val rewritten = argumentCaptor<String>()
        order.verify(messageDao).updateReplyQuote(eq("q-1"), rewritten.capture())
        assertEquals(NEW_THREAD_DID, ReplyToCodec.decode(rewritten.firstValue)?.senderId)
        assertEquals("what they said", ReplyToCodec.decode(rewritten.firstValue)?.text)
        val participants = argumentCaptor<String>()
        order.verify(conversationDao).updateParticipants(eq(CONVERSATION_ID), participants.capture())
        val moved = ConversationMapper.toDomainModel(pendingEntity().copy(participants = participants.firstValue))
        assertEquals(NEW_THREAD_DID, moved.participants.single { !it.isCurrentUser }.userId)
        assertEquals(WHISTLE_DID, moved.participants.single { it.isCurrentUser }.userId)
        // A quote of our own message is left as it is
        verify(messageDao, never()).updateReplyQuote(eq("q-2"), any())
        // The link is asked for the first frame owed to the new DID: at once when it is up, else when it comes up
        assertEquals(listOf(WHISTLE_DID to 0L), wire.wakesAfter)
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
        // Nothing to notify
        assertEquals(WhistleInboundResult.Unchanged, result)
    }

    @Test
    fun `should apply a rebind whose body has members it does not know, to a muted and hidden whistle too`() = runTest {
        givenActiveThread(isMuted = true, isHidden = true)

        val result = repository.handleWhistleRebind(rebindJson(extraBodyMember = true))

        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(naviaRepository).rebindRatchetPeer(eq(WHISTLE_DID), eq(THREAD_DID), eq(NEW_THREAD_DID), eq(TEST_PEER_BUNDLE), any())
        verify(conversationDao).updateParticipants(eq(CONVERSATION_ID), any())
    }

    @Test
    fun `should refuse a rebind that did not come inside the ratchet, and write nothing`() = runTest {
        givenActiveThread()

        // A bare frame proves nothing about the session, and so does a document with no channel at all
        repository.handleWhistleRebind(rebindJson(channel = InboundChannel.BARE))
        repository.handleWhistleRebind(rebindJson(channel = null))

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a rebind from a DID that is not the organisation's participant of this whistle`() = runTest {
        givenActiveThread()
        // The whistle's own DID resolves to this very conversation, as its participant, and is still no organisation DID
        whenever(conversationDao.findPeerConversationCandidates(WHISTLE_DID)).thenReturn(listOf(pendingEntity(peerDid = THREAD_DID, status = ConversationStatus.ACTIVE)))

        // The opener DID, a stranger, and the whistle's own DID as sender
        repository.handleWhistleRebind(rebindJson(from = OPENER_DID))
        repository.handleWhistleRebind(rebindJson(from = OTHER_DID))
        repository.handleWhistleRebind(rebindJson(from = WHISTLE_DID))

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a rebind addressed to another account than the whistle's own`() = runTest {
        givenActiveThread()

        repository.handleWhistleRebind(rebindJson(to = SECOND_WHISTLE_DID))
        repository.handleWhistleRebind(rebindJson(to = null))

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a rebind for a whistle that is closed or still pending`() = runTest {
        // A closed one has retired its link and takes nothing more
        givenActiveThread(status = ConversationStatus.CLOSED)
        repository.handleWhistleRebind(rebindJson())
        // A pending one has the shared opener DID as its organisation participant, which no thread DID is
        val pending = pendingEntity(peerDid = THREAD_DID, status = ConversationStatus.PENDING)
        whenever(conversationDao.findPeerConversationCandidates(THREAD_DID)).thenReturn(listOf(pending))
        repository.handleWhistleRebind(rebindJson())

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a rebind for a thread no whistle of ours has`() = runTest {
        // Nothing resolves the sender
        repository.handleWhistleRebind(rebindJson())

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a rebind for a direct chat whose peer sent it`() = runTest {
        // The same sender DID in a direct chat is no whistle
        val direct = ConversationMapper.toEntity(
            Conversation(
                id = "direct-1",
                name = null,
                participants = listOf(
                    Participant(WHISTLE_DID, "", null, ParticipantRole.MEMBER, 0L, true),
                    Participant(THREAD_DID, "Ana", null, ParticipantRole.MEMBER, 0L, false),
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
        whenever(conversationDao.findPeerConversationCandidates(THREAD_DID)).thenReturn(listOf(direct))

        repository.handleWhistleRebind(rebindJson())

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a new thread DID that is not a well-formed did peer 2, or that is missing`() = runTest {
        givenActiveThread()

        repository.handleWhistleRebind(rebindJson(threadDid = "not-a-did"))
        repository.handleWhistleRebind(rebindJson(threadDid = "did:peer:2.Ez6LSnew thread"))
        repository.handleWhistleRebind(rebindJson(threadDid = "did:peer:2"))
        repository.handleWhistleRebind(rebindJson(threadDid = "did:peer:2.Ez" + "a".repeat(2_100)))
        repository.handleWhistleRebind(rebindJson(threadDid = null))

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a new thread DID that is the whistle DID, the old thread DID, the opener DID or a server DID`() = runTest {
        givenActiveThread()
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn("did:peer:2.Ez6LSserver")

        repository.handleWhistleRebind(rebindJson(threadDid = WHISTLE_DID))
        repository.handleWhistleRebind(rebindJson(threadDid = THREAD_DID))
        // The directory's DID for the organisation: the DID every whistle to it shares
        repository.handleWhistleRebind(rebindJson(threadDid = OPENER_DID))
        repository.handleWhistleRebind(rebindJson(threadDid = com.nyx.nyxchat.BuildConfig.FIXED_MEDIATOR_DID))
        repository.handleWhistleRebind(rebindJson(threadDid = "did:peer:2.Ez6LSserver"))

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a new thread DID another conversation or a group member already has`() = runTest {
        givenActiveThread()
        val direct = ConversationMapper.toEntity(
            Conversation(
                id = "direct-1",
                name = null,
                participants = listOf(
                    Participant("did:peer:2.Ez6LSmine", "", null, ParticipantRole.MEMBER, 0L, true),
                    Participant(NEW_THREAD_DID, "Ana", null, ParticipantRole.MEMBER, 0L, false),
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
        whenever(conversationDao.findAnyConversationCandidates(NEW_THREAD_DID)).thenReturn(listOf(direct))
        repository.handleWhistleRebind(rebindJson())
        verifyRebindRefused()

        // A member of a group whose row the participants do not list yet
        whenever(conversationDao.findAnyConversationCandidates(NEW_THREAD_DID)).thenReturn(emptyList())
        whenever(groupMemberDao.findMemberByGroupDid(NEW_THREAD_DID)).thenReturn(mock())
        repository.handleWhistleRebind(rebindJson())
        verifyRebindRefused()
    }

    @Test
    fun `should refuse a rebind whose bundle is missing or does not decode`() = runTest {
        givenActiveThread()

        repository.handleWhistleRebind(rebindJson(withBundle = false))
        repository.handleWhistleRebind(rebindJson(bundle = JSONObject().put("ik", TEST_PEER_BUNDLE.encodedIk())))
        repository.handleWhistleRebind(rebindJson(bundle = JSONObject().put("ik", "short").put("otk", "short")))
        repository.handleWhistleRebind(rebindJson(bundle = TEST_PEER_BUNDLE.encoded().put("ik", 7)))
        // A version-1 bundle: both keys, no ML-KEM key
        repository.handleWhistleRebind(rebindJson(bundle = TEST_PEER_BUNDLE.encoded().also { it.remove("kem") }))

        verifyRebindRefused()
    }

    @Test
    fun `should refuse a rebind with no body, a body that is not an object, or no sender`() = runTest {
        givenActiveThread()

        repository.handleWhistleRebind(rebindJson(body = null))
        repository.handleWhistleRebind(rebindJson(body = "just some text"))
        repository.handleWhistleRebind(rebindJson(from = null))
        repository.handleWhistleRebind("{not json")

        verifyRebindRefused()
    }

    @Test
    fun `should run the whole rebind again after a failed write, from the participant that is still the old one`() = runTest {
        // Given the participant write fails, which in the real step undoes the ratchet move and the writes before it
        givenActiveThread()
        whenever(conversationDao.updateParticipants(any(), any()))
            .thenThrow(IllegalStateException("the write failed"))
            .thenReturn(Unit)

        // When the frame is redelivered after the failure
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.handleWhistleRebind(rebindJson()) } }
        assertTrue("the link is not asked before the move is committed", wire.wakesAfter.isEmpty())
        val result = repository.handleWhistleRebind(rebindJson())

        // Then the second run does all of it again, and only then asks for the first frame
        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(naviaRepository, times(2)).rebindRatchetPeer(eq(WHISTLE_DID), eq(THREAD_DID), eq(NEW_THREAD_DID), eq(TEST_PEER_BUNDLE), any())
        verify(messageDao, times(2)).reassignWireSender(CONVERSATION_ID, THREAD_DID, NEW_THREAD_DID)
        verify(messageDao, times(2)).reassignTombstoneSender(CONVERSATION_ID, THREAD_DID, NEW_THREAD_DID)
        verify(conversationDao, times(2)).updateParticipants(eq(CONVERSATION_ID), any())
        assertEquals(listOf(WHISTLE_DID to 0L), wire.wakesAfter)
    }

    @Test
    fun `should leave the participant and the messages alone when the ratchet step fails, and let the journal retry`() = runTest {
        givenActiveThread()
        whenever(naviaRepository.rebindRatchetPeer(any(), any(), any(), any(), any()))
            .thenReturn(Result.Error(AppError.GeneralError("the session could not be moved")))

        assertThrows(IllegalStateException::class.java) { runBlocking { repository.handleWhistleRebind(rebindJson()) } }

        verify(messageDao, never()).reassignWireSender(any(), any(), any())
        verify(conversationDao, never()).updateParticipants(any(), any())
        assertTrue(wire.wakes.isEmpty())
        assertTrue(wire.wakesAfter.isEmpty())
    }

    @Test
    fun `should find nothing to do for a rebind that arrives after the participant already moved`() = runTest {
        // Given the thread already points at the new DID, and the same frame comes again
        val moved = pendingEntity(peerDid = NEW_THREAD_DID, status = ConversationStatus.ACTIVE)
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(moved)
        whenever(conversationDao.findPeerConversationCandidates(NEW_THREAD_DID)).thenReturn(listOf(moved))

        val result = repository.handleWhistleRebind(rebindJson())

        assertEquals(WhistleInboundResult.Unchanged, result)
        verifyRebindRefused()
    }

    @Test
    fun `should close a thread on an opener close that names its new DID, and not on one that names the old one`() = runTest {
        // Given a thread that moved: the participant is the new DID
        val moved = pendingEntity(peerDid = NEW_THREAD_DID, status = ConversationStatus.ACTIVE)
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(moved))

        // When the opener closes it once for each DID, the old one first
        repository.handleWhistleClose(openerCloseJson(threadDid = THREAD_DID))
        verify(conversationDao, never()).updateStatus(any(), any())
        repository.handleWhistleClose(openerCloseJson(threadDid = NEW_THREAD_DID))

        // Then only the one naming the DID the participant carries closes it
        verify(conversationDao, times(1)).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
    }

    /** No refused rebind writes: not the ratchet pair, not a message, not the participant, and the link is not woken. */
    private suspend fun verifyRebindRefused() {
        verify(naviaRepository, never()).rebindRatchetPeer(any(), any(), any(), any(), any())
        verify(messageDao, never()).reassignWireSender(any(), any(), any())
        verify(messageDao, never()).reassignTombstoneSender(any(), any(), any())
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
        assertTrue(wire.wakes.isEmpty())
        assertTrue(wire.wakesAfter.isEmpty())
    }

    // the DID the user read is the DID we encrypt for

    @Test
    fun `should refuse to open when the entry changed its DID since the user read it`() = runTest {
        // Given a fresh fetch that verifies but carries a different opener DID than the entry the
        // user actually saw and decided to trust
        whenever(orgDirectoryRepository.getOrganization(ORG_ID))
            .thenReturn(Result.Success(organization().copy(did = "did:peer:2.Ez6LSswapped")))

        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then the first message - the one most likely to name names - is never encrypted for a
        // recipient the user did not choose, and nothing at all is created
        assertTrue((result as Result.Error).exception is AppError.DirectoryEntryChanged)
        verifyNoInteractions(naviaRepository)
        assertTrue(wire.wakes.isEmpty())
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should check the DID before the active flag`() = runTest {
        // Given an entry that both swapped its DID and went inactive
        whenever(orgDirectoryRepository.getOrganization(ORG_ID))
            .thenReturn(Result.Success(organization(active = false).copy(did = "did:peer:2.Ez6LSswapped")))

        // When
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)

        // Then the substituted DID is the more serious of the two and is what the user is told
        assertTrue((result as Result.Error).exception is AppError.DirectoryEntryChanged)
    }

    @Test
    fun `should open when the fresh entry still carries the DID the user read`() = runTest {
        // When
        val result = openAndLinkUp()

        // Then
        assertTrue(result is Result.Success)
        assertEquals(OPENER_DID, JSONObject(capturedPackedEnvelope()).getJSONArray("to").getString(0))
    }

    // a thread DID must not already be spoken for

    @Test
    fun `should drop an accept whose thread DID is already a direct contact`() = runTest {
        // Given a pending whistle, and an accept arriving from a DID that already identifies a
        // contact on this device
        givenPending()
        val directRow = ConversationMapper.toEntity(
            Conversation(
                id = "direct-1",
                name = null,
                participants = listOf(
                    Participant("did:peer:2.Ez6LSmine", "", null, ParticipantRole.MEMBER, 0L, true),
                    Participant(THREAD_DID, "Ana", null, ParticipantRole.MEMBER, 0L, false),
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
        whenever(conversationDao.findAnyConversationCandidates(THREAD_DID)).thenReturn(listOf(directRow))

        // When
        repository.handleWhistleAccept(acceptJson())

        // Then rebinding would have diverted that contact's messages into the whistle, because
        // inbound routing is by sender DID alone
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should drop an accept whose thread DID a contact moved away from`() = runTest {
        givenPending()
        val participants = listOf(
            Participant("did:peer:2.Ez6LSmine", "", null, ParticipantRole.MEMBER, 0L, true),
            Participant("did:peer:2.Ez6LSmoved", "Ana", null, ParticipantRole.MEMBER, 0L, false, formerDid = THREAD_DID, formerUntil = 1L),
        )
        val directRow = ConversationMapper.toEntity(Conversation(id = "direct-1", name = null, participants = participants, lastMessage = null, unreadCount = 0, isPinned = false, createdAt = 0L, updatedAt = 0L, type = ConversationType.DIRECT, status = ConversationStatus.ACTIVE, avatarUrl = null))
        whenever(conversationDao.findAnyConversationCandidates(THREAD_DID)).thenReturn(listOf(directRow))

        repository.handleWhistleAccept(acceptJson())

        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should drop an accept whose thread DID is already a known group member`() = runTest {
        // Given a DID that is in the member table but not yet on any conversation's participants
        givenPending()
        whenever(groupMemberDao.findMemberByGroupDid(THREAD_DID)).thenReturn(mock())

        // When
        repository.handleWhistleAccept(acceptJson())

        // Then
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should accept when the thread DID collides only with the whistle being accepted`() = runTest {
        // Given the whistle's own row coming back as a candidate, which it legitimately does
        givenPending()
        whenever(conversationDao.findAnyConversationCandidates(THREAD_DID))
            .thenReturn(listOf(pendingEntity()))

        // When
        repository.handleWhistleAccept(acceptJson())

        // Then its own row is not a collision with itself
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.ACTIVE.name)
    }

    // open replay (EA2)

    /** The Navia secure store as a map, so a record written by one call is read by the next. */
    private val secureStore = java.util.concurrent.ConcurrentHashMap<String, String>()

    private suspend fun givenInMemorySecureStore() {
        whenever(naviaRepository.getSecureData(any(), any())).thenAnswer { Result.Success(secureStore[it.getArgument<String>(1)]) }
        whenever(naviaRepository.storeSecureData(any(), any(), any())).thenAnswer {
            secureStore[it.getArgument<String>(1)] = it.getArgument<String>(2)
            Result.Success(Unit)
        }
        whenever(naviaRepository.updateSecureData(any(), any(), any())).thenAnswer {
            secureStore[it.getArgument<String>(1)] = it.getArgument<String>(2)
            Result.Success(Unit)
        }
        whenever(naviaRepository.removeSecureData(any(), any())).thenAnswer {
            secureStore.remove(it.getArgument<String>(1))
            Result.Success(Unit)
        }
        whenever(conversationDao.getConversationById(any())).thenReturn(pendingEntity())
    }

    private fun pendingRecord(nonce: String) = JSONObject(secureStore.getValue(nonce))

    /** Moves the last send of [nonce]'s open back, as if [AppConstants.Whistle.OPEN_MIN_GAP_MS] had passed. */
    private fun ageLastAttempt(nonce: String) {
        secureStore[nonce] = pendingRecord(nonce).put("open_last_attempt_at", 0L).toString()
    }

    /** Opens a whistle with the link up and no answer to its open, so the open stays unconfirmed; returns the nonce. */
    private suspend fun givenOpenedButUnconfirmed(): String {
        givenInMemorySecureStore()
        wire.answers += AckResult.TimedOut
        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)
        val queued = capturedMessages()
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(queued)
        whenever(messageDao.getFailedMessages()).thenReturn(emptyList())
        repository.onLinkUp(WHISTLE_DID)
        return capturedStoredNonce()
    }

    /** Opens a whistle and brings its link up once. */
    private suspend fun openAndLinkUp(): Result<String> {
        givenInMemorySecureStore()
        val result = repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)
        repository.onLinkUp(WHISTLE_DID)
        return result
    }

    @Test
    fun `a link that comes up has what failed from its account replayed, under its own reach`() = runTest {
        repository.onLinkUp(WHISTLE_DID)

        assertEquals(listOf<Pair<String, String?>>(WHISTLE_DID to WHISTLE_DID), replayed)
    }

    @Test
    fun `an open the mediator confirmed is marked confirmed, held for the accept and never sent again`() = runTest {
        openAndLinkUp()

        val nonce = capturedStoredNonce()
        assertTrue(pendingRecord(nonce).getBoolean("open_confirmed"))
        assertEquals(1, pendingRecord(nonce).getInt("open_attempts"))
        assertEquals(listOf(WHISTLE_DID to AppConstants.Whistle.ACCEPT_HOLD_MS), wire.held)

        ageLastAttempt(nonce)
        repository.onLinkUp(WHISTLE_DID)
        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `an open whose answer did not come is recorded as unconfirmed under its own id`() = runTest {
        val nonce = givenOpenedButUnconfirmed()

        val record = pendingRecord(nonce)
        assertFalse(record.getBoolean("open_confirmed"))
        assertEquals(1, record.getInt("open_attempts"))
        assertEquals(JSONObject(capturedPackedEnvelope()).getString("id"), record.getString("open_id"))
        // Another try is scheduled, a gap later
        assertEquals(listOf(WHISTLE_DID to AppConstants.Whistle.OPEN_MIN_GAP_MS), wire.wakesAfter)
    }

    @Test
    fun `an unconfirmed open is sent again with the same id and nonce until it is confirmed`() = runTest {
        val nonce = givenOpenedButUnconfirmed()
        ageLastAttempt(nonce)

        repository.onLinkUp(WHISTLE_DID)

        val envelopes = capturedPackedEnvelopes().map(::JSONObject)
        assertEquals(2, envelopes.size)
        assertEquals(envelopes[0].getString("id"), envelopes[1].getString("id"))
        assertEquals(nonce, envelopes[1].getJSONObject("body").getString("nonce"))
        assertTrue(pendingRecord(nonce).getBoolean("open_confirmed"))
    }

    @Test
    fun `a send the mediator answers with replayed counts as delivered`() = runTest {
        val nonce = givenOpenedButUnconfirmed()
        ageLastAttempt(nonce)
        wire.answers += AckResult.Nacked(NackCode.REPLAYED, null)

        repository.onLinkUp(WHISTLE_DID)

        assertTrue(pendingRecord(nonce).getBoolean("open_confirmed"))
    }

    @Test
    fun `an open sent a moment ago is not sent again, and the link is woken when the gap is over`() = runTest {
        givenOpenedButUnconfirmed()
        wire.wakesAfter.clear()

        repository.onLinkUp(WHISTLE_DID)

        assertEquals(1, wire.sent.size)
        val (did, wait) = wire.wakesAfter.single()
        assertEquals(WHISTLE_DID, did)
        assertTrue("Waits out the rest of the gap, not more: $wait", wait in 1..AppConstants.Whistle.OPEN_MIN_GAP_MS)
    }

    @Test
    fun `an open that never confirms is given up after the bound and its messages are marked failed`() = runTest {
        val nonce = givenOpenedButUnconfirmed()

        repeat(AppConstants.Whistle.OPEN_MAX_ATTEMPTS - 1) {
            wire.answers += AckResult.TimedOut
            ageLastAttempt(nonce)
            repository.onLinkUp(WHISTLE_DID)
        }

        assertTrue(pendingRecord(nonce).getBoolean("open_given_up"))
        val queuedId = capturedMessages().single().id
        verify(messageDao).transitionStatus(queuedId, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
        assertEquals(AppConstants.Whistle.OPEN_MAX_ATTEMPTS, wire.sent.size)

        // And a given-up open is not sent again by a later link-up
        ageLastAttempt(nonce)
        repository.onLinkUp(WHISTLE_DID)
        assertEquals(AppConstants.Whistle.OPEN_MAX_ATTEMPTS, wire.sent.size)
    }

    @Test
    fun `an open sent while the link is not up is not counted as an attempt`() = runTest {
        givenInMemorySecureStore()
        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)
        val nonce = capturedStoredNonce()
        // The link drops between its authentication and the send
        wire.up = false

        repository.onLinkUp(WHISTLE_DID)

        assertEquals(0, pendingRecord(nonce).getInt("open_attempts"))
        assertFalse(pendingRecord(nonce).getBoolean("open_confirmed"))
        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `a given-up open sent again on request puts its messages back in the queue for the accept`() = runTest {
        val nonce = givenOpenedButUnconfirmed()
        repeat(AppConstants.Whistle.OPEN_MAX_ATTEMPTS - 1) {
            wire.answers += AckResult.TimedOut
            ageLastAttempt(nonce)
            repository.onLinkUp(WHISTLE_DID)
        }
        val row = capturedMessages().single()
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(emptyList())
        whenever(messageDao.getFailedMessages()).thenReturn(listOf(row.copy(status = MessageStatus.FAILED.name)))
        ageLastAttempt(nonce)
        wire.wakesAfter.clear()

        val result = repository.resendOpen(capturedConversation().id)

        assertEquals(WhistleOpenResend.SENT, result)
        verify(messageDao).transitionStatus(row.id, listOf(MessageStatus.FAILED.name), MessageStatus.SENDING.name)
        val record = pendingRecord(nonce)
        assertFalse(record.getBoolean("open_given_up"))
        assertEquals(0, record.getInt("open_attempts"))
        // The open itself leaves from the link, at once
        assertEquals(listOf(WHISTLE_DID to 0L), wire.wakesAfter)
    }

    @Test
    fun `a request to send the open again within the gap of the last send changes nothing`() = runTest {
        val nonce = givenOpenedButUnconfirmed()
        repeat(AppConstants.Whistle.OPEN_MAX_ATTEMPTS - 1) {
            wire.answers += AckResult.TimedOut
            ageLastAttempt(nonce)
            repository.onLinkUp(WHISTLE_DID)
        }

        val result = repository.resendOpen(capturedConversation().id)

        assertEquals(WhistleOpenResend.NOT_SENT, result)
        assertEquals(AppConstants.Whistle.OPEN_MAX_ATTEMPTS, wire.sent.size)
        assertTrue(pendingRecord(nonce).getBoolean("open_given_up"))
    }

    @Test
    fun `a whistle is awaiting its open until the mediator confirms it`() = runTest {
        givenOpenedButUnconfirmed()
        assertTrue(repository.isOpenUnconfirmed(capturedConversation().id))
        assertFalse(repository.isOpenUnconfirmed("another-conversation"))
    }

    @Test
    fun `a confirmed open is not awaited`() = runTest {
        openAndLinkUp()

        assertFalse(repository.isOpenUnconfirmed(capturedConversation().id))
    }

    @Test
    fun `a resend of a conversation with no unconfirmed open is an ordinary resend`() = runTest {
        openAndLinkUp()

        assertEquals(WhistleOpenResend.NOT_AN_OPEN, repository.resendOpen(capturedConversation().id))
        assertEquals(WhistleOpenResend.NOT_AN_OPEN, repository.resendOpen("another-conversation"))
    }

    @Test
    fun `a whistle that is no longer pending is not sent its open`() = runTest {
        val nonce = givenOpenedButUnconfirmed()
        ageLastAttempt(nonce)
        whenever(conversationDao.getConversationById(any())).thenReturn(pendingEntity(status = ConversationStatus.CLOSED))

        repository.onLinkUp(WHISTLE_DID)

        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `an accept that lands while the open is being confirmed is not undone by the confirmation`() = runTest {
        givenInMemorySecureStore()
        // The organisation's accept removes the record before the mediator's answer is read
        wire.onSend = { secureStore.keys.filter { it != "__pending_index" }.forEach(secureStore::remove) }

        repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE)
        repository.onLinkUp(WHISTLE_DID)

        assertTrue("The confirmation wrote the record back: $secureStore", secureStore.keys.none { it != "__pending_index" })
    }

    @Test
    fun `a link coming up for an accepted whistle sends its queue`() = runTest {
        // Given an active whistle
        givenActiveThread()
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(pendingEntity(peerDid = THREAD_DID, status = ConversationStatus.ACTIVE)))

        // When its link authenticates
        repository.onLinkUp(WHISTLE_DID)

        // Then what waited for the link goes, oldest first; what was refused is not sent again by a poll
        verify(messageRepository).flushWhistleQueue(CONVERSATION_ID, includeFailed = false)
        verify(messageRepository, never()).flushWhistleQueue(CONVERSATION_ID, includeFailed = true)
    }

    @Test
    fun `a link coming up for a whistle that owes nothing sends nothing`() = runTest {
        repository.onLinkUp(WHISTLE_DID)

        assertTrue(wire.sent.isEmpty())
        verify(messageRepository, never()).flushWhistleQueue(any(), any())
    }

    // busy (`docs/protocols/whistles.md`, "Handshake messages")

    private suspend fun givenConfirmedOpen(): String {
        openAndLinkUp()
        return capturedStoredNonce()
    }

    @Test
    fun `a busy answer keeps the open pending, records the wait and wakes the link when it is over`() = runTest {
        val nonce = givenConfirmedOpen()
        wire.wakesAfter.clear()
        val before = System.currentTimeMillis()

        val result = repository.handleWhistleBusy(busyJson(retryAfter = 900L))

        assertEquals(WhistleInboundResult.Unchanged, result)
        val until = pendingRecord(nonce).getLong("busy_until_at")
        assertTrue("The wait is retry_after_s from now: $until", until >= before + 900_000L && until <= System.currentTimeMillis() + 900_000L)
        assertEquals(listOf(WHISTLE_DID to 900_000L), wire.wakesAfter)
        // The whistle stays pending and its open stays confirmed: the accept still follows
        assertTrue(pendingRecord(nonce).getBoolean("open_confirmed"))
        verify(conversationDao, never()).updateStatus(any(), any())
        assertEquals(until, repository.busyRetryAt(capturedConversation().id).first())
    }

    @Test
    fun `a busy answer's retry time is held to the allowed range`() = runTest {
        val nonce = givenConfirmedOpen()

        repository.handleWhistleBusy(busyJson(retryAfter = 1L))
        val shortest = pendingRecord(nonce).getLong("busy_until_at") - System.currentTimeMillis()
        assertTrue("At least the minimum wait: $shortest", shortest > (AppConstants.Whistle.BUSY_MIN_RETRY_S - 5) * 1_000L)

        repository.handleWhistleBusy(busyJson(retryAfter = 999_999L))
        val longest = pendingRecord(nonce).getLong("busy_until_at") - System.currentTimeMillis()
        assertTrue("At most the maximum wait: $longest", longest <= AppConstants.Whistle.BUSY_MAX_RETRY_S * 1_000L)

        repository.handleWhistleBusy(busyJson(retryAfter = null))
        val defaulted = pendingRecord(nonce).getLong("busy_until_at") - System.currentTimeMillis()
        assertTrue("The default wait: $defaulted", defaulted > (AppConstants.Whistle.BUSY_DEFAULT_RETRY_S - 5) * 1_000L)
    }

    @Test
    fun `the open is sent again once the busy wait is over, under its own id and nonce`() = runTest {
        val nonce = givenConfirmedOpen()
        repository.handleWhistleBusy(busyJson(retryAfter = 900L))
        val first = JSONObject(capturedPackedEnvelope())

        // Not yet: the link comes up inside the wait and sends nothing
        repository.onLinkUp(WHISTLE_DID)
        assertEquals(1, wire.sent.size)

        // The wait is over
        secureStore[nonce] = pendingRecord(nonce).put("busy_until_at", System.currentTimeMillis() - 1L).toString()
        repository.onLinkUp(WHISTLE_DID)

        assertEquals(2, wire.sent.size)
        val again = JSONObject(wire.sent.last().envelope)
        assertEquals(first.getString("id"), again.getString("id"))
        assertEquals(first.getJSONObject("body").getString("nonce"), again.getJSONObject("body").getString("nonce"))
        assertEquals(0L, pendingRecord(nonce).getLong("busy_until_at"))
        assertEquals(1, pendingRecord(nonce).getInt("busy_resends"))
    }

    @Test
    fun `a busy answer is resent for at most the bound, then the whistle just waits for its accept`() = runTest {
        val nonce = givenConfirmedOpen()
        repeat(AppConstants.Whistle.BUSY_MAX_RESENDS) {
            repository.handleWhistleBusy(busyJson(retryAfter = 900L))
            secureStore[nonce] = pendingRecord(nonce).put("busy_until_at", System.currentTimeMillis() - 1L).toString()
            repository.onLinkUp(WHISTLE_DID)
        }
        assertEquals(1 + AppConstants.Whistle.BUSY_MAX_RESENDS, wire.sent.size)

        repository.handleWhistleBusy(busyJson(retryAfter = 900L))
        secureStore[nonce] = pendingRecord(nonce).put("busy_until_at", System.currentTimeMillis() - 1L).toString()
        repository.onLinkUp(WHISTLE_DID)

        assertEquals(1 + AppConstants.Whistle.BUSY_MAX_RESENDS, wire.sent.size)
    }

    @Test
    fun `a busy answer that names no pending whistle of ours is ignored`() = runTest {
        val nonce = givenConfirmedOpen()

        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleBusy(busyJson(nonce = "unknown-nonce")))
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleBusy(busyJson(orgId = "org_other")))
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleBusy(busyJson(from = OTHER_DID)))
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleBusy(busyJson(recipient = OTHER_DID)))
        assertEquals(WhistleInboundResult.Unchanged, repository.handleWhistleBusy("not json"))

        assertEquals(0L, pendingRecord(nonce).optLong("busy_until_at", 0L))
    }

    @Test
    fun `a busy answer for a whistle that is no longer pending is ignored`() = runTest {
        val nonce = givenConfirmedOpen()
        whenever(conversationDao.getConversationById(any())).thenReturn(pendingEntity(status = ConversationStatus.ACTIVE))

        repository.handleWhistleBusy(busyJson())

        assertEquals(0L, pendingRecord(nonce).optLong("busy_until_at", 0L))
    }

    @Test
    fun `a busy answer is rethrown when the store cannot be read, so the journal keeps it`() = runTest {
        whenever(naviaRepository.getSecureData(any(), any())).thenReturn(Result.Error(AppError.DatabaseError("store")))

        assertThrows(Exception::class.java) { runBlocking { repository.handleWhistleBusy(busyJson(nonce = NONCE)) } }
    }

    @Test
    fun `no busy wait is reported for a whistle that was not answered busy`() = runTest {
        openAndLinkUp()

        assertEquals(null, repository.busyRetryAt(capturedConversation().id).first())
    }

    // only a per-thread DID can close a thread

    @Test
    fun `should close nothing when a close arrives from the shared opener DID`() = runTest {
        // Given two whistles to the same organisation, both still PENDING and therefore both
        // carrying that organisation's public opener DID as their participant
        val first = pendingEntity(conversationId = CONVERSATION_ID, whistleDid = WHISTLE_DID)
        val second = pendingEntity(conversationId = SECOND_CONVERSATION_ID, whistleDid = SECOND_WHISTLE_DID)
        whenever(conversationDao.findWhistleConversationCandidates(OPENER_DID)).thenReturn(listOf(first, second))
        // The routing query excludes PENDING whistles, which is what makes this safe.
        whenever(conversationDao.findPeerConversationCandidates(OPENER_DID)).thenReturn(emptyList())

        // When a close from the opener DID, with a well-formed body, names a whistle that is not
        // either of them
        repository.handleWhistleClose(openerCloseJson(note = "Closing your report.").replace(WHISTLE_DID, "did:peer:2.Ez6LSstranger"))

        // Then neither whistle is closed - a DID anyone can look up must not be able to shut a
        // conversation, and with two pending it could not even name which one
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should close nothing when a close names a whistle that is still pending`() = runTest {
        // Given a close whose sender resolves only to a PENDING whistle
        whenever(conversationDao.findPeerConversationCandidates(THREAD_DID)).thenReturn(emptyList())
        whenever(conversationDao.findWhistleConversationCandidates(THREAD_DID))
            .thenReturn(listOf(pendingEntity(peerDid = THREAD_DID, status = ConversationStatus.PENDING)))

        // When
        repository.handleWhistleClose(closeJson())

        // Then
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should ignore a close from a DID that belongs to a direct conversation`() = runTest {
        // Given a contact's pairwise DID, which the routing query does match
        val directRow = ConversationMapper.toEntity(
            Conversation(
                id = "direct-1",
                name = null,
                participants = listOf(
                    Participant("did:peer:2.Ez6LSmine", "", null, ParticipantRole.MEMBER, 0L, true),
                    Participant(THREAD_DID, "Ana", null, ParticipantRole.MEMBER, 0L, false),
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
        whenever(conversationDao.findPeerConversationCandidates(THREAD_DID)).thenReturn(listOf(directRow))

        // When
        repository.handleWhistleClose(closeJson())

        // Then a contact cannot close a chat by sending a whistle message into it
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    // sweeping and listing receive DIDs

    @Test
    fun `should sweep expired pending whistles when an accept arrives`() = runTest {
        // Given an index holding one record older than the seven-day TTL
        givenPendingIndex(EXPIRED_NONCE to 0L)

        // When
        repository.handleWhistleAccept(acceptJson(nonce = "unknown-nonce"))

        // Then the sweep does not wait for the user to open another whistle: each record holds a
        // pairwise DID, and a source may open exactly one whistle ever
        verify(naviaRepository).removeSecureData("pending_whistles", EXPIRED_NONCE)
    }

    @Test
    fun `should sweep expired pending whistles when a close arrives`() = runTest {
        // Given
        givenPendingIndex(EXPIRED_NONCE to 0L)

        // When
        repository.handleWhistleClose(closeJson())

        // Then
        verify(naviaRepository).removeSecureData("pending_whistles", EXPIRED_NONCE)
    }

    @Test
    fun `should link every whistle that is not closed and leave out a closed one`() = runTest {
        // Given one active and one closed whistle
        whenever(conversationDao.getConversationsByType(ConversationType.WHISTLE.name)).thenReturn(
            listOf(
                pendingEntity(whistleDid = WHISTLE_DID, status = ConversationStatus.ACTIVE),
                pendingEntity(
                    conversationId = SECOND_CONVERSATION_ID,
                    whistleDid = SECOND_WHISTLE_DID,
                    status = ConversationStatus.CLOSED,
                ),
            ),
        )

        // When
        val linked = repository.linkedWhistles()

        // Then only the live one needs its link; nothing more will ever arrive on the closed one
        assertEquals(listOf(LinkedWhistle(WHISTLE_DID, CONVERSATION_ID)), linked)
    }

    @Test
    fun `should link a whistle that is still waiting for its accept`() = runTest {
        // Given a pending record and its conversation
        givenPendingIndex(NONCE to System.currentTimeMillis())
        givenPending()
        whenever(conversationDao.getConversationsByType(ConversationType.WHISTLE.name))
            .thenReturn(listOf(pendingEntity(whistleDid = WHISTLE_DID)))

        // When
        val linked = repository.linkedWhistles()

        // Then this is the window where losing the link costs the most: the accept would never arrive
        assertEquals(listOf(LinkedWhistle(WHISTLE_DID, CONVERSATION_ID)), linked)
    }

    @Test
    fun `should link a whistle closed while pending for as long as its accept is awaited`() = runTest {
        givenPendingIndex(NONCE to System.currentTimeMillis())
        givenPending(status = ConversationStatus.CLOSED)
        whenever(conversationDao.getConversationsByType(ConversationType.WHISTLE.name))
            .thenReturn(listOf(pendingEntity(whistleDid = WHISTLE_DID, status = ConversationStatus.CLOSED)))

        assertEquals(listOf(LinkedWhistle(WHISTLE_DID, CONVERSATION_ID)), repository.linkedWhistles())
    }

    @Test
    fun `should not link a pending whistle whose record has expired`() = runTest {
        // Given a pending conversation and no record
        whenever(conversationDao.getConversationsByType(ConversationType.WHISTLE.name))
            .thenReturn(listOf(pendingEntity(whistleDid = WHISTLE_DID)))

        assertTrue(repository.linkedWhistles().isEmpty())
    }

    @Test
    fun `should sweep expired pending whistles before listing the links`() = runTest {
        // Given an index holding one live and one expired record
        givenPendingIndex(NONCE to System.currentTimeMillis(), EXPIRED_NONCE to 0L)
        givenPending()

        // When
        repository.linkedWhistles()

        // Then the expired record is gone
        verify(naviaRepository).removeSecureData("pending_whistles", EXPIRED_NONCE)
        verify(naviaRepository, never()).removeSecureData("pending_whistles", NONCE)
    }

    @Test
    fun `should link nothing when there are no whistles`() = runTest {
        assertTrue(repository.linkedWhistles().isEmpty())
    }

    // the pending index is a shared record

    @Test
    fun `should keep a newly stored nonce when a sweep runs at the same time`() {
        // Given a store that holds the *first* index read open until told to continue. That one
        // suspension pins the exact losing order: a sweep reads the list, a store appends to it,
        // and then the sweep writes back the list it computed before that nonce existed.
        //
        // Run on real threads with `runBlocking` rather than `runTest`: a mocked store never
        // suspends and virtual time never truly interleaves, so on the test dispatcher the two
        // coroutines run start-to-finish one after the other and this race cannot occur at all.
        val navia = SuspendingNaviaStore(initialIndex = indexPayload(EXPIRED_NONCE to 0L))
        val repository = repositoryWith(navia)

        runBlocking(Dispatchers.Default) {
            // The accept sweeps; it parks inside its index read.
            val sweeping = launch { repository.handleWhistleAccept(acceptJson(nonce = "unrelated-nonce")) }
            navia.firstReadStarted.await()

            // Meanwhile the open stores its nonce and adds it to the index.
            val opening = launch { repository.openWhistle(ORG_ID, OPENER_DID, FIRST_MESSAGE) }

            // Long enough for the open to finish when nothing is holding it back; when the mutex
            // is doing its job the open is still waiting on the lock here, which is the point.
            delay(300)
            navia.releaseFirstRead()

            opening.join()
            sweeping.join()
        }

        // Then the expired record is gone and the stored nonce survived. A lost nonce is an accept
        // that can never be matched: the whistle stays PENDING forever with nothing to retry.
        val nonces = noncesIn(navia.index())
        val stored = navia.storedNonces().single()
        assertFalse("The expired nonce was not swept", nonces.contains(EXPIRED_NONCE))
        assertTrue("The newly stored nonce was lost", nonces.contains(stored))
    }

    // the pending record's own DIDs are never a thread DID

    @Test
    fun `should drop an accept whose thread DID is the whistle DID or the public opener DID`() = runTest {
        // The source would otherwise become its own correspondent, and rebinding onto the opener DID every
        // whistle to this organisation shares would undo the entire point of the rebind
        listOf(WHISTLE_DID, OPENER_DID).forEach { threadDid ->
            givenPending()

            repository.handleWhistleAccept(acceptJson(threadDid = threadDid))

            verify(conversationDao, never()).updateParticipants(any(), any())
            verify(conversationDao, never()).updateStatus(any(), any())
        }
    }

    // 2.0 accept: sender, thread DID, queue

    @Test
    fun `should drop an accept from a DID other than the pending opener DID`() = runTest {
        // Given a pending whistle opened to OPENER_DID
        givenPending()

        // When somebody who learned the whistle DID and the nonce accepts from their own DID
        val result = repository.handleWhistleAccept(acceptJson(from = OTHER_DID))

        // Then nothing is rebound and nothing is sent
        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageRepository, never()).flushWhistleQueue(any(), any())
    }

    @Test
    fun `should drop an accept that names no thread DID`() = runTest {
        givenPending()

        repository.handleWhistleAccept(acceptJson(threadDid = null))

        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageRepository, never()).flushWhistleQueue(any(), any())
    }

    @Test
    fun `should drop an accept whose thread DID is not a well-formed peer DID 2`() = runTest {
        givenPending()
        val tooLong = "did:peer:2.Ez6LS" + "a".repeat(2_048)

        for (bad in listOf("did:key:z6Mkabc", "did:peer:0z6Mkabc", "did:peer:2", "did:peer:2.Xz6LSabc", "did:peer:2.Ez6LS0OIl", "did:peer:2.Ez6LSabc xyz", tooLong)) {
            repository.handleWhistleAccept(acceptJson(threadDid = bad))
        }

        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageRepository, never()).flushWhistleQueue(any(), any())
    }

    @Test
    fun `should bind the body thread DID and flush the queue after activating`() = runTest {
        // Given
        givenPending()

        // When
        repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))

        // Then the rebind and the status come first, then the queue leaves for that thread DID
        val order = inOrder(conversationDao, messageRepository)
        order.verify(conversationDao).updateParticipants(eq(CONVERSATION_ID), any())
        order.verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.ACTIVE.name)
        order.verify(messageRepository).flushWhistleQueue(CONVERSATION_ID)
        // The auto reply is stored from the thread DID, not the opener DID
        assertEquals(THREAD_DID, capturedMessages().single().senderId)
    }

    @Test
    fun `should not flush for an accept that was dropped`() = runTest {
        // Given an accept whose sender is not the opener DID
        givenPending()

        // When
        repository.handleWhistleAccept(acceptJson(from = OTHER_DID))

        // Then
        verify(messageRepository, never()).flushWhistleQueue(any(), any())
    }

    @Test
    fun `should flush the queue for a redelivered accept of an active whistle, then delete the record`() = runTest {
        // Given a whistle the first delivery activated and rebound, then died before its flush, so
        // the pending record is still on file
        givenPending(status = ConversationStatus.ACTIVE)

        // When the accept comes again
        val result = repository.handleWhistleAccept(acceptJson())

        // Then the queue leaves for the thread DID before the record goes, and nothing else changed
        val order = inOrder(messageRepository, naviaRepository)
        order.verify(messageRepository).flushWhistleQueue(CONVERSATION_ID)
        order.verify(naviaRepository).removeSecureData("pending_whistles", NONCE)
        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should store the auto reply of a redelivered accept the first delivery died before storing, once`() = runTest {
        // Given an active whistle whose first delivery committed and flushed, then died before the auto reply
        givenPending(status = ConversationStatus.ACTIVE)

        // When the accept comes again
        val result = repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))

        // Then the reply is stored as the first delivery would have, and is new to the user
        val stored = capturedMessages().single()
        assertEquals(AUTO_REPLY_ID, stored.id)
        assertEquals(AUTO_REPLY_ID, stored.wireId)
        assertEquals(AUTO_REPLY, stored.content)
        assertEquals(THREAD_DID, stored.senderId)
        assertEquals(MessageStatus.DELIVERED.name, stored.status)
        assertEquals(WhistleInboundResult.Applied(isMuted = false, isHidden = false), result)
        verify(naviaRepository).removeSecureData("pending_whistles", NONCE)
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should store no second auto reply for a redelivered accept whose reply is on file`() = runTest {
        givenPending(status = ConversationStatus.ACTIVE)
        whenever(messageDao.findBySenderAndWireId(any(), eq(AUTO_REPLY_ID))).thenReturn(mock())

        repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))

        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should store no second auto reply for a second accept under a new id whose reply is on file`() = runTest {
        // Given an active whistle whose first accept stored the reply, and a record that outlived it
        givenPending(status = ConversationStatus.ACTIVE)
        whenever(messageDao.findBySenderAndWireId(any(), eq(AUTO_REPLY_ID))).thenReturn(mock())

        // When the gateway's resend arrives: the same nonce and thread DID, a new message id
        val result = repository.handleWhistleAccept(acceptJson(id = "resent-accept-message-id", autoReply = AUTO_REPLY))

        // Then the reply is not stored again, and the source is told nothing
        verify(messageDao, never()).insertNewMessage(any())
        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(naviaRepository).removeSecureData("pending_whistles", NONCE)
    }

    @Test
    fun `should store the auto reply once for two accepts under different ids`() = runTest {
        // Given a pending whistle; the first accept activates it and stores the reply
        givenPending()
        repository.handleWhistleAccept(acceptJson(autoReply = AUTO_REPLY))
        val first = capturedMessages().single()

        // When the second accept finds the whistle active with the first reply on file
        givenPending(status = ConversationStatus.ACTIVE)
        whenever(messageDao.findBySenderAndWireId(any(), eq(first.wireId))).thenReturn(first)
        repository.handleWhistleAccept(acceptJson(id = "resent-accept-message-id", autoReply = AUTO_REPLY))

        // Then still the one reply
        assertEquals(1, capturedMessages().size)
    }

    @Test
    fun `a queue that cannot be flushed on a redelivered accept still deletes the record`() = runTest {
        // Given the same state, and a flush that fails
        givenPending(status = ConversationStatus.ACTIVE)
        doThrow(IllegalStateException("pack failed")).whenever(messageRepository).flushWhistleQueue(any(), any())

        // When
        val result = repository.handleWhistleAccept(acceptJson())

        // Then the rows are left to the outbox, as on the first delivery
        verify(naviaRepository).removeSecureData("pending_whistles", NONCE)
        assertEquals(WhistleInboundResult.Unchanged, result)
    }

    @Test
    fun `should drop an accept naming the mediator's own DIDs as the thread DID`() = runTest {
        givenPending()
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn("did:peer:2.Ez6LSserver")

        repository.handleWhistleAccept(acceptJson(threadDid = com.nyx.nyxchat.BuildConfig.FIXED_MEDIATOR_DID))
        repository.handleWhistleAccept(acceptJson(threadDid = "did:peer:2.Ez6LSserver"))

        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageRepository, never()).flushWhistleQueue(any(), any())
    }

    // The 1.0 accept is ignored by type in IncomingWhistleMessageHandlerTest: the repository
    // takes whatever the handler routes to it and does not look at the type.

    @Test
    fun `should close locally and send nothing when the source closes a pending whistle`() = runTest {
        // Given a PENDING whistle
        val pending = pendingEntity()
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(pending)

        // When
        val result = repository.closeWhistle(CONVERSATION_ID, WhistleCloseReason.SOURCE_LEFT)

        // Then nothing is packed to the opener DID, the record stays for the accept to find
        assertTrue(result is Result.Success)
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
        assertTrue(wire.sent.isEmpty())
        verify(naviaRepository, never()).removeSecureData(any(), any())
    }

    @Test
    fun `should tell the thread about a local close when the accept arrives late`() = runTest {
        // Given a whistle the source closed while PENDING
        givenPending(status = ConversationStatus.CLOSED)

        // When a valid accept arrives
        repository.handleWhistleAccept(acceptJson())

        // Then the close goes from the whistle DID to the thread DID, and the whistle stays closed
        val envelope = JSONObject(capturedPackedEnvelope())
        assertEquals("https://didcomm.org/navia-whistle/1.0/close", envelope.getString("type"))
        assertEquals(WHISTLE_DID, envelope.getString("from"))
        assertEquals(THREAD_DID, envelope.getJSONArray("to").getString(0))
        assertEquals(1, wire.sent.size)
        verify(conversationDao, never()).updateStatus(any(), any())
        verify(conversationDao, never()).updateParticipants(any(), any())
        verify(messageRepository, never()).flushWhistleQueue(any(), any())
        verify(naviaRepository).removeSecureData(eq("pending_whistles"), eq(NONCE))
        assertEquals(listOf(WHISTLE_DID), wire.retired)
    }

    @Test
    fun `should send nothing for a late accept of a whistle that was closed by the organisation`() = runTest {
        // Given a closed whistle with no pending record: the organisation's close removed it
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(pendingEntity(status = ConversationStatus.CLOSED))

        repository.handleWhistleAccept(acceptJson())

        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `should honor a close from the opener DID after an earlier whistle to the organisation closed while pending`() = runTest {
        // Given an older whistle, CLOSED, whose participant is still the opener DID, so the routing
        // query matches it for the opener DID
        val older = pendingEntity(conversationId = SECOND_CONVERSATION_ID, whistleDid = SECOND_WHISTLE_DID, status = ConversationStatus.CLOSED)
        whenever(conversationDao.findPeerConversationCandidates(OPENER_DID)).thenReturn(listOf(older))
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(pendingEntity()))

        // When the gateway closes the newer, pending one from the opener DID
        repository.handleWhistleClose(openerCloseJson())

        // Then it is closed
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
    }

    @Test
    fun `should delete the pending record of a whistle the opener DID closed`() = runTest {
        // Given a pending record for it
        givenPending()
        givenPendingIndex(NONCE to System.currentTimeMillis())
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(pendingEntity()))

        // When
        repository.handleWhistleClose(openerCloseJson())

        // Then its DID is not re-advertised after the closing advertise
        verify(naviaRepository).removeSecureData(eq("pending_whistles"), eq(NONCE))
    }

    @Test
    fun `should not let an accept reopen a closed whistle`() = runTest {
        givenPending(status = ConversationStatus.CLOSED)

        repository.handleWhistleAccept(acceptJson())

        verify(conversationDao, never()).updateStatus(any(), any())
        verify(conversationDao, never()).updateParticipants(any(), any())
    }

    // close from the opener DID (F.1)

    @Test
    fun `should close a pending whistle on a close from its opener DID`() = runTest {
        // Given a PENDING whistle still bound to the opener DID
        val pending = pendingEntity()
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(pending))

        // When the opener DID names this whistle by `to` and by organisation
        val result = repository.handleWhistleClose(openerCloseJson(note = CLOSE_NOTE))

        // Then it is closed, the closing advertise goes out, and the note is stored as the organisation's
        assertTrue(result is WhistleInboundResult.Applied)
        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
        assertEquals(listOf(WHISTLE_DID), wire.retired)
        assertEquals(CLOSE_NOTE, capturedMessages().single().content)
    }

    @Test
    fun `should close an active whistle on a close from the directory opener DID naming its thread`() = runTest {
        val active = pendingEntity(peerDid = THREAD_DID, status = ConversationStatus.ACTIVE)
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(active))

        repository.handleWhistleClose(openerCloseJson())

        verify(conversationDao).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
    }

    @Test
    fun `should check the sender of a close on an active whistle against the cached directory, with no request`() = runTest {
        val active = pendingEntity(peerDid = THREAD_DID, status = ConversationStatus.ACTIVE)
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(active))

        repository.handleWhistleClose(openerCloseJson())
        repository.handleWhistleClose(openerCloseJson(from = OTHER_DID))

        verify(orgDirectoryRepository, never()).getOrganization(any())
        verify(orgDirectoryRepository, never()).refresh(any())
        verify(conversationDao, times(1)).updateStatus(CONVERSATION_ID, ConversationStatus.CLOSED.name)
    }

    @Test
    fun `should drop a close on an active whistle when no verified directory is cached, and still make no request`() = runTest {
        whenever(orgDirectoryRepository.observeDirectory()).thenReturn(flowOf(null))
        val active = pendingEntity(peerDid = THREAD_DID, status = ConversationStatus.ACTIVE)
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(active))

        repository.handleWhistleClose(openerCloseJson())

        verify(orgDirectoryRepository, never()).getOrganization(any())
        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should ignore a close from a DID that is not the opener of that whistle`() = runTest {
        val pending = pendingEntity()
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(pending))
        val active = pendingEntity(conversationId = SECOND_CONVERSATION_ID, whistleDid = SECOND_WHISTLE_DID, peerDid = THREAD_DID, status = ConversationStatus.ACTIVE)
        whenever(conversationDao.findWhistleConversationCandidates(SECOND_WHISTLE_DID)).thenReturn(listOf(active))

        // A pending whistle: the sender is not the DID the open went to
        repository.handleWhistleClose(openerCloseJson(from = OTHER_DID))
        // An active whistle: the sender is not the directory's DID for the organisation
        repository.handleWhistleClose(openerCloseJson(from = OTHER_DID).replace(WHISTLE_DID, SECOND_WHISTLE_DID))

        verify(conversationDao, never()).updateStatus(any(), any())
        verify(messageDao, never()).insertNewMessage(any())
    }

    @Test
    fun `should ignore an opener close with a wrong organisation, a missing or foreign thread DID, or a closed whistle`() = runTest {
        val pending = pendingEntity()
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(pending))
        val active = pendingEntity(conversationId = SECOND_CONVERSATION_ID, whistleDid = SECOND_WHISTLE_DID, peerDid = THREAD_DID, status = ConversationStatus.ACTIVE)
        whenever(conversationDao.findWhistleConversationCandidates(SECOND_WHISTLE_DID)).thenReturn(listOf(active))

        repository.handleWhistleClose(openerCloseJson(orgId = "org_other"))
        repository.handleWhistleClose(openerCloseJson(orgId = null))
        repository.handleWhistleClose(openerCloseJson(threadDid = null))
        repository.handleWhistleClose(openerCloseJson(threadDid = "did:key:z6Mkabc"))
        // An active whistle bound to THREAD_DID, closed by a frame naming another thread
        repository.handleWhistleClose(openerCloseJson(threadDid = "did:peer:2.Ez6LSother").replace(WHISTLE_DID, SECOND_WHISTLE_DID))

        verify(conversationDao, never()).updateStatus(any(), any())
    }

    @Test
    fun `should ignore an opener close for a whistle that is already closed`() = runTest {
        val closed = pendingEntity(status = ConversationStatus.CLOSED)
        whenever(conversationDao.findWhistleConversationCandidates(WHISTLE_DID)).thenReturn(listOf(closed))

        val result = repository.handleWhistleClose(openerCloseJson())

        assertEquals(WhistleInboundResult.Unchanged, result)
        verify(conversationDao, never()).updateStatus(any(), any())
        assertTrue(wire.retired.isEmpty())
    }

    // two whistles to one organisation

    @Test
    fun `should keep two whistles to the same organisation in separate conversations`() = runTest {
        // Given two opens to the same organisation, each minting its own DID
        whenever(naviaRepository.generateWhistleDID(any(), any()))
            .thenReturn(Result.Success(WHISTLE_DID))
            .thenReturn(Result.Success(SECOND_WHISTLE_DID))

        // When
        val first = repository.openWhistle(ORG_ID, OPENER_DID, "First report")
        val second = repository.openWhistle(ORG_ID, OPENER_DID, "Second, unrelated report")

        // Then two conversations, two whistle DIDs, two nonces — nothing links them for the
        // organisation, and nothing collapses them locally
        val conversations = capturedConversations()
        assertEquals(2, conversations.size)
        assertTrue((first as Result.Success).data != (second as Result.Success).data)
        assertEquals(
            listOf(WHISTLE_DID, SECOND_WHISTLE_DID),
            conversations.map { it.participants.single { participant -> participant.isCurrentUser }.userId },
        )

        val nonces = capturedStoredNonces()
        assertEquals(2, nonces.toSet().size)

        // Both share the organisation's public opener DID until each is accepted, which is exactly
        // why the accept is matched on the nonce and never on that DID.
        assertEquals(
            listOf(OPENER_DID, OPENER_DID),
            conversations.map { it.participants.single { participant -> !participant.isCurrentUser }.userId },
        )
    }

    @Test
    fun `should rebind only the whistle the accept names when two are pending`() = runTest {
        // Given two pending whistles to the same organisation, and an accept for the second
        givenPending(nonce = SECOND_NONCE, whistleDid = SECOND_WHISTLE_DID, conversationId = SECOND_CONVERSATION_ID)

        // When
        repository.handleWhistleAccept(
            acceptJson(nonce = SECOND_NONCE, recipient = SECOND_WHISTLE_DID),
        )

        // Then
        verify(conversationDao).updateStatus(SECOND_CONVERSATION_ID, ConversationStatus.ACTIVE.name)
        verify(conversationDao, never()).updateStatus(eq(CONVERSATION_ID), any())
    }

    /**
     * A minimal in-memory stand-in for the Navia secure store that suspends on every read.
     *
     * Mockito answers return without ever suspending, so two coroutines driving a mocked store on
     * `runTest`'s single dispatcher can only run sequentially. Yielding inside the read puts a real
     * suspension point exactly where the production code awaits I/O, which is what lets a
     * concurrency test observe an interleaving at all.
     */
    private class SuspendingNaviaStore(initialIndex: String) : NaviaRepository {
        private val values = java.util.concurrent.ConcurrentHashMap(mapOf("__pending_index" to initialIndex))
        private val packedMessages = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val indexReads = java.util.concurrent.atomic.AtomicInteger()
        private val firstReadReleased = CompletableDeferred<Unit>()

        /** Completes once the first index read has parked. */
        val firstReadStarted = CompletableDeferred<Unit>()

        /** Lets the parked first index read return. */
        fun releaseFirstRead() {
            firstReadReleased.complete(Unit)
        }

        fun index(): String = values.getValue("__pending_index")

        fun packed(): List<String> = packedMessages.toList()

        /** The nonces pending records are stored under. */
        fun storedNonces(): Set<String> = values.keys - "__pending_index"

        override suspend fun getSecureData(category: String, key: String): Result<String?> {
            // Snapshot first, park second. That order is the whole point: a slow read returns the
            // value as it was when the read began, not as it is when the result arrives - which is
            // exactly how a read-modify-write goes stale against real storage.
            val snapshot = values[key]
            if (key == "__pending_index" && indexReads.incrementAndGet() == 1) {
                firstReadStarted.complete(Unit)
                firstReadReleased.await()
            }
            return Result.Success(snapshot)
        }

        override suspend fun storeSecureData(category: String, key: String, value: String): Result<Unit> {
            values[key] = value
            return Result.Success(Unit)
        }

        override suspend fun updateSecureData(category: String, key: String, value: String): Result<Unit> {
            values[key] = value
            return Result.Success(Unit)
        }

        override suspend fun removeSecureData(category: String, key: String): Result<Unit> {
            values.remove(key)
            return Result.Success(Unit)
        }

        override suspend fun generateDID(serviceEndpoint: String, routingKeys: List<String>): Result<String> = Result.Success(WHISTLE_DID)

        override suspend fun generateWhistleDID(serviceEndpoint: String, routingKeys: List<String>): Result<String> = Result.Success(WHISTLE_DID)

        override suspend fun packRouted(message: String, senderDID: String, recipientDID: String): Result<RoutedFrame> {
            packedMessages += message
            return Result.Success(routed(PACKED))
        }

        override suspend fun mintRatchetBundle(did: String): Result<PeerBundle> = Result.Success(TEST_PEER_BUNDLE)

        override suspend fun startRatchetSession(ourDid: String, peerDid: String, bundle: PeerBundle): Result<Unit> = Result.Success(Unit)

        override suspend fun rebindRatchetPeer(ourDid: String, oldPeerDid: String, newPeerDid: String, bundle: PeerBundle, alongside: suspend () -> Unit): Result<Unit> = Result.Success(Unit)

        override suspend fun oweRatchetResend(ourDid: String, peerDid: String) = Unit

        override suspend fun ratchetPeersAdded(ourGroupDid: String, memberDids: List<String>) = Unit

        override suspend fun ratchetPeersRemoved(ourGroupDid: String, memberDids: List<String>) = Unit

        override suspend fun initialize() = Unit

        override suspend fun isInitialized(): Boolean = true

        override suspend fun close() = Unit
    }

    /** The repository under test, wired to a different Navia store. */
    private fun repositoryWith(
        navia: NaviaRepository,
        mediatorOrigin: MediatorOriginConfig = MediatorOriginConfig("https://mediator.example.org"),
    ) = WhistleRepositoryImpl(
        orgDirectoryRepository = orgDirectoryRepository,
        naviaRepository = navia,
        whistleWire = wire,
        messageRepository = messageRepository,
        conversationDao = conversationDao,
        messageDao = messageDao,
        groupMemberDao = groupMemberDao,
        userRepository = userRepository,
        whistleAttachments = whistleAttachments,
        mediatorOrigin = mediatorOrigin,
        mediatorDidRepository = mediatorDidRepository,
        ratchetSessions = dagger.Lazy { ratchetSessions },
        retries = dagger.Lazy { MailboxRetries { } },
    )

    private fun cachedDirectory() = OrgDirectory(version = 1L, generatedAt = "2026-11-26T00:00:00Z", expiresAt = 1_798_243_200_000L, orgs = listOf(organization()), keyId = "key-1")

    private fun organization(active: Boolean = true) = Organization(
        id = ORG_ID,
        name = ORG_NAME,
        description = "Investigations desk.",
        kind = "media",
        topics = emptyList(),
        did = OPENER_DID,
        logoUrl = LOGO_URL,
        website = null,
        verified = true,
        verification = null,
        languages = listOf("en", "sr"),
        countries = emptyList(),
        responseTimeHint = null,
        active = active,
        policyUrl = null,
        retentionDays = 90,
    )

    private fun user(displayName: String) = testUser(displayName)

    private fun pendingEntity(
        conversationId: String = CONVERSATION_ID,
        whistleDid: String = WHISTLE_DID,
        peerDid: String = OPENER_DID,
        status: ConversationStatus = ConversationStatus.PENDING,
        isMuted: Boolean = false,
        isHidden: Boolean = false,
    ) = ConversationMapper.toEntity(
        Conversation(
            id = conversationId,
            name = ORG_NAME,
            participants = listOf(
                Participant(whistleDid, "", null, ParticipantRole.MEMBER, 0L, true),
                Participant(peerDid, ORG_NAME, LOGO_URL, ParticipantRole.MEMBER, 0L, false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            mutedUntil = if (isMuted) Long.MAX_VALUE else null,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.WHISTLE,
            status = status,
            avatarUrl = LOGO_URL,
            orgId = ORG_ID,
            isHidden = isHidden,
        ),
    )

    /** A pending whistle waiting for its accept: the secure record plus the local conversation. */
    private suspend fun givenPending(
        nonce: String = NONCE,
        whistleDid: String = WHISTLE_DID,
        conversationId: String = CONVERSATION_ID,
        status: ConversationStatus = ConversationStatus.PENDING,
        isMuted: Boolean = false,
        isHidden: Boolean = false,
    ) {
        val record = JSONObject().apply {
            put("whistle_did", whistleDid)
            put("org_id", ORG_ID)
            put("opener_did", OPENER_DID)
            put("nonce", nonce)
            put("conversation_id", conversationId)
            put("created_at", 0L)
        }.toString()
        whenever(naviaRepository.getSecureData("pending_whistles", nonce)).thenReturn(Result.Success(record))
        whenever(conversationDao.getConversationById(conversationId))
            .thenReturn(pendingEntity(conversationId = conversationId, whistleDid = whistleDid, status = status, isMuted = isMuted, isHidden = isHidden))
    }

    /**
     * An accepted whistle: the organisation participant already carries the per-thread DID.
     *
     * Stubbed on `findPeerConversationCandidates` because that is the query a close resolves
     * through - the same one ordinary message routing uses, which is what keeps a PENDING whistle
     * (still on the shared opener DID) unreachable by a close.
     */
    private suspend fun givenActiveThread(
        status: ConversationStatus = ConversationStatus.ACTIVE,
        isMuted: Boolean = false,
        isHidden: Boolean = false,
    ) {
        val entity = pendingEntity(peerDid = THREAD_DID, status = status, isMuted = isMuted, isHidden = isHidden)
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity)
        whenever(conversationDao.findPeerConversationCandidates(THREAD_DID)).thenReturn(listOf(entity))
        whenever(conversationDao.findWhistleConversationCandidates(THREAD_DID)).thenReturn(listOf(entity))
    }

    /** A stored reply of the thread that carries [quote]. */
    private fun quotingRow(id: String, quote: ReplyTo) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = CONVERSATION_ID,
        senderId = WHISTLE_DID,
        content = "a reply",
        timestamp = 1L,
        status = MessageStatus.SENT.name,
        type = "TEXT",
        replyToMessageId = quote.id,
        replyQuote = ReplyToCodec.encode(quote),
    )

    /**
     * The organisation's `thread-rebind` as the inbound pipeline hands it to the handlers: the inner
     * message of a ratchet frame, whose body arrived as JSON text and is read back as an object, with
     * the channel the pipeline wrote. A null argument leaves that member out.
     */
    private fun rebindJson(
        from: String? = THREAD_DID,
        to: String? = WHISTLE_DID,
        threadDid: String? = NEW_THREAD_DID,
        withBundle: Boolean = true,
        bundle: JSONObject = TEST_PEER_BUNDLE.encoded(),
        channel: String? = InboundChannel.RATCHET,
        body: Any? = JSONObject().apply {
            threadDid?.let { put("thread_did", it) }
            if (withBundle) put("rk", bundle)
        },
        extraBodyMember: Boolean = false,
    ): String = JSONObject().apply {
        put("id", REBIND_ID)
        put("type", "https://didcomm.org/navia-whistle/2.0/thread-rebind")
        from?.let { put("from", it) }
        to?.let { put("to", org.json.JSONArray().put(it)) }
        channel?.let { put(InboundChannel.FIELD_CHANNEL, it) }
        body?.let { put("body", if (extraBodyMember && it is JSONObject) it.put("future_member", 7) else it) }
    }.toString()

    private fun acceptJson(
        nonce: String = NONCE,
        orgId: String = ORG_ID,
        recipient: String = WHISTLE_DID,
        autoReply: String? = null,
        from: String = OPENER_DID,
        threadDid: String? = THREAD_DID,
        id: String = ACCEPT_ID,
        attachments: Boolean = false,
        type: String = "https://didcomm.org/navia-whistle/2.0/accept",
        withBundle: Boolean = true,
        withoutKem: Boolean = false,
    ): String = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("from", from)
        put("to", org.json.JSONArray().put(recipient))
        put(
            "body",
            JSONObject().apply {
                put("org_id", orgId)
                put("nonce", nonce)
                put("thread_id", "wh_01J")
                threadDid?.let { put("thread_did", it) }
                if (withBundle) put("rk", TEST_PEER_BUNDLE.encoded().also { if (withoutKem) it.remove("kem") })
                put("org_name", ORG_NAME)
                autoReply?.let { put("auto_reply", it) }
                if (attachments) {
                    put("features", org.json.JSONArray().put("attachments/1"))
                    put(
                        "attachments",
                        JSONObject()
                            .put("send", org.json.JSONArray().put("image"))
                            .put("receive", org.json.JSONArray().put("image").put("voice").put("file"))
                            .put("max_bytes", 104_857_600L),
                    )
                }
            },
        )
    }.toString()

    /** Stubs the pending-whistle index with [entries] (nonce to createdAt). */
    /** The stored form of the pending-whistle index. */
    private fun indexPayload(vararg entries: Pair<String, Long>): String = JSONObject().apply {
        put(
            "entries",
            org.json.JSONArray().apply {
                entries.forEach { (nonce, createdAt) ->
                    put(
                        JSONObject().apply {
                            put("nonce", nonce)
                            put("created_at", createdAt)
                        },
                    )
                }
            },
        )
    }.toString()

    /** The nonces an index payload names. */
    private fun noncesIn(payload: String): Set<String> {
        val array = JSONObject(payload).getJSONArray("entries")
        return (0 until array.length()).map { array.getJSONObject(it).getString("nonce") }.toSet()
    }

    /** Stubs the pending-whistle index with [entries] (nonce to createdAt). */
    private suspend fun givenPendingIndex(vararg entries: Pair<String, Long>) {
        whenever(naviaRepository.getSecureData("pending_whistles", "__pending_index"))
            .thenReturn(Result.Success(indexPayload(*entries)))
    }

    private fun closeJson(
        note: String? = null,
        from: String = THREAD_DID,
        id: String = CLOSE_ID,
    ): String = JSONObject().apply {
        put("id", id)
        put("type", "https://didcomm.org/navia-whistle/1.0/close")
        put("from", from)
        put("to", org.json.JSONArray().put(WHISTLE_DID))
        put(
            "body",
            JSONObject().apply {
                put("thread_id", "wh_01J")
                put("reason", "resolved")
                note?.let { put("note", it) }
            },
        )
    }.toString()

    /** The close the gateway sends from the opener DID, `to` the whistle DID (F.1). */
    private fun openerCloseJson(
        from: String = OPENER_DID,
        orgId: String? = ORG_ID,
        threadDid: String? = THREAD_DID,
        note: String? = null,
        id: String = CLOSE_ID,
    ): String = JSONObject().apply {
        put("id", id)
        put("type", "https://didcomm.org/navia-whistle/1.0/close")
        put("from", from)
        put("to", org.json.JSONArray().put(WHISTLE_DID))
        put(
            "body",
            JSONObject().apply {
                orgId?.let { put("org_id", it) }
                threadDid?.let { put("thread_did", it) }
                put("reason", "resolved")
                note?.let { put("note", it) }
            },
        )
    }.toString()

    // capture helpers

    private suspend fun capturedConversation(): Conversation = capturedConversations().last()

    private suspend fun capturedConversations(): List<Conversation> {
        val captor = argumentCaptor<Conversation>()
        verify(messageRepository, org.mockito.kotlin.atLeastOnce()).createConversation(captor.capture())
        return captor.allValues
    }

    /** The envelope of the last frame sent through the whistle's link. */
    private fun capturedPackedEnvelope(): String = capturedPackedEnvelopes().last()

    private fun capturedPackedEnvelopes(): List<String> = wire.sent.map { it.envelope }

    private suspend fun capturedMessages(): List<MessageEntity> {
        val captor = argumentCaptor<MessageEntity>()
        verify(messageDao, org.mockito.kotlin.atLeastOnce()).insertNewMessage(captor.capture())
        return captor.allValues
    }

    /** The nonces the pending records were stored under, in order. */
    private suspend fun capturedStoredNonces(): List<String> {
        val captor = argumentCaptor<String>()
        verify(naviaRepository, org.mockito.kotlin.atLeastOnce()).storeSecureData(eq("pending_whistles"), captor.capture(), any())
        return captor.allValues.filter { it != "__pending_index" }
    }

    /** A `busy` answer as the gateway writes it (`docs/protocols/whistles.md`, "Handshake messages"). */
    private fun busyJson(
        nonce: String = capturedNonceOrDefault(),
        orgId: String = ORG_ID,
        from: String = OPENER_DID,
        recipient: String = WHISTLE_DID,
        retryAfter: Long? = 900L,
    ): String = JSONObject().apply {
        put("id", "busy-message-id")
        put("type", "https://didcomm.org/navia-whistle/2.0/busy")
        put("from", from)
        put("to", org.json.JSONArray().put(recipient))
        put(
            "body",
            JSONObject().apply {
                put("org_id", orgId)
                put("nonce", nonce)
                retryAfter?.let { put("retry_after_s", it) }
            },
        )
    }.toString()

    /** The nonce of the open the test made, or a fixed one when none was. */
    private fun capturedNonceOrDefault(): String = secureStore.keys.firstOrNull { it != "__pending_index" } ?: NONCE

    /** The nonce a pending record was stored under, for a path that fails before anything is packed. */
    private suspend fun capturedStoredNonce(): String {
        val captor = argumentCaptor<String>()
        verify(naviaRepository, org.mockito.kotlin.atLeastOnce()).storeSecureData(eq("pending_whistles"), captor.capture(), any())
        return captor.allValues.single { it != "__pending_index" }
    }

    /** The value written under [key] in the pending-whistle category. */
    private suspend fun capturedSecureWrite(key: String): String {
        val captor = argumentCaptor<String>()
        verify(naviaRepository, org.mockito.kotlin.atLeastOnce())
            .storeSecureData(eq("pending_whistles"), eq(key), captor.capture())
        return captor.lastValue
    }

    private companion object {
        const val ORG_ID = "org_demo_news"
        const val ORG_NAME = "Demo News"
        const val OPENER_DID = "did:peer:2.Ez6LSopener"
        const val LOGO_URL = "https://mediator.example.org/orgs/org_demo_news/logo.png"

        const val WHISTLE_DID = "did:peer:2.Ez6LSwhistle"
        const val SECOND_WHISTLE_DID = "did:peer:2.Ez6LSwhistle2"
        const val THREAD_DID = "did:peer:2.Ez6LSthread"
        const val NEW_THREAD_DID = "did:peer:2.Ez6LSthreadNew"
        const val QUOTED_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        const val OTHER_DID = "did:peer:2.Ez6LSother"

        const val CONVERSATION_ID = "conversation-1"
        const val SECOND_CONVERSATION_ID = "conversation-2"

        const val NONCE = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        const val SECOND_NONCE = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"

        const val ACCEPT_ID = "accept-message-id"
        const val AUTO_REPLY_ID = "whistle-auto-reply-$CONVERSATION_ID"
        const val CLOSE_ID = "close-message-id"
        const val REBIND_ID = "rebind-message-id"
        const val EXPIRED_NONCE = "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC"

        const val FIRST_MESSAGE = "There is something you should know."
        const val AUTO_REPLY = "Thanks - a journalist will read this within 2 working days."
        const val CLOSE_NOTE = "Thank you. We have what we need."
        const val PACKED = "packed-didcomm-envelope"

        /** Ids outside `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle": empty, 129 characters, whitespace, non-ASCII, U+0000, DEL. */
        val OUT_OF_RANGE_IDS = listOf("", "a".repeat(129), "has space", "ümlaut", "nul\u0000", "del\u007F")

        /** The id shape the app mints; `WireLimitsTest` pins that it fits the whistles protocol id limits. */
        val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    }
}
