package com.nyx.nyxchat.data.repository

import android.database.sqlite.SQLiteDatabaseLockedException
import android.util.Log
import androidx.room.Room
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.PendingInvitationDao
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.prekey.InviteKeyDirectory
import com.nyx.nyxchat.data.prekey.InviteSlotDirectory
import com.nyx.nyxchat.data.prekey.KeyResult
import com.nyx.nyxchat.data.prekey.SlotResult
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.control.KnownTagsBlob
import com.nyx.nyxchat.domain.devices.NewContactRings
import com.nyx.nyxchat.domain.invite.InviteCodeLimitException
import com.nyx.nyxchat.domain.invite.InviteKeyUnavailableException
import com.nyx.nyxchat.domain.invite.InviteSlotCodec
import com.nyx.nyxchat.domain.invite.WordCodeTestKit
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationRequest
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationResult
import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.usecase.ResumeUnconfirmedInviteAcceptsUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.pay.MemoryWallet
import com.nyx.nyxchat.domain.pay.PayEpoch
import com.nyx.nyxchat.domain.pay.ScriptedFunds
import com.nyx.nyxchat.domain.pay.engineOf
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.routed
import com.nyx.nyxchat.testUser
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import uniffi.navia_core.DidCommException

/**
 * Unit tests for [InviteRepositoryImpl]'s mediator handshake.
 *
 * Two contracts are pinned here:
 *  1. AUTH is not fire-and-forget. The scanner registers a fresh pairwise DID and must wait for
 *     the mediator's ACK before the INVITE goes out, otherwise the INVITE can reach the mediator
 *     before the reply path exists.
 *  2. `to` is serialized as a JSON array. A Kotlin list handed to org.json becomes the string
 *     `"[did:peer:…]"`, which makes the mediator fail the whole unpack with
 *     "Message is not a valid JWE, JWS or JWM" — it never sees a valid AUTH at all.
 *
 * The pairwise DIDs of unexpired offers are also pinned, since the reconnect re-advertise reads
 * them: expiry is checked on the index and on the record, and the listing writes nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class InviteRepositoryImplTest {

    private val webSocketRepository: WebSocketRepository = mock()
    private val settler: MainSocketSettler = mock()
    private val naviaRepository: NaviaRepository = mock()

    /** Only its `IfOpen` operations are stubbed: the resume of unconfirmed accepts uses nothing else. */
    private val naviaManager: NaviaManager = mock()
    private val messageRepository: MessageRepository = mock()

    /** The activation of a row whose code never left the screen, and its verification in one write. */
    private val contactVerification: ContactVerificationRepository = mock()
    private val userRepository: UserRepository = mock()
    private val contactRepository: ContactRepository = mock()

    /** The pending-invitations table, in a real in-memory database. */
    private lateinit var database: TestAppDatabase
    private lateinit var pendingInvitationDao: PendingInvitationDao

    @Before
    fun openDatabase() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        pendingInvitationDao = database.pendingInvitationDao()
        // A store with nothing in it: the invitations a test stores have no record of a code
        kotlinx.coroutines.runBlocking { whenever(naviaRepository.getSecureData(any(), any())).thenReturn(Result.Success(null)) }
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    private val myDid = "did:peer:2.Ez6LSbysY2xFMRpGMhb7tFTLMpeuPRaqaWM8ecxnYuo1Ubg2M"
    private val contactDid = "did:peer:2.Ez6LSpSrLxbAhg2SHwKk7kwpsH7DM7QjMcnCPjvbaLPmPTQZ2"
    private val nonce = "9f86d081884c7d659a2feaa0c55ad015"

    /** The conversations [InviteRepositoryImpl.resumeUnconfirmedAccepts] reported as committed, in order. */
    private val activated = mutableListOf<String>()

    private val mediatorDidRepository: MediatorDidRepository = mock()

    /** The writer of the advertises: how it maps the mediator's answer is `MediatorAuthAdvertiserTest`'s, and a test here sets the result it returns. */
    private val advertiser: MediatorAuthAdvertiser = mock()

    /** The mediator's key directory: stores and serves the ML-KEM key of [TEST_PEER_BUNDLE] unless a test breaks it. */
    private val keyDirectory = object : InviteKeyDirectory {
        var isListed = true
        var stores: KeyResult<Unit> = KeyResult.Ok(Unit)
        var served: KeyResult<ByteArray> = KeyResult.Ok(TEST_PEER_BUNDLE.kem)
        val published = mutableListOf<Pair<String, ByteArray>>()

        override fun listed(): Boolean = isListed

        override suspend fun publish(did: String, kem: ByteArray): KeyResult<Unit> = stores.also { if (it is KeyResult.Ok) published += did to kem }

        override suspend fun fetch(did: String, via: String?): KeyResult<ByteArray> = served
    }

    /** The mediator's slots: holds what is put, and answers a put or a drop as a test sets. */
    private val slotDirectory = object : InviteSlotDirectory {
        var put: SlotResult<Unit> = SlotResult.Ok(Unit)
        var dropAnswer: SlotResult<Unit> = SlotResult.Ok(Unit)
        val slots = mutableMapOf<String, String>()
        val dropped = mutableListOf<String>()
        val openIds = mutableSetOf<String>()

        override fun listed(): Boolean = true

        override suspend fun put(did: String, id: String, blob: String, open: Boolean, ttlMs: Long): SlotResult<Unit> = put.also {
            if (it is SlotResult.Ok) slots[id] = blob
            if (it is SlotResult.Ok && open) openIds += id
        }

        override suspend fun get(id: String, via: String): SlotResult<String> = if (id in openIds) slots[id]?.let { SlotResult.Ok(it) } ?: SlotResult.Gone else SlotResult.Gone

        override suspend fun take(id: String, claim: ByteArray, via: String): SlotResult<String> = slots[id]?.let { SlotResult.Ok(it) } ?: SlotResult.Gone

        override suspend fun drop(did: String, id: String): SlotResult<Unit> = dropAnswer.also {
            if (it is SlotResult.Ok) slots.remove(id)
            dropped += id
        }
    }

    private fun repository(
        mediatorAuthAdvertiser: MediatorAuthAdvertiser = advertiser,
        mediatorOrigin: MediatorOriginConfig = MediatorOriginConfig("https://mediator.example.org"),
        pay: com.nyx.nyxchat.domain.pay.PayFunding = com.nyx.nyxchat.domain.pay.PayFunding.None,
        webSocketRepository: WebSocketRepository = this.webSocketRepository,
        mailboxes: MailboxHold = MailboxHold.None,
        newContactRings: NewContactRings = NewContactRings.None,
    ) = InviteRepositoryImpl(
        keyDirectory = keyDirectory,
        webSocketRepository = webSocketRepository,
        naviaRepository = naviaRepository,
        naviaManager = naviaManager,
        mediatorAuthAdvertiser = mediatorAuthAdvertiser,
        mediatorDidRepository = mediatorDidRepository,
        messageRepository = messageRepository,
        userRepository = userRepository,
        contactRepository = contactRepository,
        mediatorOrigin = mediatorOrigin,
        pendingInvitationDao = pendingInvitationDao,
        contactVerification = contactVerification,
        receiveDids = NaviaReceiveDids(naviaManager),
        slotDirectory = slotDirectory,
        slotCodec = InviteSlotCodec(WordCodeTestKit.hashArgon2),
        wordCode = WordCodeTestKit.wordCode,
        pay = pay,
        mainSocket = { settler },
        scope = CoroutineScope(Dispatchers.Unconfined),
        mailboxes = mailboxes,
        newContactRings = newContactRings,
    )

    private suspend fun stubConnectedAndPacking() {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed-jwe")))
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(advertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
    }

    /** Everything [InviteRepositoryImpl.generateInviteLink] needs to reach a QR payload. */
    private suspend fun stubInviteGeneration() {
        stubConnectedAndPacking()
        whenever(mediatorDidRepository.getOrCreateOwnMediatorDid()).thenReturn("did:peer:2.EzSocketDid")
        whenever(naviaRepository.generateDID(any(), any())).thenReturn(Result.Success(myDid))
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.getSecureData(any(), any())).thenReturn(Result.Success(null))
        whenever(naviaRepository.storeSecureData(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.updateSecureData(any(), any(), any())).thenReturn(Result.Success(Unit))
    }

    // the scanner's advertise

    @Test
    fun `should succeed when the advertise of the scanner's DID is answered`() = runTest {
        // Given
        stubConnectedAndPacking()

        // When
        val result = repository().sendAuthMessage(myDid, contactDid)

        // Then
        assertTrue("Expected success but was $result", result.isSuccess)
    }

    @Test
    fun `should fail rather than proceed when the advertise of the scanner's DID is not answered`() = runTest {
        // Given
        stubConnectedAndPacking()
        whenever(advertiser.advertise(any(), any(), any())).thenReturn(Result.Error(AppError.NetworkError("Timeout waiting for server ACK")))

        // When
        val result = repository().sendAuthMessage(myDid, contactDid)

        // Then the INVITE cannot go out before the reply path exists
        assertTrue(result.isFailure)
        assertEquals("Timeout waiting for server ACK", result.exceptionOrNull()?.message)
    }

    @Test
    fun `should wait the AUTH ACK timeout when the scanner advertises its pairwise DID`() = runTest {
        // Given
        stubConnectedAndPacking()

        // When
        repository().sendAuthMessage(myDid, contactDid)

        // Then - the 30 s AUTH wait, shared with every other advertise
        verify(advertiser).advertise(eq(myDid), any(), eq(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS))
    }

    @Test
    fun `should mint the pairwise DID with the configured mediator origin as its service endpoint`() = runTest {
        // Given
        stubInviteGeneration()

        // When
        val generated = repository().generateInviteLink("Sara")

        // Then the origin comes from the build's mediator URL, routed through the fixed mediator DID
        assertTrue("Expected success but was $generated", generated.isSuccess)
        verify(naviaRepository).generateDID(
            serviceEndpoint = "https://mediator.example.org",
            routingKeys = listOf(BuildConfig.FIXED_MEDIATOR_DID),
        )
    }

    @Test
    fun `should mint no pairwise DID and send nothing when the mediator origin is not configured`() = runTest {
        // Given
        stubInviteGeneration()

        // When
        val generated = repository(mediatorOrigin = MediatorOriginConfig(null)).generateInviteLink("Sara")

        // Then
        assertTrue(generated.isFailure)
        verify(naviaRepository, never()).generateDID(any(), eq(listOf(BuildConfig.FIXED_MEDIATOR_DID)))
        verify(advertiser, never()).advertise(any(), any(), any())
    }

    @Test
    fun `should wait the AUTH ACK timeout when generating an invite link`() = runTest {
        // Given
        stubInviteGeneration()

        // When
        val generated = repository().generateInviteLink("Sara")

        // Then
        assertTrue("Expected success but was $generated", generated.isSuccess)
        verify(advertiser).advertise(eq(myDid), any(), eq(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS))
    }

    // a one-time word code

    @Test
    fun `a code puts one slot, stores a code record and publishes no prekey`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()

        val code = repository().createInviteCode().getOrThrow()

        assertEquals(8, code.words.size)
        assertEquals(1, slotDirectory.slots.size)
        assertEquals(4134, slotDirectory.slots.values.single().length)
        assertTrue(keyDirectory.published.isEmpty())
        val record = JSONObject(world.store.getValue(code.nonce))
        assertEquals("code", record.getString("kind"))
        assertEquals(slotDirectory.slots.keys.single(), record.getString("slot_id"))
    }

    @Test
    fun `a new QR code drops the open slot of the QR code shown before it`() = runTest {
        stubInviteGeneration()
        AcceptWorld().apply { install() }.store.clear()
        whenever(contactVerification.knownTags(any(), any())).thenReturn(listOf(ByteArray(6) { 4 }))
        val repository = repository()

        repository.generateInviteLink("Sara")
        val first = slotDirectory.openIds.single()
        repository.generateInviteLink("Sara")

        assertEquals(listOf(first), slotDirectory.dropped)
        assertEquals(1, slotDirectory.slots.size)
        assertFalse(first in slotDirectory.slots)
    }

    @Test
    fun `a refused put makes no code, keeps no record and closes the DID`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        slotDirectory.put = SlotResult.Failed(permanent = false)
        val advertiser: MediatorAuthAdvertiser = mock()
        whenever(advertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))

        val made = repository(advertiser).createInviteCode()

        assertTrue(made.isFailure)
        assertTrue(world.store.isEmpty())
        verify(advertiser).advertiseLater(myDid)
    }

    @Test
    fun `revoking a code drops its slot and removes its record, and revoking a QR record does nothing`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        val repository = repository()
        val code = repository.createInviteCode().getOrThrow()

        assertTrue(repository.revokeInviteCode(code.nonce))

        assertEquals(1, slotDirectory.dropped.size)
        assertFalse(world.store.containsKey(code.nonce))
        world.store[nonce] = storedRecord()
        assertTrue(repository.revokeInviteCode(nonce))
        assertTrue(world.store.containsKey(nonce))
    }

    @Test
    fun `making a code revokes none, and a refresh from a new instance revokes the one made last`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        val first = repository().createInviteCode().getOrThrow()
        val second = repository().createInviteCode().getOrThrow()
        assertTrue(slotDirectory.dropped.isEmpty())

        assertTrue(repository().revokeLastShownCode())

        assertEquals(1, slotDirectory.dropped.size)
        assertTrue(world.store.containsKey(first.nonce))
        assertFalse(world.store.containsKey(second.nonce))
        assertFalse(world.store.containsKey("__last_code"))
    }

    @Test
    fun `at the cap of live codes a new one first revokes the oldest nobody requested`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        val repository = repository()
        val codes = List(AppConstants.Invite.MAX_LIVE_CODES) { repository.createInviteCode().getOrThrow() }
        assertTrue(repository.recordCodeRequest(codes[0].nonce, "did:peer:2.EzSender", null))

        repository.createInviteCode().getOrThrow()

        assertTrue(world.store.containsKey(codes[0].nonce))
        assertFalse(world.store.containsKey(codes[1].nonce))
        assertTrue(world.store.containsKey(codes[2].nonce))
        assertEquals(1, slotDirectory.dropped.size)
    }

    @Test
    fun `at the cap with every code requested nothing is revoked and the limit is named`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        val repository = repository()
        val codes = List(AppConstants.Invite.MAX_LIVE_CODES) { repository.createInviteCode().getOrThrow() }
        codes.forEachIndexed { index, code -> assertTrue(repository.recordCodeRequest(code.nonce, "did:peer:2.Ez$index", null)) }

        val failure = repository.createInviteCode().exceptionOrNull()

        assertTrue(failure is InviteCodeLimitException)
        assertTrue(slotDirectory.dropped.isEmpty())
        assertTrue(codes.all { world.store.containsKey(it.nonce) })
    }

    @Test
    fun `a code belongs to the first sender that requests it`() = runTest {
        stubInviteGeneration()
        AcceptWorld().apply { install() }.store.clear()
        val repository = repository()
        val code = repository.createInviteCode().getOrThrow()

        assertTrue(repository.recordCodeRequest(code.nonce, "did:peer:2.EzFirst", "hi"))
        assertTrue(repository.recordCodeRequest(code.nonce, "did:peer:2.EzFirst", "hi"))
        assertFalse(repository.recordCodeRequest(code.nonce, "did:peer:2.EzSecond", null))
    }

    @Test
    fun `a code request the store cannot read or write throws instead of being refused`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        val repository = repository()
        val code = repository.createInviteCode().getOrThrow()

        world.failNextReadOf = code.nonce
        assertTrue(runCatching { repository.recordCodeRequest(code.nonce, "did:peer:2.EzSender", null) }.isFailure)
        whenever(naviaRepository.updateSecureData(eq("pending_connections"), eq(code.nonce), any())).thenReturn(Result.Error(AppError.DatabaseError("store busy")))
        assertTrue(runCatching { repository.recordCodeRequest(code.nonce, "did:peer:2.EzSender", null) }.isFailure)

        // The same frame, handled again once the store answers, takes the code
        world.install()
        assertTrue(repository.recordCodeRequest(code.nonce, "did:peer:2.EzSender", null))
    }

    @Test
    fun `an accept for a code is refused to a sender that does not own its request`() = runTest {
        stubInviteGeneration()
        stubAcceptable(null)
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        val repository = repository()
        val code = repository.createInviteCode().getOrThrow()
        repository.recordCodeRequest(code.nonce, "did:peer:2.EzFirst", null)

        val result = repository.acceptInvitation(AcceptInvitationRequest(code.nonce, "did:peer:2.EzSecond", "Eve", myDid))

        assertEquals(AcceptInvitationResult.Rejected(InvitationRejectionReason.CODE_ANOTHER_REQUEST), result)
    }

    @Test
    fun `a slot that could not be dropped is dropped again on the next connect`() = runTest {
        stubInviteGeneration()
        stubAcceptable(null)
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        val repository = repository()
        val code = repository.createInviteCode().getOrThrow()
        slotDirectory.dropAnswer = SlotResult.Failed(permanent = false)
        assertFalse(repository.revokeInviteCode(code.nonce))
        assertEquals(1, slotDirectory.slots.size)

        slotDirectory.dropAnswer = SlotResult.Ok(Unit)
        repository.resumeUnconfirmedAccepts { }

        assertEquals(2, slotDirectory.dropped.size)
        assertTrue(slotDirectory.slots.isEmpty())
        assertEquals(0, JSONObject(world.store.getValue("__slot_drops")).getJSONArray("entries").length())
    }

    // the ML-KEM key of a code

    @Test
    fun `should store the kem at the mediator and put only its fingerprint in the code`() = runTest {
        stubInviteGeneration()

        val generated = repository().generateInviteLink("Sara")

        val rk = JSONObject(generated.getOrThrow()).getJSONObject("rk")
        assertEquals(listOf(myDid to TEST_PEER_BUNDLE.kem.toList()), keyDirectory.published.map { it.first to it.second.toList() })
        assertEquals(TEST_PEER_BUNDLE.inviteKeys().encoded().toString(), rk.toString())
        assertFalse(rk.has("kem"))
    }

    @Test
    fun `should show no code and keep no pending record when the mediator did not store the kem`() = runTest {
        stubInviteGeneration()
        keyDirectory.stores = KeyResult.Failed(permanent = false)

        val generated = repository().generateInviteLink("Sara")

        assertEquals(false, (generated.exceptionOrNull() as InviteKeyUnavailableException).permanent)
        verify(naviaRepository, never()).storeSecureData(any(), any(), any())
        verify(advertiser).advertiseLater(any())
    }

    @Test
    fun `should make no DID when the connection does not list prekey-1`() = runTest {
        stubInviteGeneration()
        keyDirectory.isListed = false

        val generated = repository().generateInviteLink("Sara")

        assertEquals(true, (generated.exceptionOrNull() as InviteKeyUnavailableException).permanent)
        verify(naviaRepository, never()).generateDID(any(), any())
    }

    @Test
    fun `should send no INVITE and start no session when the key cannot be had or is not the one the code names`() = runTest {
        stubConnectedAndPacking()
        val other = ByteArray(PeerBundle.KEM_BYTES) { 9 }
        val cases = listOf(
            KeyResult.Failed(permanent = true) to true,
            KeyResult.Failed(permanent = false) to false,
            KeyResult.Ok(other) to true,
            KeyResult.Ok(ByteArray(10)) to true,
        )

        for ((served, permanent) in cases) {
            keyDirectory.served = served
            val result = repository().sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

            assertEquals(permanent, (result.exceptionOrNull() as InviteKeyUnavailableException).permanent)
        }
        verify(naviaRepository, never()).startRatchetSession(any(), any(), any())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
    }

    // JSON array `to`

    @Test
    fun `should serialize the INVITE recipient as a JSON array`() = runTest {
        // Given
        stubConnectedAndPacking()
        val packedPlaintext = argumentCaptor<String>()

        // When
        repository().sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        // Then
        verify(naviaRepository).packRouted(packedPlaintext.capture(), any(), any())
        val message = JSONObject(packedPlaintext.firstValue)

        val to = message.optJSONArray("to")
        assertTrue("`to` must be a JSON array, was ${message.get("to")}", to != null)
        assertEquals(contactDid, to!!.getString(0))
        assertEquals(nonce, message.getJSONObject("body").getString("nonce"))
    }

    @Test
    fun `should not report Connection lost when the invite frame is refused as too large`() = runTest {
        // Given a connected socket that refuses the frame for its size; the connection stays up
        stubConnectedAndPacking()
        val refused = FrameTooLargeException(frameBytes = 786_433, limitBytes = 786_432)
        whenever(webSocketRepository.sendRouted(any())).thenThrow(refused)

        // When
        val result = repository().sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        // Then the failure is the refusal itself, not the lost connection an IllegalStateException
        // would have been reported as
        assertTrue(result.isFailure)
        assertSame(refused, result.exceptionOrNull())
    }

    @Test
    fun `an INVITE refused for payment is funded with one token and sent once more`() = runTest {
        stubConnectedAndPacking()
        whenever(webSocketRepository.sendRouted(any()))
            .thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null))
            .thenReturn(Unit)
        val pay = object : com.nyx.nyxchat.domain.pay.PayFunding by com.nyx.nyxchat.domain.pay.PayFunding.None {
            override suspend fun fund(dids: Collection<String>, kind: com.nyx.nyxchat.domain.pay.MarkKind, ownDid: String?, group: Boolean) = com.nyx.nyxchat.domain.pay.FundResult(dids.toSet(), emptySet(), emptySet())
        }

        val result = repository(pay = pay).sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        assertTrue(result.isSuccess)
        verify(webSocketRepository, times(2)).sendRouted(any())
    }

    @Test
    fun `an INVITE refused for payment with no token to pay it fails as PaymentRequiredException`() = runTest {
        stubConnectedAndPacking()
        whenever(webSocketRepository.sendRouted(any())).thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null))

        val result = repository().sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        assertTrue(result.exceptionOrNull() is com.nyx.nyxchat.domain.pay.PaymentRequiredException)
        verify(webSocketRepository, times(1)).sendRouted(any())
    }

    @Test
    fun `an INVITE refused for payment while the marks cannot be set is an ordinary failure, not a missing subscription`() = runTest {
        stubConnectedAndPacking()
        whenever(webSocketRepository.sendRouted(any())).thenThrow(MediatorNackedException(NackCode.PAYMENT_REQUIRED, null))
        wallet.give(PayEpoch.of(System.currentTimeMillis()), 100)
        funds.reply = { com.nyx.nyxchat.domain.pay.FundReply.Unavailable }

        val failure = repository(pay = subscriber()).sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys()).exceptionOrNull()

        assertTrue("$failure", failure != null && failure !is com.nyx.nyxchat.domain.pay.PaymentRequiredException)
    }

    // the marks a subscriber puts on its own invites

    private val wallet = MemoryWallet()
    private val funds = ScriptedFunds(epoch = PayEpoch.of(System.currentTimeMillis()))

    private fun subscriber() = engineOf(wallet = wallet, funds = funds, clock = System::currentTimeMillis)

    @Test
    fun `a subscriber's new QR code and word code carry a mark, so a free account can answer them`() = runTest {
        stubInviteGeneration()
        AcceptWorld().apply { install() }.store.clear()
        wallet.give(PayEpoch.of(System.currentTimeMillis()), 100)
        whenever(naviaRepository.generateDID(any(), any())).thenReturn(Result.Success(myDid), Result.Success(contactDid))
        val repository = repository(pay = subscriber())

        repository.generateInviteLink("Sara").getOrThrow()
        repository.createInviteCode().getOrThrow()

        assertEquals(setOf(myDid, contactDid), wallet.fundedMarks.map { it.first }.toSet())
    }

    @Test
    fun `an invite made before the tokens came is marked later, an expired one is not`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        whenever(naviaRepository.generateDID(any(), any())).thenReturn(Result.Success(myDid), Result.Success(contactDid))
        val repository = repository(pay = subscriber())
        repository.generateInviteLink("Sara").getOrThrow()
        val expired = world.store.keys.single { it != PENDING_INDEX }
        world.store[expired] = storedRecord(createdAt = 0)
        repository.generateInviteLink("Sara").getOrThrow()
        assertTrue(wallet.fundedMarks.isEmpty())

        wallet.give(PayEpoch.of(System.currentTimeMillis()), 100)
        repository.markInvites()

        assertEquals(setOf(contactDid), wallet.fundedMarks.map { it.first }.toSet())
    }

    @Test
    fun `an invite whose accept is still being finished is marked in a new month`() = runTest {
        val month = PayEpoch.of(System.currentTimeMillis())
        val made = PayEpoch.startMillis(month) - 2 * AppConstants.Invite.PENDING_CONNECTION_TTL_MS
        val record = JSONObject(storedRecord(createdAt = made)).put("accepted_sender_did", contactDid).put("accepted_at", System.currentTimeMillis()).toString()
        AcceptWorld(record).apply { install() }.index(nonce to made)
        wallet.give(month, 100)

        repository(pay = subscriber()).markInvites()

        assertTrue(wallet.isFunded(myDid, com.nyx.nyxchat.domain.pay.MarkKind.IN, month))
    }

    @Test
    fun `an INVITE-ACCEPT refused for payment is funded with one token and sent once more`() = runTest {
        stubAcceptable(storedRecord())
        wallet.give(PayEpoch.of(System.currentTimeMillis()), 100)
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Nacked(NackCode.PAYMENT_REQUIRED, null), AckResult.Acked)

        val result = repository(pay = subscriber()).acceptInvitation(acceptRequest())

        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        assertEquals(setOf(contactDid, myDid), wallet.fundedMarks.map { it.first }.toSet())
    }

    @Test
    fun `an INVITE-ACCEPT paid for and then refused because the requester is gone ends the accept`() = runTest {
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        world.index(nonce to System.currentTimeMillis())
        wallet.give(PayEpoch.of(System.currentTimeMillis()), 100)
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Nacked(NackCode.PAYMENT_REQUIRED, null), AckResult.Nacked(NackCode.GONE, null))

        val result = repository(pay = subscriber()).acceptInvitation(acceptRequest())

        assertEquals(AcceptInvitationResult.Rejected(InvitationRejectionReason.REQUESTER_GONE), result)
        assertNull(world.recorded())
        assertTrue(world.conversations.isEmpty())
    }

    @Test
    fun `should hand an INVITE written but not confirmed to its caller as SendUnconfirmedException`() = runTest {
        // Given a connected socket whose answer to the written frame never comes
        stubConnectedAndPacking()
        whenever(webSocketRepository.sendRouted(any())).thenThrow(SendUnconfirmedException("The mediator did not answer in time"))

        // When
        val result = repository().sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        // Then the caller can tell it from a frame that never left
        assertTrue(result.exceptionOrNull() is SendUnconfirmedException)
    }

    // advertise attributes and hints

    @Test
    fun `should advertise a new invite's DID as class connection`() = runTest {
        stubInviteGeneration()
        val advertiser: MediatorAuthAdvertiser = mock()
        whenever(advertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))

        repository(advertiser).generateInviteLink("Sara")

        verify(advertiser).advertise(eq(myDid), eq(AdvertiseRequest.Opening(DidClass.CONNECTION)), eq(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS))
    }

    @Test
    fun `should advertise the scanner's PENDING DIRECT DID as class connection`() = runTest {
        val advertiser: MediatorAuthAdvertiser = mock()
        whenever(advertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))

        repository(advertiser).sendAuthMessage(myDid, contactDid)

        verify(advertiser).advertise(eq(myDid), eq(AdvertiseRequest.Opening(DidClass.CONNECTION)), eq(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS))
    }

    @Test
    fun `should send the INVITE as its own forward and nothing else`() = runTest {
        stubConnectedAndPacking()

        val result = repository().sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        assertTrue(result.isSuccess)
        verify(webSocketRepository).sendRouted(routed("packed-jwe"))
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `should report a lost connection when the INVITE was never written`() = runTest {
        stubConnectedAndPacking()
        whenever(webSocketRepository.sendRouted(any())).thenThrow(IllegalStateException("Frame was not written"))

        val result = repository().sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        assertEquals("Connection lost. Please try again.", result.exceptionOrNull()?.message)
    }

    @Test
    fun `should send the INVITE-ACCEPT as its own forward in its confirmed send`() = runTest {
        stubAcceptable(storedRecord())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Acked)

        val result = repository().acceptInvitation(acceptRequest())

        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(webSocketRepository).sendRoutedAndConfirm(routed("packed-jwe"), AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS)
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `should pack a resumed INVITE-ACCEPT on an open Navia only`() = runTest {
        stubAcceptable(storedRecord())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Acked)
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.index(nonce to System.currentTimeMillis())

        repository().resumeUnconfirmedAccepts { }

        verify(webSocketRepository).sendRoutedAndConfirm(any(), any())
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should re-advertise the DID of every offer the sweep removes`() = runTest {
        // Given an expired offer nobody accepted, with its own DID
        val now = System.currentTimeMillis()
        val generatedAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        stubInviteGeneration()
        val world = AcceptWorld(storedRecord(pairwiseDid = secondPairwiseDid, createdAt = generatedAt)).apply { install() }
        world.index(nonce to generatedAt)
        val advertiser: MediatorAuthAdvertiser = mock()
        whenever(advertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))

        // When the next invite sweeps it
        repository(advertiser).generateInviteLink("Sara")

        // Then its DID is advertised as it now stands: with nothing receiving on it, the closing advertise
        assertFalse(world.store.containsKey(nonce))
        verify(advertiser).advertiseLater(secondPairwiseDid)
    }

    @Test
    fun `should close the DID of every expired offer when a connection's pass sweeps`() = runTest {
        // Given an expired offer nobody accepted, next to one still pending, and no invite to come
        val now = System.currentTimeMillis()
        val generatedAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        val world = AcceptWorld(storedRecord(pairwiseDid = secondPairwiseDid, createdAt = generatedAt)).apply { install() }
        world.store[secondNonce] = JSONObject(storedRecord(createdAt = now)).put("nonce", secondNonce).toString()
        world.index(nonce to generatedAt, secondNonce to now)
        val advertiser: MediatorAuthAdvertiser = mock()

        // When the re-advertise pass of a connection sweeps
        repository(advertiser).sweepExpiredInvites()

        // Then the expired offer goes and its DID gets the closing advertise; the live one stays
        assertFalse(world.store.containsKey(nonce))
        assertEquals(listOf(secondNonce), world.indexedNonces())
        verify(advertiser).advertiseLater(secondPairwiseDid)
        verify(advertiser, never()).advertiseLater(myDid)
    }

    @Test
    fun `should leave an expired offer for a connected sweep when the invite is made offline`() = runTest {
        // Given an expired offer nobody accepted, and a socket that is down
        val generatedAt = System.currentTimeMillis() - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        stubInviteGeneration()
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        val world = AcceptWorld(storedRecord(pairwiseDid = secondPairwiseDid, createdAt = generatedAt)).apply { install() }
        world.index(nonce to generatedAt)
        val advertiser: MediatorAuthAdvertiser = mock()

        // When the user tries to make an invite
        val generated = repository(advertiser).generateInviteLink("Sara")

        // Then nothing is swept: the closing advertise could not go out, and a sweep would lose
        // the DID it needs; the next connection's pass sweeps it instead
        assertTrue(generated.isFailure)
        assertTrue(world.store.containsKey(nonce))
        assertEquals(listOf(nonce), world.indexedNonces())
        verify(advertiser, never()).advertiseLater(any())
    }

    @Test
    fun `should re-advertise the DID of a pending connection it deletes`() = runTest {
        whenever(naviaRepository.getSecureData(eq("pending_connections"), eq(nonce))).thenReturn(Result.Success(storedRecord(pairwiseDid = secondPairwiseDid)))
        whenever(naviaRepository.removeSecureData(eq("pending_connections"), eq(nonce))).thenReturn(Result.Success(Unit))
        val advertiser: MediatorAuthAdvertiser = mock()

        assertTrue(repository(advertiser).deletePendingConnection(nonce).isSuccess)

        verify(advertiser).advertiseLater(secondPairwiseDid)
    }

    // pending connections

    @Test
    fun `should read back a stored pending connection`() = runTest {
        // Given
        val stored = JSONObject().apply {
            put("my_pairwise_did", myDid)
            put("my_server_did", "did:peer:2.EzServerDid")
            put("nonce", nonce)
            put("contact_name", "Sara")
            put("timestamp", 1_700_000_000_000L)
        }.toString()
        whenever(naviaRepository.getSecureData(eq("pending_connections"), eq(nonce)))
            .thenReturn(Result.Success(stored))

        // When
        val pending = repository().findPendingConnection(nonce)

        // Then
        assertEquals(myDid, pending?.myPairwiseDid)
        assertEquals(nonce, pending?.nonce)
        assertEquals("Sara", pending?.contactName)
        assertEquals(1_700_000_000_000L, pending?.createdAt)
        assertTrue(pending!!.matchesInvitedDid(myDid))
        assertFalse(pending.matchesInvitedDid(contactDid))
    }

    @Test
    fun `should read the exported flag of a pending connection, false when the record has none`() = runTest {
        val base = JSONObject().apply {
            put("my_pairwise_did", myDid)
            put("nonce", nonce)
            put("timestamp", 1_700_000_000_000L)
        }
        whenever(naviaRepository.getSecureData(eq("pending_connections"), eq(nonce)))
            .thenReturn(Result.Success(base.toString()), Result.Success(JSONObject(base.toString()).put("exported", true).toString()))

        assertFalse(repository().findPendingConnection(nonce)!!.exported)
        assertTrue(repository().findPendingConnection(nonce)!!.exported)
    }

    @Test
    fun `should return null when no pending connection is stored for the nonce`() = runTest {
        // Given
        whenever(naviaRepository.getSecureData(any(), any())).thenReturn(Result.Success(null))

        // When / Then
        assertNull(repository().findPendingConnection(nonce))
    }

    @Test
    fun `should return null when the stored pending connection is unreadable`() = runTest {
        // Given
        whenever(naviaRepository.getSecureData(any(), any())).thenReturn(Result.Success("not json"))

        // When / Then
        assertNull(repository().findPendingConnection(nonce))
    }

    @Test
    fun `should throw, not report an unknown nonce, when the secure store cannot be read`() = runTest {
        // Given - a failed read says nothing about the record, which may hold a live accept; an
        // inbound INVITE judged on a null would be rejected as unsolicited and ACKed
        whenever(naviaRepository.getSecureData(any(), any())).thenReturn(Result.Error(AppError.DatabaseError("store unreadable")))

        // When / Then
        val failure = runCatching { repository().findPendingConnection(nonce) }.exceptionOrNull()
        assertTrue("Expected the store failure but was $failure", failure is AppError.DatabaseError)
    }

    @Test
    fun `should return null without hitting storage for a blank nonce`() = runTest {
        // When / Then
        assertNull(repository().findPendingConnection(""))
        verify(naviaRepository, never()).getSecureData(any(), any())
    }

    // acceptInvitation validation gate

    private suspend fun stubAcceptable(pending: String?) {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // Only the send budget answers: an accept that waits any other budget fails every
        // Success below, and a zero budget would fail an accept tapped during a reconnect.
        whenever(webSocketRepository.awaitConnected(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)).thenReturn(true)
        whenever(webSocketRepository.awaitConnected(AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS)).thenReturn(true)
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Acked)
        whenever(naviaRepository.getSecureData(eq("pending_connections"), any()))
            .thenReturn(Result.Success(pending))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed-jwe")))
        whenever(naviaRepository.removeSecureData(any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.updateSecureData(any(), any(), any())).thenReturn(Result.Success(Unit))
        // The same answers on an open Navia, for the resume of unconfirmed accepts
        whenever(naviaManager.getIfOpen(eq("pending_connections"), any())).thenAnswer { pending ?: throw notFound() }
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenReturn(routed("packed-jwe"))
        whenever(naviaManager.removeIfOpen(any(), any())).thenReturn(Unit)
        whenever(naviaManager.updateIfOpen(any(), any(), any())).thenReturn(Unit)
        whenever(messageRepository.findPendingDirectConversations(any())).thenReturn(emptyList())
        whenever(messageRepository.updateConversationStatusWithLock(any(), any(), any())).thenReturn(true)
        whenever(contactVerification.activateShownInvite(any())).thenReturn(true)
        whenever(userRepository.getCurrentUser()).thenReturn(
            testUser("Sara"),
        )
        whenever(messageRepository.createConversation(any())).thenAnswer { invocation ->
            invocation.arguments[0] as Conversation
        }
    }

    /** What Navia's store throws for a key it does not hold; NaviaRepositoryImpl reads it as null. */
    private fun notFound() = DidCommException.DatabaseException("Database error: Item not found")

    private fun storedRecord(
        pairwiseDid: String = myDid,
        createdAt: Long = System.currentTimeMillis(),
    ): String = JSONObject().apply {
        put("my_pairwise_did", pairwiseDid)
        put("my_server_did", "did:peer:2.EzServerDid")
        put("nonce", nonce)
        put("contact_name", "Bojana")
        put("timestamp", createdAt)
    }.toString()

    private fun acceptRequest() = AcceptInvitationRequest(
        inviteId = nonce,
        senderDid = contactDid,
        senderName = "Bojana",
        receiverDid = myDid,
    )

    @Test
    fun `should accept and burn the nonce when the invitation matches a pending connection`() = runTest {
        // Given
        stubAcceptable(storedRecord())

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(messageRepository).createConversation(any())
        // The nonce is burned so the same QR cannot be replayed against us
        verify(naviaRepository).removeSecureData("pending_connections", nonce)
    }

    @Test
    fun `should refuse to accept an invitation whose nonce we never issued`() = runTest {
        // Given
        stubAcceptable(null)

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - nothing irreversible happens, and the reason is typed so the UI can localize it
        assertTrue("Expected Rejected but was $result", result is AcceptInvitationResult.Rejected)
        assertEquals(
            InvitationRejectionReason.UNKNOWN_NONCE,
            (result as AcceptInvitationResult.Rejected).reason,
        )
        verify(messageRepository, never()).createConversation(any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should refuse to accept an invitation addressed to a DID we did not publish`() = runTest {
        // Given
        stubAcceptable(storedRecord(pairwiseDid = "did:peer:2.EzSomeOtherPairwiseDid"))

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then
        assertTrue("Expected Rejected but was $result", result is AcceptInvitationResult.Rejected)
        assertEquals(
            InvitationRejectionReason.DID_MISMATCH,
            (result as AcceptInvitationResult.Rejected).reason,
        )
        verify(messageRepository, never()).createConversation(any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should refuse to accept an invitation against an expired pending connection`() = runTest {
        // Given
        val expiredAt = System.currentTimeMillis() -
            AppConstants.Invite.PENDING_REQUEST_TTL_MS - 1_000L
        stubAcceptable(storedRecord(createdAt = expiredAt))

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then
        assertTrue("Expected Rejected but was $result", result is AcceptInvitationResult.Rejected)
        assertEquals(
            InvitationRejectionReason.EXPIRED,
            (result as AcceptInvitationResult.Rejected).reason,
        )
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should leave the nonce intact when conversation creation fails`() = runTest {
        // Given - conversation creation is the retryable step
        stubAcceptable(storedRecord())
        whenever(messageRepository.createConversation(any()))
            .thenThrow(RuntimeException("db unavailable"))

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - burning the nonce here would strand the user with an invitation they can
        // never accept, so the record must survive for the retry
        assertEquals(AcceptInvitationResult.Failed("Failed to accept the invitation: RuntimeException"), result)
        verify(naviaRepository, never()).removeSecureData(eq("pending_connections"), eq(nonce))
        // and the conversation is written before the send, so nothing went out without it
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should propagate cancellation from conversation creation and keep the nonce`() = runTest {
        // Given - the caller is cancelled while the conversation is being written
        stubAcceptable(storedRecord())
        whenever(messageRepository.createConversation(any()))
            .thenThrow(CancellationException("cancelled"))

        // When
        val outcome = runCatching { repository().acceptInvitation(acceptRequest()) }

        // Then - a cancellation is not a failure to report: it propagates, and the nonce
        // survives so the invitation can still be accepted
        val thrown = outcome.exceptionOrNull()
        assertTrue("Expected CancellationException but was $outcome", thrown is CancellationException)
        assertEquals("cancelled", thrown?.message)
        verify(naviaRepository, never()).removeSecureData(eq("pending_connections"), eq(nonce))
    }

    @Test
    fun `should announce the profile display name in the INVITE-ACCEPT`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        val packedPlaintext = argumentCaptor<String>()

        // When
        repository().acceptInvitation(acceptRequest())

        // Then - the name comes from the stored profile, the same one Settings shows
        verify(naviaRepository).packRouted(packedPlaintext.capture(), eq(myDid), eq(contactDid))
        val body = JSONObject(packedPlaintext.firstValue).getJSONObject("body")
        assertEquals("Sara", body.getString("ime"))
        assertEquals(nonce, body.getString("nonce"))
    }

    @Test
    fun `should fail before sending anything when there is no user profile`() = runTest {
        // Given - onboarding never completed, so there is no name to announce
        stubAcceptable(storedRecord())
        whenever(userRepository.getCurrentUser()).thenReturn(null)

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the nonce survives, so the invitation can still be accepted once a profile exists
        assertEquals(AcceptInvitationResult.Failed("No user profile found"), result)
        verify(webSocketRepository, never()).sendRouted(any())
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        verify(messageRepository, never()).createConversation(any())
        verify(naviaRepository, never()).removeSecureData(eq("pending_connections"), eq(nonce))
    }

    @Test
    fun `should fail when reading the user profile throws`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        whenever(userRepository.getCurrentUser()).thenThrow(IllegalStateException("prefs unreadable"))

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then
        assertEquals(AcceptInvitationResult.Failed("Failed to accept the invitation: IllegalStateException"), result)
        verify(webSocketRepository, never()).sendRouted(any())
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should fail a refused pack by the error's type, with no Navia text or DID in the result or the log`() = runTest {
        // Given - Navia refuses the pack with text that quotes a DID and its own detail
        stubAcceptable(storedRecord())
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(
            Result.Error(AppError.CryptoError("Message encryption failed: askar unknown recipient $contactDid")),
        )
        ShadowLog.clear()

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the result names the type only, and so does every log line
        assertEquals(AcceptInvitationResult.Failed("Failed to pack the INVITE-ACCEPT: CryptoError"), result)
        val lines = ShadowLog.getLogs().map { it.msg }
        assertTrue("Expected no Navia text in $lines", lines.none { it.contains("askar") || it.contains(contactDid) })
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should keep a Navia error's text out of the logs on a resume whose record read and pack fail`() = runTest {
        // Given - on the resume, Navia refuses the record read once, and then the pack
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.index(nonce to System.currentTimeMillis())
        whenever(naviaManager.getIfOpen(eq("pending_connections"), eq(nonce)))
            .thenAnswer { throw DidCommException.DatabaseException("Database error: askar row for $contactDid is busy") }
            .thenAnswer { world.store[nonce] ?: throw notFound() }
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any()))
            .thenAnswer { throw DidCommException.DatabaseException("Database error: askar no key for $contactDid") }
        val repository = repository()
        ShadowLog.clear()

        // When
        repository.resumeUnconfirmedAccepts { activated += it }
        repository.resumeUnconfirmedAccepts { activated += it }

        // Then - each failure is logged by type, never by Navia's text
        val lines = ShadowLog.getLogs().map { it.msg }
        assertTrue("Expected the read failure in $lines", lines.contains("Could not read pending connection: GeneralError"))
        assertTrue("Expected the pack failure in $lines", lines.any { it.endsWith("Failed to pack INVITE-ACCEPT: GeneralError") })
        assertTrue("Expected no Navia text in $lines", lines.none { it.contains("askar") || it.contains(contactDid) })
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should log a failed accept by the failure's type, with no DID and no throwable`() = runTest {
        // Given - the send throws with text that quotes a DID
        stubAcceptable(storedRecord())
        AcceptWorld().apply { install() }
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any()))
            .thenAnswer { throw IllegalStateException("socket closed sending to $contactDid") }
        ShadowLog.clear()

        // When
        repository().acceptInvitation(acceptRequest())

        // Then - logged by type only. A debug build prints a throwable unsanitised, so none is
        // attached.
        val errors = ShadowLog.getLogsForTag("INVITE_FLOW_SENDER").filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the failure's type in $lines", lines.any { it.endsWith("Failed to accept invitation: IllegalStateException") })
        assertTrue("Expected no DID in $lines", lines.none { it.contains("did:") || it.contains(contactDid) })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should store the person we just paired with as a contact`() = runTest {
        // Given
        stubAcceptable(storedRecord())

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the contact is filed under the conversation that was just created, so the
        // Contacts tab and the chat point at the same thing
        val conversationId = (result as AcceptInvitationResult.Success).conversationId
        verify(contactRepository).upsertDirectContact(
            conversationId = eq(conversationId),
            peerDid = eq(contactDid),
            displayName = eq("Bojana"),
        )
    }

    @Test
    fun `should tell of the new chat once the accepted conversation is active and has its contact`() = runTest {
        stubAcceptable(storedRecord())
        val told = mutableListOf<String>()
        val rings = NewContactRings {
            verify(contactRepository).upsertDirectContact(eq(it), any(), any())
            told += it
        }

        val result = repository(newContactRings = rings).acceptInvitation(acceptRequest())

        assertEquals(listOf((result as AcceptInvitationResult.Success).conversationId), told)
    }

    @Test
    fun `should still accept the invitation when the contact cannot be stored`() = runTest {
        // Given - the INVITE-ACCEPT is already confirmed by the mediator by this point
        stubAcceptable(storedRecord())
        whenever(contactRepository.upsertDirectContact(any(), any(), any()))
            .thenThrow(IllegalStateException("database locked"))

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - a missing contact row is a cosmetic loss; telling the user to retry is not
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(naviaRepository).removeSecureData("pending_connections", nonce)
    }

    @Test
    fun `should accept a nonce once when two accepts of it run side by side`() = runTest {
        // Given a pending-connection store that forgets the record once it is burned, and a
        // conversation write that suspends, so the second accept runs while the first is mid-way
        stubAcceptable(storedRecord())
        val store = mutableMapOf(nonce to storedRecord())
        whenever(naviaRepository.getSecureData(eq("pending_connections"), any())).thenAnswer { invocation ->
            Result.Success(store[invocation.arguments[1] as String])
        }
        whenever(naviaRepository.removeSecureData(eq("pending_connections"), any())).thenAnswer { invocation ->
            store.remove(invocation.arguments[1] as String)
            Result.Success(Unit)
        }
        whenever(messageRepository.createConversation(any())).doSuspendableAnswer { invocation ->
            yield()
            invocation.arguments[0] as Conversation
        }
        // The mediator's confirmation suspends too, so the second accept overlaps the network wait
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).doSuspendableAnswer {
            yield()
            AckResult.Acked
        }
        val repository = repository()

        // When the user's accept and a second one for the same invitation overlap
        val first = async { repository.acceptInvitation(acceptRequest()) }
        val second = async { repository.acceptInvitation(acceptRequest()) }
        val results = listOf(first.await(), second.await())

        // Then one goes through and the other finds the nonce already burned
        assertEquals("Expected one Success in $results", 1, results.count { it is AcceptInvitationResult.Success })
        assertTrue(
            "Expected one UNKNOWN_NONCE rejection in $results",
            results.contains(AcceptInvitationResult.Rejected(InvitationRejectionReason.UNKNOWN_NONCE)),
        )
        // and exactly one INVITE-ACCEPT is packed and sent, and one conversation created
        verify(naviaRepository, times(1)).packRouted(any(), any(), any())
        verify(webSocketRepository, times(1)).sendRoutedAndConfirm(any(), any())
        verify(messageRepository, times(1)).createConversation(any())
    }

    // acceptInvitation mediator confirmation

    /**
     * A pending-connection store that keeps what the repository writes and forgets a record once
     * it is burned, as the secure store does, and a conversation table that remembers the rows
     * it is given and their status.
     */
    private inner class AcceptWorld(record: String = storedRecord()) {
        val store = mutableMapOf(nonce to record)
        val conversations = mutableMapOf<String, Conversation>()

        /** The rows the peer has written in. */
        val withMessages = mutableSetOf<String>()

        /** Runs once, inside the next index update, before it is written. */
        var beforeNextIndexUpdate: (suspend () -> Unit)? = null

        /** The key whose next read fails, once, as a busy secure store does. */
        var failNextReadOf: String? = null

        /** Answers the next conversation status update, once, in place of the table: false, or throws. */
        var nextStatusUpdate: (() -> Boolean)? = null

        /**
         * Whether Navia is open. While it is not, every `IfOpen` operation throws
         * [NaviaClosedException], as after the app lock; the lazy operations would open it.
         */
        var naviaOpen = true

        private fun requireOpen() {
            if (!naviaOpen) throw NaviaClosedException()
        }

        suspend fun install() {
            whenever(naviaRepository.getSecureData(eq("pending_connections"), any())).thenAnswer { invocation ->
                val key = invocation.arguments[1] as String
                if (key == failNextReadOf) {
                    failNextReadOf = null
                    Result.Error(AppError.DatabaseError("store busy"))
                } else {
                    Result.Success(store[key])
                }
            }
            whenever(naviaRepository.storeSecureData(eq("pending_connections"), any(), any())).thenAnswer { invocation ->
                store[invocation.arguments[1] as String] = invocation.arguments[2] as String
                Result.Success(Unit)
            }
            whenever(naviaRepository.updateSecureData(eq("pending_connections"), any(), any())).doSuspendableAnswer { invocation ->
                val key = invocation.arguments[1] as String
                if (key == PENDING_INDEX) {
                    beforeNextIndexUpdate?.let { hook ->
                        beforeNextIndexUpdate = null
                        hook()
                    }
                }
                store[key] = invocation.arguments[2] as String
                Result.Success(Unit)
            }
            whenever(naviaRepository.removeSecureData(eq("pending_connections"), any())).thenAnswer { invocation ->
                store.remove(invocation.arguments[1] as String)
                Result.Success(Unit)
            }
            // The same store on an open Navia, for the resume of unconfirmed accepts
            whenever(naviaManager.getIfOpen(eq("pending_connections"), any())).thenAnswer { invocation ->
                requireOpen()
                val key = invocation.arguments[1] as String
                if (key == failNextReadOf) {
                    failNextReadOf = null
                    throw DidCommException.DatabaseException("Database error: store busy")
                }
                store[key] ?: throw notFound()
            }
            whenever(naviaManager.insertIfOpen(eq("pending_connections"), any(), any())).thenAnswer { invocation ->
                requireOpen()
                store[invocation.arguments[1] as String] = invocation.arguments[2] as String
                Unit
            }
            whenever(naviaManager.updateIfOpen(eq("pending_connections"), any(), any())).doSuspendableAnswer { invocation ->
                requireOpen()
                val key = invocation.arguments[1] as String
                if (key == PENDING_INDEX) {
                    beforeNextIndexUpdate?.let { hook ->
                        beforeNextIndexUpdate = null
                        hook()
                    }
                }
                store[key] = invocation.arguments[2] as String
                Unit
            }
            whenever(naviaManager.removeIfOpen(eq("pending_connections"), any())).thenAnswer { invocation ->
                requireOpen()
                store.remove(invocation.arguments[1] as String)
                Unit
            }
            whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenAnswer {
                requireOpen()
                routed("packed-jwe")
            }
            whenever(messageRepository.createConversation(any())).thenAnswer { invocation ->
                val conversation = invocation.arguments[0] as Conversation
                conversations[conversation.id] = conversation
                conversation
            }
            whenever(messageRepository.findPendingDirectConversations(any())).thenAnswer { invocation ->
                val peer = invocation.arguments[0] as String
                conversations.values.filter { row ->
                    row.status == ConversationStatus.PENDING &&
                        row.participants.firstOrNull { !it.isCurrentUser }?.userId == peer
                }
            }
            whenever(messageRepository.removeEmptyPendingDirect(any())).thenAnswer { invocation ->
                val id = invocation.arguments[0] as String
                id !in withMessages && conversations.remove(id) != null
            }
            whenever(messageRepository.findConversationByParticipantDid(any())).thenAnswer { invocation ->
                val did = invocation.arguments[0] as String
                val matching = conversations.values.filter { row -> row.participants.any { it.userId == did } }
                matching.firstOrNull { it.status != ConversationStatus.PENDING } ?: matching.firstOrNull()
            }
            whenever(messageRepository.updateConversationStatusWithLock(any(), any(), any())).thenAnswer { invocation ->
                activate(invocation.arguments[0] as String)
            }
            // A code that was never exported goes ACTIVE, and verified, in one write
            whenever(contactVerification.activateShownInvite(any())).thenAnswer { invocation ->
                activate(invocation.arguments[0] as String)
            }
        }

        /** The conversation status update of both writes: PENDING to ACTIVE once, or [nextStatusUpdate]'s answer. */
        private fun activate(id: String): Boolean {
            nextStatusUpdate?.let { answer ->
                nextStatusUpdate = null
                return answer()
            }
            val row = conversations[id]
            return if (row == null || row.status != ConversationStatus.PENDING) {
                false
            } else {
                conversations[id] = row.copy(status = ConversationStatus.ACTIVE)
                true
            }
        }

        fun recorded(): JSONObject? = store[nonce]?.let(::JSONObject)

        /** Writes the pending index as the repository stores it: nonce to index timestamp. */
        fun index(vararg entries: Pair<String, Long>) {
            store[PENDING_INDEX] = indexPayload(*entries)
        }

        /** The nonces in the stored pending index, in order. */
        fun indexedNonces(): List<String> {
            val array = store[PENDING_INDEX]?.let { JSONObject(it).getJSONArray("entries") } ?: return emptyList()
            return (0 until array.length()).map { array.getJSONObject(it).getString("nonce") }
        }
    }

    /** A stored record whose accept of [contactDid] was recorded at [acceptedAt]. */
    private fun recordWithAccept(
        createdAt: Long = System.currentTimeMillis(),
        acceptedAt: Long = System.currentTimeMillis(),
        recordNonce: String = nonce,
    ): String = JSONObject(storedRecord(createdAt = createdAt)).apply {
        put("nonce", recordNonce)
        put("accepted_sender_did", contactDid)
        put("accepted_sender_name", "Bojana")
        put("accepted_at", acceptedAt)
    }.toString()

    @Test
    fun `should hand the INVITE-ACCEPT to a confirmed send, never a fire-and-forget one`() = runTest {
        // Given
        stubAcceptable(storedRecord())

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the packed INVITE-ACCEPT goes out through the send the mediator confirms
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(webSocketRepository).sendRoutedAndConfirm(
            eq(routed("packed-jwe")),
            eq(AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS),
        )
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should keep the exported flag when it records the accept`() = runTest {
        // Given - a code that was shared before the scan
        val shared = JSONObject(storedRecord()).put("exported", true).toString()
        stubAcceptable(shared)
        val world = AcceptWorld(shared).apply { install() }
        var recordedAtSend: JSONObject? = null
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenAnswer {
            recordedAtSend = world.recorded()
            AckResult.TimedOut
        }

        // When
        repository().acceptInvitation(acceptRequest())

        // Then
        assertEquals(true, recordedAtSend?.optBoolean("exported"))
    }

    @Test
    fun `should keep a contact-merge on the record of the accept it names, and only that one`() = runTest {
        val accepted = JSONObject(storedRecord()).put("accepted_sender_did", contactDid).put("accepted_at", System.currentTimeMillis()).toString()
        val world = AcceptWorld(accepted).apply { install() }
        world.index(nonce to System.currentTimeMillis())

        assertFalse(repository().parkMerge(myDid, "did:peer:2.EzSomeoneElse", "old-chat"))
        assertFalse(repository().parkMerge("did:peer:2.EzOtherDid", contactDid, "old-chat"))
        assertTrue(repository().parkMerge(myDid, contactDid, "old-chat"))

        assertEquals("old-chat", JSONObject(world.store.getValue(nonce)).getString("merge_into"))
    }

    @Test
    fun `should fold the chat into the one a merge named before it was active, and answer with the chat that stays`() = runTest {
        stubAcceptable(storedRecord())
        val parked = JSONObject(storedRecord()).put("merge_into", "old-chat").toString()
        AcceptWorld(parked).apply { install() }
        whenever(contactVerification.foldInto(any(), eq("old-chat"))).thenReturn("old-chat")
        val told = mutableListOf<String>()

        val result = repository(newContactRings = { told += it }).acceptInvitation(acceptRequest())

        assertEquals("old-chat", (result as AcceptInvitationResult.Success).conversationId)
        assertEquals("the folded chat is nobody's any more", listOf("old-chat"), told)
    }

    @Test
    fun `should say shown in the INVITE-ACCEPT and verify the row when the code never left the screen`() = runTest {
        // Given - a record with no exported flag
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        val packedPlaintext = argumentCaptor<String>()

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the claim goes out and the row goes ACTIVE through the write that verifies it
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(naviaRepository).packRouted(packedPlaintext.capture(), eq(myDid), eq(contactDid))
        assertEquals(true, JSONObject(packedPlaintext.firstValue).getJSONObject("body").opt("shown"))
        verify(contactVerification).activateShownInvite(any())
        verify(messageRepository, never()).updateConversationStatusWithLock(any(), any(), any())
        assertTrue(world.conversations.values.all { it.status == ConversationStatus.ACTIVE })
    }

    @Test
    fun `should say nothing of shown and verify nothing once the code was exported`() = runTest {
        // Given - the code was shared before this scan
        val shared = JSONObject(storedRecord()).put("exported", true).toString()
        stubAcceptable(shared)
        val world = AcceptWorld(shared).apply { install() }
        val packedPlaintext = argumentCaptor<String>()

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the accept carries no claim, and the row goes ACTIVE by the plain write
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(naviaRepository).packRouted(packedPlaintext.capture(), eq(myDid), eq(contactDid))
        assertFalse(JSONObject(packedPlaintext.firstValue).getJSONObject("body").has("shown"))
        verify(contactVerification, never()).activateShownInvite(any())
        verify(messageRepository).updateConversationStatusWithLock(any(), eq(ConversationStatus.PENDING), eq(ConversationStatus.ACTIVE))
        assertTrue(world.conversations.values.all { it.status == ConversationStatus.ACTIVE })
    }

    @Test
    fun `should mark a code exported before it leaves, and keep it marked`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }

        // When
        val marked = repository().markExported(nonce)
        val again = repository().markExported(nonce)

        // Then
        assertTrue(marked)
        assertTrue(again)
        assertEquals(true, world.recorded()?.optBoolean("exported"))
        assertEquals("the rest of the record is kept", myDid, world.recorded()?.getString("my_pairwise_did"))
    }

    @Test
    fun `should leave a record whose accept is recorded as it is when the code is exported afterwards`() = runTest {
        // Given - the scan was answered already: its claim stands, and a retry repeats it
        val answered = JSONObject(storedRecord()).put("accepted_sender_did", contactDid).put("accepted_sender_name", "Bojana").put("accepted_at", System.currentTimeMillis()).toString()
        stubAcceptable(answered)
        val world = AcceptWorld(answered).apply { install() }

        // When
        val marked = repository().markExported(nonce)

        // Then - the export may go ahead, and the record is unchanged
        assertTrue(marked)
        assertFalse(world.recorded()!!.has("exported"))
    }

    @Test
    fun `should let a code with no record go out, since nothing can answer it`() = runTest {
        stubAcceptable(null)

        assertTrue(repository().markExported(nonce))
        verify(naviaRepository, never()).updateSecureData(any(), any(), any())
    }

    @Test
    fun `should refuse the export when the mark cannot be written or the record cannot be read`() = runTest {
        // Given - a write that fails
        stubAcceptable(storedRecord())
        whenever(naviaRepository.updateSecureData(any(), any(), any())).thenReturn(Result.Error(AppError.DatabaseError("store busy")))

        // Then
        assertFalse(repository().markExported(nonce))

        // Given - a read that fails
        whenever(naviaRepository.getSecureData(eq("pending_connections"), any())).thenReturn(Result.Error(AppError.DatabaseError("store busy")))

        // Then
        assertFalse(repository().markExported(nonce))
    }

    @Test
    fun `should send an INVITE that carries no known set and no seen flag`() = runTest {
        stubConnectedAndPacking()
        val packedPlaintext = argumentCaptor<String>()

        repository().sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        verify(naviaRepository).packRouted(packedPlaintext.capture(), any(), any())
        val body = JSONObject(packedPlaintext.firstValue).getJSONObject("body")
        assertFalse(body.has("known"))
        assertFalse(body.has("seen"))
    }

    @Test
    fun `should publish the sealed known set of a link's code as an open slot the code itself opens`() = runTest {
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        val tags = listOf(ByteArray(6) { 4 })
        whenever(contactVerification.knownTags(any(), any())).thenReturn(tags)

        val link = repository().generateInviteLink("Sara").getOrThrow()

        val (did, code) = world.store.values.map { JSONObject(it) }.first().let { it.getString("my_pairwise_did") to it.getString("nonce") }
        val locator = KnownTagsBlob.locate(did, code)
        assertEquals(1, slotDirectory.openIds.size)
        assertEquals(locator.id, slotDirectory.openIds.single())
        assertEquals(4134, slotDirectory.slots.getValue(locator.id).length)
        assertTrue(KnownTagsBlob.open(slotDirectory.slots.getValue(locator.id), locator)!!.contains(tags.single()))
        assertNotNull(link)
    }

    @Test
    fun `should put the pair secret in the INVITE-ACCEPT, and the known set only for a word code`() = runTest {
        stubAcceptable(JSONObject(storedRecord()).put("pair", Base64Url.encode(ByteArray(32) { 3 })).toString())
        AcceptWorld(JSONObject(storedRecord()).put("pair", Base64Url.encode(ByteArray(32) { 3 })).toString()).apply { install() }
        val packedPlaintext = argumentCaptor<String>()

        repository().acceptInvitation(acceptRequest())

        verify(naviaRepository).packRouted(packedPlaintext.capture(), eq(myDid), eq(contactDid))
        val body = JSONObject(packedPlaintext.firstValue).getJSONObject("body")
        assertEquals(Base64Url.encode(ByteArray(32) { 3 }), body.getString("pair"))
        assertFalse("a QR or link accept carries no known set", body.has("known"))
    }

    @Test
    fun `should record the accept before the INVITE-ACCEPT goes out`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        var recordedAtSend: JSONObject? = null
        var rowsAtSend: List<Conversation> = emptyList()
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenAnswer {
            recordedAtSend = world.recorded()
            rowsAtSend = world.conversations.values.toList()
            AckResult.TimedOut
        }

        // When
        repository().acceptInvitation(acceptRequest())

        // Then - by the time it is on the wire, the sender is on the pending connection
        assertEquals(contactDid, recordedAtSend?.optString("accepted_sender_did"))
        assertEquals("Bojana", recordedAtSend?.optString("accepted_sender_name"))
        assertEquals(myDid, recordedAtSend?.optString("my_pairwise_did"))
        // with the time it was recorded, which the time left to finish it counts from
        val acceptedAt = recordedAtSend?.optLong("accepted_at", 0L) ?: 0L
        assertTrue("Expected a recent accepted_at but was $acceptedAt", System.currentTimeMillis() - acceptedAt in 0..60_000L)
        // and a hidden PENDING conversation with the sender exists to file its early messages
        val row = rowsAtSend.single()
        assertEquals(ConversationStatus.PENDING, row.status)
        assertEquals(contactDid, row.participants.single { !it.isCurrentUser }.userId)
        assertEquals(myDid, row.participants.single { it.isCurrentUser }.userId)
    }

    @Test
    fun `should activate the hidden conversation once the mediator confirms the INVITE-ACCEPT`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the row recorded before the send is the one that goes ACTIVE, and the nonce burns
        val conversationId = (result as AcceptInvitationResult.Success).conversationId
        assertEquals(ConversationStatus.ACTIVE, world.conversations.getValue(conversationId).status)
        assertEquals(1, world.conversations.size)
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    @Test
    fun `should commit nothing and keep the nonce when the mediator does not confirm the INVITE-ACCEPT`() = runTest {
        val outcomes = listOf(AckResult.TimedOut, AckResult.NotConnected, AckResult.Failed("WebSocket disconnected"))
        for (outcome in outcomes) {
            // Given - the INVITE-ACCEPT may have been queued on a socket that then dropped
            clearInvocations(messageRepository, contactRepository, naviaRepository)
            stubAcceptable(storedRecord())
            val world = AcceptWorld().apply { install() }
            whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(outcome)

            // When
            val result = repository().acceptInvitation(acceptRequest())

            // Then - no ACTIVE conversation, no contact, and the invitation stays acceptable
            assertEquals(
                "for $outcome",
                AcceptInvitationResult.Failed("INVITE-ACCEPT not confirmed by the mediator"),
                result,
            )
            assertTrue("for $outcome", world.conversations.values.all { it.status == ConversationStatus.PENDING })
            verify(messageRepository, never()).updateConversationStatusWithLock(any(), any(), any())
            verify(contactVerification, never()).activateShownInvite(any())
            verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
            verify(naviaRepository, never()).removeSecureData(eq("pending_connections"), eq(nonce))
            // and the accept stays recorded, for a retry or the next connect
            assertEquals("for $outcome", contactDid, world.recorded()?.optString("accepted_sender_did"))
        }
    }

    @Test
    fun `should end an accept whose requester the mediator does not know any more`() = runTest {
        // Given - the requester's app closed its DID while the request waited
        val repository = repository()
        repository.storePendingInvitation(invitation())
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        world.index(nonce to System.currentTimeMillis())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Nacked(NackCode.GONE, null))
        var cues = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.unconfirmedAccepts.collect { cues++ } }

        // When
        val result = repository.acceptInvitation(acceptRequest())

        // Then - nothing is left that could send it again
        assertEquals(AcceptInvitationResult.Rejected(InvitationRejectionReason.REQUESTER_GONE), result)
        assertEquals(0, cues)
        assertNull(world.recorded())
        assertEquals(emptyList<String>(), world.indexedNonces())
        assertTrue(world.conversations.isEmpty())
        assertTrue(repository.observePendingInvitations().first().isEmpty())
        verify(advertiser).advertiseLater(myDid)
    }

    @Test
    fun `should leave an accept sent from a held mailbox to that mailbox's link`() = runTest {
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.index(nonce to System.currentTimeMillis())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Acked)
        val repository = repository(mailboxes = MailboxHold { it == myDid })

        assertEquals(0, repository.resumeUnconfirmedAccepts { activated += it })
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())

        assertEquals(1, repository.resumeUnconfirmedAcceptsFrom(myDid) { activated += it })
    }

    @Test
    fun `should end a recorded accept to a requester that is gone when it is resumed`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.index(nonce to System.currentTimeMillis())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Nacked(NackCode.GONE, null))

        // When
        val committed = repository().resumeUnconfirmedAccepts { activated += it }

        // Then
        assertEquals(0, committed)
        assertNull(world.recorded())
        assertTrue(world.conversations.isEmpty())
    }

    @Test
    fun `should answer the second scan of a code after the first one's requester is gone`() = runTest {
        // Given - the requester deleted the waiting chat and scanned the code again
        val secondScan = "did:peer:2.EzSecondScan"
        val repository = repository()
        repository.storePendingInvitation(invitation())
        repository.storePendingInvitation(invitation(senderDid = secondScan))
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any()))
            .thenReturn(AckResult.Nacked(NackCode.GONE, null))
            .thenReturn(AckResult.Acked)

        // When
        val first = repository.acceptInvitation(acceptRequest())
        val waiting = repository.observePendingInvitations().first().map { it.senderDid }
        val second = repository.acceptInvitation(acceptRequest().copy(senderDid = secondScan))

        // Then
        assertEquals(AcceptInvitationResult.Rejected(InvitationRejectionReason.REQUESTER_GONE), first)
        assertEquals(listOf(secondScan), waiting)
        assertTrue("Expected Success but was $second", second is AcceptInvitationResult.Success)
        assertEquals(1, world.conversations.size)
    }

    @Test
    fun `should open the chat when the requester wrote in it before it was gone`() = runTest {
        // Given - an accept that did arrive, though its confirmation was lost
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.PENDING)
        world.withMessages += "conversation-1"
        world.index(nonce to System.currentTimeMillis())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.Nacked(NackCode.GONE, null))

        // When
        repository().resumeUnconfirmedAccepts { activated += it }

        // Then
        assertEquals(listOf("conversation-1"), activated)
        assertNull(world.recorded())
    }

    @Test
    fun `should send nothing when the accept cannot be recorded`() = runTest {
        // Given - the secure store refuses the update
        stubAcceptable(storedRecord())
        whenever(naviaRepository.updateSecureData(any(), any(), any()))
            .thenReturn(Result.Error(AppError.DatabaseError("store locked")))

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - an accept that went out unrecorded could never be finished
        assertEquals(AcceptInvitationResult.Failed("Could not record the accept"), result)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        verify(naviaRepository, never()).removeSecureData(eq("pending_connections"), eq(nonce))
        // and no hidden conversation is left behind that no record points at
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should create the hidden conversation on the next attempt when it was never written`() = runTest {
        // Given - the accept was recorded, but the process died before its conversation was written
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.index(nonce to System.currentTimeMillis())

        // When the outbox resumes it
        val committed = repository().resumeUnconfirmedAccepts { activated += it }

        // Then - the row is written then, and the accept commits on it
        assertEquals(1, committed)
        val row = world.conversations.values.single()
        assertEquals(ConversationStatus.ACTIVE, row.status)
        assertEquals(listOf(row.id), activated)
        assertEquals(contactDid, row.participants.single { !it.isCurrentUser }.userId)
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    @Test
    fun `should accept on a retry after the first INVITE-ACCEPT went unconfirmed`() = runTest {
        // Given - the first confirmation times out, the second arrives
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any()))
            .thenReturn(AckResult.TimedOut)
            .thenReturn(AckResult.Acked)
        val repository = repository()

        // When the user taps Accept again after the error
        val first = repository.acceptInvitation(acceptRequest())
        val second = repository.acceptInvitation(acceptRequest())

        // Then - the retry goes through against the nonce the first attempt kept
        assertEquals(AcceptInvitationResult.Failed("INVITE-ACCEPT not confirmed by the mediator"), first)
        assertTrue("Expected Success but was $second", second is AcceptInvitationResult.Success)
        verify(webSocketRepository, times(2)).sendRoutedAndConfirm(any(), any())
        // on the conversation the first attempt recorded, not a second one
        verify(messageRepository, times(1)).createConversation(any())
        assertEquals(setOf((second as AcceptInvitationResult.Success).conversationId), world.conversations.keys)
        assertEquals(ConversationStatus.ACTIVE, world.conversations.getValue(second.conversationId).status)
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    @Test
    fun `should refuse an accept for another scan of the code once one is recorded`() = runTest {
        // Given - the same QR code scanned twice; the first scan's accept went out unconfirmed
        val firstScanDid = "did:peer:2.EzFirstScanPairwiseDid"
        stubAcceptable(
            JSONObject(storedRecord()).apply {
                put("accepted_sender_did", firstScanDid)
                put("accepted_sender_name", "Bojana")
            }.toString(),
        )

        // When the second scan's invitation is accepted
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the first may already be live on the scanner, so the second is never answered
        assertEquals(AcceptInvitationResult.Rejected(InvitationRejectionReason.ANOTHER_SCAN_ACCEPTED), result)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        verify(messageRepository, never()).createConversation(any())
        verify(naviaRepository, never()).updateSecureData(any(), any(), any())
    }

    @Test
    fun `should land on the existing conversation when the accept was committed meanwhile`() = runTest {
        // Given - the outbox committed the accept while the modal still showed the invitation
        stubAcceptable(null)
        val world = AcceptWorld().apply { install() }
        world.store.clear()
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.ACTIVE)

        // When the user taps Accept again
        val result = repository().acceptInvitation(acceptRequest())

        // Then - it is the same accept, not an invitation that is no longer valid
        assertEquals(AcceptInvitationResult.Success("conversation-1", alreadyAccepted = true), result)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should burn the nonce without a second send when the accept went ACTIVE before the process died`() = runTest {
        // Given - the accept is still recorded, but its conversation already went ACTIVE
        stubAcceptable(storedRecord())
        val world = AcceptWorld(
            JSONObject(storedRecord()).apply { put("accepted_sender_did", contactDid) }.toString(),
        ).apply { install() }
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.ACTIVE)

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - no second row, no second INVITE-ACCEPT, and the nonce is burned
        assertEquals(AcceptInvitationResult.Success("conversation-1", alreadyAccepted = true), result)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        verify(messageRepository, never()).createConversation(any())
        assertNull("Expected the nonce to be burned", world.recorded())
        // and the contact is stored again, since the process may have died before it was
        verify(contactRepository).upsertDirectContact(
            conversationId = eq("conversation-1"),
            peerDid = eq(contactDid),
            displayName = eq("Bojana"),
        )
    }

    @Test
    fun `should wait out the grace of a reconnect window before sending the INVITE-ACCEPT`() = runTest {
        // Given - the socket is re-authenticating when the user taps Accept
        stubAcceptable(storedRecord())
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        val socketBack = CompletableDeferred<Boolean>()
        whenever(webSocketRepository.awaitConnected(any())).doSuspendableAnswer { socketBack.await() }
        val repository = repository()

        // When
        val accept = async { repository.acceptInvitation(acceptRequest()) }
        runCurrent()

        // Then - it waits the grace of a network action for the socket, and sends nothing meanwhile
        verify(webSocketRepository).awaitConnected(AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())

        // and once the socket authenticates, the INVITE-ACCEPT goes out and the accept completes
        socketBack.complete(true)
        val result = accept.await()
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(webSocketRepository).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should send the accept of a mailbox invite on the mailbox's own link, with the main socket down and left down`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed-jwe").copy(via = myDid)))
        val mainSocket: WebSocketManager = mock()
        whenever(mainSocket.isConnected).thenReturn(MutableStateFlow(false))
        val links: MailboxLinks = mock()
        whenever(links.owns(myDid)).thenReturn(true)
        whenever(links.sendVia(eq(myDid), any(), any())).thenReturn(AckResult.Acked)

        // When
        val result = repository(webSocketRepository = WebSocketRepositoryImpl(mainSocket) { links }).acceptInvitation(acceptRequest())

        // Then
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(links).sendVia(eq(myDid), any(), any())
        verify(mainSocket, never()).connect()
        verify(mainSocket, never()).sendRouted(any(), any())
        verify(settler, never()).bringUpIfUnwanted()
    }

    @Test
    fun `should dial the main socket for an answer that waited while the socket was let go`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        var up = false
        whenever(webSocketRepository.awaitConnected(any())).thenAnswer { up }
        whenever(settler.bringUpIfUnwanted()).thenAnswer { up = true }

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        verify(settler).stopDraining()
    }

    @Test
    fun `should finish the accept sent from the mailbox whose link came up, and leave another mailbox's alone`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        val now = System.currentTimeMillis()
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.store[secondNonce] = JSONObject(recordWithAccept(recordNonce = secondNonce)).put("my_pairwise_did", secondPairwiseDid).toString()
        world.index(nonce to now, secondNonce to now)
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenAnswer { routed("packed-jwe").copy(via = it.getArgument(1)) }
        val mainSocket: WebSocketManager = mock()
        whenever(mainSocket.isConnected).thenReturn(MutableStateFlow(false))
        val links: MailboxLinks = mock()
        whenever(links.owns(any())).thenReturn(true)
        whenever(links.sendVia(any(), any(), any())).thenReturn(AckResult.Acked)

        // When
        val committed = repository(webSocketRepository = WebSocketRepositoryImpl(mainSocket) { links }).resumeUnconfirmedAcceptsFrom(myDid) { activated += it }

        // Then
        assertEquals(1, committed)
        verify(links).sendVia(eq(myDid), any(), any())
        verify(links, never()).sendVia(eq(secondPairwiseDid), any(), any())
        verify(mainSocket, never()).sendRouted(any(), any())
        assertTrue(world.store.containsKey(secondNonce))
    }

    @Test
    fun `should fail without sending or committing when the socket stays down`() = runTest {
        // Given - no authenticated socket once the connection check's grace is over
        stubAcceptable(storedRecord())
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - it needs a connection before anything is packed, and nothing is recorded either
        assertEquals(AcceptInvitationResult.NeedsConnection, result)
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(messageRepository, never()).createConversation(any())
        verify(naviaRepository, never()).updateSecureData(any(), any(), any())
        verify(naviaRepository, never()).removeSecureData(eq("pending_connections"), eq(nonce))
    }

    @Test
    fun `should fail without sending when the socket drops after the connection check`() = runTest {
        // Given - the socket is up for the check and gone when the send budget is spent
        stubAcceptable(storedRecord())
        whenever(webSocketRepository.awaitConnected(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)).thenReturn(false)

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then
        assertEquals(AcceptInvitationResult.Failed("WebSocket not connected"), result)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should propagate cancellation while the INVITE-ACCEPT awaits the mediator and keep the nonce`() = runTest {
        // Given - the modal's scope is cancelled during the wait
        stubAcceptable(storedRecord())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any()))
            .thenThrow(CancellationException("modal scope cancelled"))

        // When
        val outcome = runCatching { repository().acceptInvitation(acceptRequest()) }

        // Then
        val thrown = outcome.exceptionOrNull()
        assertTrue("Expected CancellationException but was $outcome", thrown is CancellationException)
        verify(messageRepository, never()).updateConversationStatusWithLock(any(), any(), any())
        verify(contactVerification, never()).activateShownInvite(any())
        verify(naviaRepository, never()).removeSecureData(eq("pending_connections"), eq(nonce))
    }

    @Test
    fun `should log an unconfirmed INVITE-ACCEPT as fixed text with no DID in it`() = runTest {
        // Given - the failure reason could quote anything, so it stays out of the log
        stubAcceptable(storedRecord())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any()))
            .thenReturn(AckResult.Failed("WebSocket disconnected"))

        // When
        repository().acceptInvitation(acceptRequest())

        // Then - Logger.w writes in release builds as well
        val warnings = ShadowLog.getLogsForTag("INVITE_FLOW_SENDER").filter { it.type == Log.WARN }.map { it.msg }
        assertEquals(
            listOf("INVITE-ACCEPT not confirmed by the mediator (connection lost) - kept for a retry"),
            warnings,
        )
    }

    // resumeUnconfirmedAccepts

    @Test
    fun `should send again and commit an accept that was recorded but never confirmed`() = runTest {
        // Given - an accept left unconfirmed, its hidden conversation, and the modal long gone
        stubAcceptable(storedRecord())
        val world = AcceptWorld(
            JSONObject(storedRecord()).apply {
                put("accepted_sender_did", contactDid)
                put("accepted_sender_name", "Bojana")
            }.toString(),
        ).apply { install() }
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.PENDING)
        givenPendingIndex(nonce to System.currentTimeMillis())

        // When the connection authenticates again
        val committed = repository().resumeUnconfirmedAccepts { activated += it }

        // Then - the same accept goes out again, packed on the open Navia, and commits on the row
        // it recorded, which is reported as active
        assertEquals(1, committed)
        assertEquals(listOf("conversation-1"), activated)
        verify(naviaManager).packRoutedIfOpen(any(), eq(myDid), eq(contactDid))
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository).sendRoutedAndConfirm(any(), any())
        verify(messageRepository, never()).createConversation(any())
        assertEquals(ConversationStatus.ACTIVE, world.conversations.getValue("conversation-1").status)
        verify(contactRepository).upsertDirectContact(
            conversationId = eq("conversation-1"),
            peerDid = eq(contactDid),
            displayName = eq("Bojana"),
        )
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    @Test
    fun `should keep an accept the mediator still does not confirm for the next connect`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        val world = AcceptWorld(
            JSONObject(storedRecord()).apply { put("accepted_sender_did", contactDid) }.toString(),
        ).apply { install() }
        givenPendingIndex(nonce to System.currentTimeMillis())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.TimedOut)

        // When
        val committed = repository().resumeUnconfirmedAccepts { activated += it }

        // Then
        assertEquals(0, committed)
        assertEquals(emptyList<String>(), activated)
        assertEquals(contactDid, world.recorded()?.optString("accepted_sender_did"))
    }

    @Test
    fun `should report a committed accept before a cancellation at the next one can lose it`() = runTest {
        // Given - two unconfirmed accepts, and the connection drops while the second one waits
        // for the mediator
        val now = System.currentTimeMillis()
        val secondScannerDid = "did:peer:2.Ez6LSsecondScannerDid000000000000000000000000000000"
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.PENDING)
        world.store[secondNonce] = JSONObject(storedRecord(pairwiseDid = secondPairwiseDid)).apply {
            put("nonce", secondNonce)
            put("accepted_sender_did", secondScannerDid)
            put("accepted_sender_name", "Ana")
            put("accepted_at", now)
        }.toString()
        world.index(nonce to now, secondNonce to now)
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any()))
            .thenReturn(AckResult.Acked)
            .thenThrow(CancellationException("connection dropped"))

        // When
        val outcome = runCatching { repository().resumeUnconfirmedAccepts { activated += it } }

        // Then - the pass ends with the cancellation, and the first accept was already reported
        assertTrue("Expected CancellationException but was $outcome", outcome.exceptionOrNull() is CancellationException)
        assertEquals(listOf("conversation-1"), activated)
        assertEquals(ConversationStatus.ACTIVE, world.conversations.getValue("conversation-1").status)
    }

    @Test
    fun `should leave offers nobody accepted alone`() = runTest {
        // Given - an offered QR code with no accept recorded
        stubAcceptable(storedRecord())
        AcceptWorld().apply {
            install()
            index(nonce to System.currentTimeMillis())
        }

        // When
        val committed = repository().resumeUnconfirmedAccepts { activated += it }

        // Then - nothing is sent
        assertEquals(0, committed)
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should still finish a recorded accept after its QR code expired`() = runTest {
        // Given - the QR code was scanned late in its life, the accept went unconfirmed, and the
        // device was not connected again before the QR code's TTL ran out. The scanner has been
        // live since the INVITE-ACCEPT reached it.
        val now = System.currentTimeMillis()
        val generatedAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60 * 60 * 1_000L
        val acceptedAt = generatedAt + AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept(createdAt = generatedAt, acceptedAt = acceptedAt)).apply { install() }
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.PENDING)
        world.index(nonce to generatedAt)

        // When the connection authenticates again
        val committed = repository().resumeUnconfirmedAccepts { activated += it }

        // Then - the accept still goes out and commits, so the scanner's messages show
        assertEquals(1, committed)
        verify(webSocketRepository).sendRoutedAndConfirm(any(), any())
        assertEquals(ConversationStatus.ACTIVE, world.conversations.getValue("conversation-1").status)
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    @Test
    fun `should accept the recorded sender again after the QR code expired`() = runTest {
        // Given - the same late accept, retried from the modal after the QR code's TTL
        val now = System.currentTimeMillis()
        val generatedAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept(createdAt = generatedAt, acceptedAt = now - 120_000L)).apply { install() }

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - it is the same accept, not a new use of an expired code
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    @Test
    fun `should still refuse any other sender once the QR code expired`() = runTest {
        // Given - an expired code whose accept is recorded for someone else
        val generatedAt = System.currentTimeMillis() - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        stubAcceptable(
            JSONObject(recordWithAccept(createdAt = generatedAt)).apply {
                put("accepted_sender_did", "did:peer:2.EzFirstScanPairwiseDid")
            }.toString(),
        )

        // When
        val result = repository().acceptInvitation(acceptRequest())

        // Then - the TTL still bounds every sender but the recorded one
        assertEquals(AcceptInvitationResult.Rejected(InvitationRejectionReason.EXPIRED), result)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should give up on a recorded accept once its own time runs out`() = runTest {
        // Given - an accept recorded longer ago than it is given to be finished
        val now = System.currentTimeMillis()
        val acceptedAt = now - AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS - 60_000L
        val generatedAt = acceptedAt - 60_000L
        stubAcceptable(storedRecord())
        AcceptWorld(recordWithAccept(createdAt = generatedAt, acceptedAt = acceptedAt)).apply {
            install()
            index(nonce to generatedAt)
        }
        val repository = repository()

        // When
        val committed = repository.resumeUnconfirmedAccepts { activated += it }
        val retried = repository.acceptInvitation(acceptRequest())

        // Then - nothing is sent, from the outbox or from a retry
        assertEquals(0, committed)
        assertEquals(AcceptInvitationResult.Rejected(InvitationRejectionReason.EXPIRED), retried)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
    }

    @Test
    fun `should not read the store to resume accepts while the socket is down`() = runTest {
        // Given - the app lock is disconnecting the socket
        stubAcceptable(storedRecord())
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // When
        val committed = repository().resumeUnconfirmedAccepts { activated += it }

        // Then - nothing could be confirmed, and a store read could reopen Navia behind the lock
        assertEquals(0, committed)
        verify(naviaRepository, never()).getSecureData(any(), any())
        verify(naviaManager, never()).getIfOpen(any(), any())
    }

    @Test
    fun `should resume an accept through Navia's IfOpen operations only`() = runTest {
        // Given - an unconfirmed accept, its hidden conversation and its index entry
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.PENDING)
        world.index(nonce to System.currentTimeMillis())

        // When the outbox resumes it in the background
        val committed = repository().resumeUnconfirmedAccepts { activated += it }

        // Then - it is sent and committed
        assertEquals(1, committed)
        assertEquals(ConversationStatus.ACTIVE, world.conversations.getValue("conversation-1").status)
        assertNull("Expected the nonce to be burned", world.recorded())
        assertEquals(emptyList<String>(), world.indexedNonces())
        // and the index, the record, the pack and the burn all went through the operations that
        // never open Navia
        verify(naviaManager).packRoutedIfOpen(any(), eq(myDid), eq(contactDid))
        verify(naviaManager).removeIfOpen("pending_connections", nonce)
        verifyNoInteractions(naviaRepository)
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(naviaManager, never()).get(any(), any())
        verify(naviaManager, never()).insert(any(), any(), any())
        verify(naviaManager, never()).update(any(), any(), any())
        verify(naviaManager, never()).remove(any(), any())
    }

    @Test
    fun `should leave a recorded accept untouched while Navia is closed`() = runTest {
        // Given - an unconfirmed accept, and the app lock has closed Navia under a connection
        // that is still up
        stubAcceptable(storedRecord())
        val record = recordWithAccept()
        val world = AcceptWorld(record).apply { install() }
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.PENDING)
        world.index(nonce to System.currentTimeMillis())
        world.naviaOpen = false
        val repository = repository()
        var cued = false
        backgroundScope.launch { repository.unconfirmedAccepts.collect { cued = true } }
        runCurrent()

        // When the outbox runs
        val committed = repository.resumeUnconfirmedAccepts { activated += it }
        runCurrent()

        // Then - nothing is sent, written or retried, and Navia was never asked to open
        assertEquals(0, committed)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        assertEquals(record, world.store[nonce])
        assertEquals(listOf(nonce), world.indexedNonces())
        assertEquals(ConversationStatus.PENDING, world.conversations.getValue("conversation-1").status)
        verify(messageRepository, never()).createConversation(any())
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
        assertFalse("Expected no retry cue", cued)
        verifyNoInteractions(naviaRepository)

        // And once Navia is open again, the next pass finishes the accept
        world.naviaOpen = true
        assertEquals(1, repository.resumeUnconfirmedAccepts { activated += it })
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    @Test
    fun `should send nothing and keep the record when Navia closes before the INVITE-ACCEPT is packed`() = runTest {
        // Given - Navia closes between the record read and the pack
        stubAcceptable(storedRecord())
        val record = recordWithAccept()
        val world = AcceptWorld(record).apply { install() }
        world.index(nonce to System.currentTimeMillis())
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenAnswer { throw NaviaClosedException() }
        val repository = repository()
        var cued = false
        backgroundScope.launch { repository.unconfirmedAccepts.collect { cued = true } }
        runCurrent()

        // When
        val committed = repository.resumeUnconfirmedAccepts { activated += it }
        runCurrent()

        // Then - the pass stops before anything is written or sent
        assertEquals(0, committed)
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        verify(messageRepository, never()).createConversation(any())
        assertEquals(record, world.store[nonce])
        assertFalse("Expected no retry cue", cued)
        verifyNoInteractions(naviaRepository)
    }

    @Test
    fun `should finish without a second send when Navia closed before the nonce was burned`() = runTest {
        // Given - the app lock closes Navia while the mediator's confirmation is on its way
        stubAcceptable(storedRecord())
        val world = AcceptWorld(recordWithAccept()).apply { install() }
        world.conversations["conversation-1"] = directConversation("conversation-1", ConversationStatus.PENDING)
        world.index(nonce to System.currentTimeMillis())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenAnswer {
            world.naviaOpen = false
            AckResult.Acked
        }
        val repository = repository()
        var cued = false
        backgroundScope.launch { repository.unconfirmedAccepts.collect { cued = true } }
        runCurrent()

        // When
        val first = repository.resumeUnconfirmedAccepts { activated += it }
        runCurrent()

        // Then - the conversation is live, the record and its nonce are kept, and no retry is cued
        assertEquals(0, first)
        assertEquals(emptyList<String>(), activated)
        assertEquals(ConversationStatus.ACTIVE, world.conversations.getValue("conversation-1").status)
        assertEquals(contactDid, world.recorded()?.optString("accepted_sender_did"))
        assertFalse("Expected no retry cue", cued)

        // When Navia is open again on the next connection
        world.naviaOpen = true
        val second = repository.resumeUnconfirmedAccepts { activated += it }

        // Then - the accept is finished without the INVITE-ACCEPT going out again, and reported
        assertEquals(1, second)
        assertEquals(listOf("conversation-1"), activated)
        verify(webSocketRepository, times(1)).sendRoutedAndConfirm(any(), any())
        assertNull("Expected the nonce to be burned", world.recorded())
        verifyNoInteractions(naviaRepository)
    }

    @Test
    fun `should signal an accept the mediator did not confirm`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        AcceptWorld().apply { install() }
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).thenReturn(AckResult.TimedOut)
        val repository = repository()
        val signal = async { repository.unconfirmedAccepts.first() }
        runCurrent()

        // When
        repository.acceptInvitation(acceptRequest())

        // Then - the outbox is asked to try again without waiting for a reconnect
        assertEquals(Unit, withTimeoutOrNull(1_000) { signal.await() })
    }

    @Test
    fun `should finish an unconfirmed accept while the socket stays connected`() = runTest {
        // Given - the outbox running on an authenticated connection that stays up
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        world.index(nonce to System.currentTimeMillis())
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any()))
            .thenReturn(AckResult.TimedOut)
            .thenReturn(AckResult.Acked)
        val repository = repository()
        backgroundScope.launch { ResumeUnconfirmedInviteAcceptsUseCase(repository, mock(), mock(), backgroundScope).resumeUntilCancelled() }
        runCurrent()

        // When the user's accept times out behind a decode backlog, and they dismiss the modal
        val result = repository.acceptInvitation(acceptRequest())
        assertEquals(AcceptInvitationResult.Failed("INVITE-ACCEPT not confirmed by the mediator"), result)

        // Then - no reconnect comes, but after the retry delay the accept goes out again
        advanceTimeBy(AppConstants.Invite.UNCONFIRMED_ACCEPT_RETRY_DELAY_MS - 1)
        runCurrent()
        verify(webSocketRepository, times(1)).sendRoutedAndConfirm(any(), any())
        advanceTimeBy(2)
        runCurrent()
        verify(webSocketRepository, times(2)).sendRoutedAndConfirm(any(), any())
        // and commits on the row the first attempt recorded
        val row = world.conversations.values.single()
        assertEquals(ConversationStatus.ACTIVE, row.status)
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    @Test
    fun `should finish a confirmed accept whose conversation was not activated while the socket stays connected`() = runTest {
        assertConfirmedAcceptRetriedWhileConnected(expectedFailure = "Could not activate the conversation") { false }
    }

    @Test
    fun `should finish a confirmed accept whose activation threw while the socket stays connected`() = runTest {
        assertConfirmedAcceptRetriedWhileConnected(expectedFailure = "Failed to accept the invitation: SQLiteDatabaseLockedException") {
            throw SQLiteDatabaseLockedException("database is locked")
        }
    }

    /**
     * The mediator confirms the INVITE-ACCEPT, so the scanner is live on it, but the first
     * activation of its conversation fails as [failActivation] does. No reconnect comes: the
     * outbox has to send it again after the retry delay, and commit it on the same row.
     */
    private suspend fun TestScope.assertConfirmedAcceptRetriedWhileConnected(
        expectedFailure: String,
        failActivation: () -> Boolean,
    ) {
        // Given - the outbox running on an authenticated connection that stays up
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        world.index(nonce to System.currentTimeMillis())
        world.nextStatusUpdate = failActivation
        val repository = repository()
        backgroundScope.launch { ResumeUnconfirmedInviteAcceptsUseCase(repository, mock(), mock(), backgroundScope).resumeUntilCancelled() }
        runCurrent()

        // When the mediator confirms the user's accept, but its conversation does not go ACTIVE
        val result = repository.acceptInvitation(acceptRequest())
        assertEquals(AcceptInvitationResult.Failed(expectedFailure), result)

        // Then - after the retry delay the accept goes out again
        advanceTimeBy(AppConstants.Invite.UNCONFIRMED_ACCEPT_RETRY_DELAY_MS - 1)
        runCurrent()
        verify(webSocketRepository, times(1)).sendRoutedAndConfirm(any(), any())
        advanceTimeBy(2)
        runCurrent()
        verify(webSocketRepository, times(2)).sendRoutedAndConfirm(any(), any())
        // and commits on the row the first attempt recorded
        val row = world.conversations.values.single()
        assertEquals(ConversationStatus.ACTIVE, row.status)
        assertNull("Expected the nonce to be burned", world.recorded())
    }

    private fun directConversation(id: String, status: ConversationStatus) = Conversation(
        id = id,
        name = null,
        participants = listOf(
            Participant(contactDid, "Bojana", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
            Participant(myDid, "Sara", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.DIRECT,
        status = status,
        avatarUrl = null,
    )

    // QR round trip

    @Test
    fun `should mint a QR payload its own scanner accepts`() = runTest {
        // Given - display names longer than the scanner's limit, one with an emoji across it
        stubInviteGeneration()
        val capped = mapOf("N".repeat(120) to "N".repeat(64), "N".repeat(63) + "😀😀" to "N".repeat(63), "😀".repeat(40) to "😀".repeat(32))
        for ((longName, expected) in capped) {
            // When
            val generated = repository().generateInviteLink(longName)

            // Then - the generator must never mint a code its own scanner would reject
            assertTrue("Expected success but was $generated", generated.isSuccess)
            val payload = generated.getOrThrow()

            val scanner = QrScanRepositoryImpl(mock())
            val validation = scanner.validateConnectionCode(payload)
            assertTrue(validation is Result.Success)
            assertTrue("Scanner rejected our own QR payload: $payload", (validation as Result.Success).data)

            // and the name is capped rather than the whole payload being refused
            assertEquals(expected, JSONObject(payload).getString("name"))
        }
    }

    @Test
    fun `should keep an expired offer whose accept can still be finished when sweeping`() = runTest {
        // Given - two expired offers: one with an accept still being finished, one nobody accepted
        val now = System.currentTimeMillis()
        val generatedAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        stubInviteGeneration()
        val world = AcceptWorld(recordWithAccept(createdAt = generatedAt, acceptedAt = now - 120_000L)).apply { install() }
        world.store[secondNonce] = JSONObject(storedRecord(createdAt = generatedAt)).put("nonce", secondNonce).toString()
        world.index(nonce to generatedAt, secondNonce to generatedAt)

        // When the next invite sweeps
        val generated = repository().generateInviteLink("Sara")

        // Then - only the offer nobody accepted goes; the accept keeps its record for the outbox
        assertTrue("Expected success but was $generated", generated.isSuccess)
        assertTrue("Expected the accepted record to be kept", world.store.containsKey(nonce))
        assertFalse("Expected the unaccepted record to be swept", world.store.containsKey(secondNonce))
        assertTrue(nonce in world.indexedNonces())
        assertFalse(secondNonce in world.indexedNonces())
    }

    @Test
    fun `should keep an expired offer whose record could not be read when sweeping`() = runTest {
        // Given - two expired offers: one with an accept still being finished, whose record the
        // store fails to read this once, and one nobody accepted
        val now = System.currentTimeMillis()
        val generatedAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        stubInviteGeneration()
        val world = AcceptWorld(recordWithAccept(createdAt = generatedAt, acceptedAt = now - 120_000L)).apply { install() }
        world.store[secondNonce] = JSONObject(storedRecord(createdAt = generatedAt)).put("nonce", secondNonce).toString()
        world.index(nonce to generatedAt, secondNonce to generatedAt)
        world.failNextReadOf = nonce

        // When the next invite sweeps
        val generated = repository().generateInviteLink("Sara")

        // Then - a record the sweep could not read may hold a live accept, so it stays, with its
        // index entry, for the outbox and a later sweep; the offer nobody accepted still goes
        assertTrue("Expected success but was $generated", generated.isSuccess)
        assertNull("Expected the sweep to hit the failed read", world.failNextReadOf)
        assertTrue("Expected the unread record to be kept", world.store.containsKey(nonce))
        assertTrue(nonce in world.indexedNonces())
        assertFalse("Expected the unaccepted record to be swept", world.store.containsKey(secondNonce))
        assertFalse(secondNonce in world.indexedNonces())
    }

    @Test
    fun `should drop an invite nobody answered once a later connection has brought what waited for it`() = runTest {
        // Given
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        val repository = repository()
        val since = System.currentTimeMillis()
        val tooOld = since - AppConstants.Invite.INVITE_KEY_TTL_MS - 1
        world.store["unanswered"] = JSONObject(storedRecord(createdAt = tooOld)).put("nonce", "unanswered").toString()
        world.store["requested"] = JSONObject(storedRecord(createdAt = tooOld)).put("nonce", "requested").toString()
        world.store["accepted"] = recordWithAccept(createdAt = tooOld, recordNonce = "accepted")
        world.store["elsewhere"] = JSONObject(storedRecord(pairwiseDid = secondPairwiseDid, createdAt = tooOld)).put("nonce", "elsewhere").toString()
        val code = JSONObject(storedRecord(pairwiseDid = secondPairwiseDid, createdAt = tooOld)).put("nonce", "code")
        world.store["code"] = code.put("kind", "code").put("expires_at", since).toString()
        world.store["open"] = JSONObject(storedRecord(createdAt = tooOld + 60_000)).put("nonce", "open").toString()
        world.index(*listOf("unanswered", "requested", "accepted", "elsewhere", "code").map { it to tooOld }.toTypedArray(), "open" to tooOld + 60_000)
        repository.storePendingInvitation(invitation(inviteId = "requested"))

        // Then only those that have had their time and hold no accept wait
        assertEquals(listOf(myDid, myDid, secondPairwiseDid, secondPairwiseDid), repository.waitingInviteDids())

        // When
        val dropped = repository.dropUnansweredInvites(since) { it == myDid }

        // Then
        assertEquals(listOf(myDid), dropped)
        assertEquals(listOf("requested", "accepted", "elsewhere", "code", "open"), world.indexedNonces())
        assertFalse("unanswered" in world.store)
    }

    @Test
    fun `should skip the sweep while an accept is in flight`() = runTest {
        // Given - an accept waiting on the mediator, and an expired offer nobody accepted
        val generatedAt = System.currentTimeMillis() - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        stubInviteGeneration()
        stubAcceptable(storedRecord())
        val world = AcceptWorld().apply { install() }
        world.store[secondNonce] = JSONObject(storedRecord(createdAt = generatedAt)).put("nonce", secondNonce).toString()
        world.index(nonce to System.currentTimeMillis(), secondNonce to generatedAt)
        val confirmation = CompletableDeferred<AckResult>()
        whenever(webSocketRepository.sendRoutedAndConfirm(any(), any())).doSuspendableAnswer { confirmation.await() }
        val repository = repository()
        val accept = async { repository.acceptInvitation(acceptRequest()) }
        runCurrent()

        // When the user generates another invite meanwhile
        val generated = repository.generateInviteLink("Sara")

        // Then - the invite is made, but nothing is swept under the accept, which reads and
        // writes records the sweep could otherwise delete between its read and its delete
        assertTrue("Expected success but was $generated", generated.isSuccess)
        assertTrue(world.store.containsKey(secondNonce))
        confirmation.complete(AckResult.Acked)
        assertTrue(accept.await() is AcceptInvitationResult.Success)
    }

    @Test
    fun `should keep a new offer in the index when a nonce is burned at the same time`() = runTest {
        // Given - an offer about to be burned, whose index write is slow, while a new offer is made
        val now = System.currentTimeMillis()
        stubInviteGeneration()
        val world = AcceptWorld().apply { install() }
        world.index(nonce to now)
        val newOfferIndexed = CompletableDeferred<Unit>()
        // The burn's index write waits for the new offer to finish, up to a second: without a
        // lock the new offer reads the index, writes it, and the burn then overwrites that write
        world.beforeNextIndexUpdate = { withTimeoutOrNull(1_000) { newOfferIndexed.await() } }
        val repository = repository()

        // When
        val burn = async { repository.deletePendingConnection(nonce) }
        val offer = async { repository.generateInviteLink("Sara").also { newOfferIndexed.complete(Unit) } }
        burn.await()
        val generated = offer.await()

        // Then - the burned nonce is gone from the index, and the new one is in it
        assertTrue("Expected success but was $generated", generated.isSuccess)
        val newNonce = JSONObject(generated.getOrThrow()).getString("nonce")
        assertEquals(listOf(newNonce), world.indexedNonces())
    }

    @Test
    fun `should delete the pending connection so a nonce cannot be replayed`() = runTest {
        // Given
        whenever(naviaRepository.getSecureData(eq("pending_connections"), eq(nonce))).thenReturn(Result.Success(storedRecord()))
        whenever(naviaRepository.removeSecureData(eq("pending_connections"), eq(nonce)))
            .thenReturn(Result.Success(Unit))

        // When
        val result = repository().deletePendingConnection(nonce)

        // Then
        assertTrue(result.isSuccess)
        verify(naviaRepository).removeSecureData("pending_connections", nonce)
    }

    // receive DIDs on offer

    private val secondNonce = "4e07408562bedb8b60ce05c1decfe3ad"
    private val secondPairwiseDid = "did:peer:2.Ez6LSsecondPairwiseDid00000000000000000000000000000"

    /** Stubs the pending-connection index with [entries] (nonce to index timestamp). */
    private suspend fun givenPendingIndex(vararg entries: Pair<String, Long>) {
        whenever(naviaRepository.getSecureData(eq("pending_connections"), eq(PENDING_INDEX)))
            .thenReturn(Result.Success(indexPayload(*entries)))
        // doReturn: stubbing through the call itself would run an installed answer that throws for
        // a key the store does not hold yet
        doReturn(indexPayload(*entries)).whenever(naviaManager).getIfOpen(eq("pending_connections"), eq(PENDING_INDEX))
    }

    /** The pending index as the repository stores it, with [entries] as nonce to index timestamp. */
    private fun indexPayload(vararg entries: Pair<String, Long>): String = JSONObject().apply {
        put(
            "entries",
            org.json.JSONArray().apply {
                entries.forEach { (entryNonce, timestamp) ->
                    put(
                        JSONObject().apply {
                            put("nonce", entryNonce)
                            put("timestamp", timestamp)
                        },
                    )
                }
            },
        )
    }.toString()

    /** Stubs the stored pending connection under [recordNonce]. */
    private suspend fun givenPendingRecord(recordNonce: String, pairwiseDid: String, createdAt: Long) {
        val record = JSONObject().apply {
            put("my_pairwise_did", pairwiseDid)
            put("my_server_did", "did:peer:2.EzServerDid")
            put("nonce", recordNonce)
            put("contact_name", "Sara")
            put("timestamp", createdAt)
        }.toString()
        whenever(naviaRepository.getSecureData(eq("pending_connections"), eq(recordNonce)))
            .thenReturn(Result.Success(record))
    }

    @Test
    fun `should list the pairwise DID of every pending invite that has not expired`() = runTest {
        // Given two QR codes on offer
        val now = System.currentTimeMillis()
        givenPendingIndex(nonce to now, secondNonce to now)
        givenPendingRecord(nonce, myDid, now)
        givenPendingRecord(secondNonce, secondPairwiseDid, now)

        // When
        val dids = repository().pendingInviteDids()

        // Then a scanner may still answer either one, so both need a route
        assertEquals(listOf(myDid, secondPairwiseDid), dids)
    }

    @Test
    fun `should leave an expired pending invite out of the listed DIDs`() = runTest {
        // Given an index entry that looks fresh over a record that is past the TTL
        val now = System.currentTimeMillis()
        val expiredAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        givenPendingIndex(nonce to now, secondNonce to now)
        givenPendingRecord(nonce, myDid, expiredAt)
        givenPendingRecord(secondNonce, secondPairwiseDid, now)

        // When
        val dids = repository().pendingInviteDids()

        // Then the record's own timestamp decides: an INVITE against it would be refused anyway
        assertEquals(listOf(secondPairwiseDid), dids)
    }

    @Test
    fun `should not read the record of an entry whose index timestamp has expired`() = runTest {
        // Given an index entry past the TTL that nothing has swept yet
        val now = System.currentTimeMillis()
        givenPendingIndex(nonce to 0L, secondNonce to now)
        givenPendingRecord(secondNonce, secondPairwiseDid, now)

        // When
        val dids = repository().pendingInviteDids()

        // Then the expired entry costs no secure-store read on the reconnect path
        assertEquals(listOf(secondPairwiseDid), dids)
        verify(naviaRepository, never()).getSecureData("pending_connections", nonce)
    }

    @Test
    fun `should list the pairwise DID of an accept still being finished after its QR code expired`() = runTest {
        // Given an expired offer whose recorded accept can still be finished
        val now = System.currentTimeMillis()
        val generatedAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        givenPendingIndex(nonce to generatedAt)
        whenever(naviaRepository.getSecureData(eq("pending_connections"), eq(nonce)))
            .thenReturn(Result.Success(recordWithAccept(createdAt = generatedAt, acceptedAt = now - 120_000L)))

        // When
        val dids = repository().pendingInviteDids()

        // Then its scanner may already be writing to that DID, so it keeps a route
        assertEquals(listOf(myDid), dids)
    }

    @Test
    fun `should list no DIDs when no invite is pending`() = runTest {
        // Given
        whenever(naviaRepository.getSecureData(any(), any())).thenReturn(Result.Success(null))

        // When / Then
        assertTrue(repository().pendingInviteDids().isEmpty())
    }

    @Test
    fun `should list DIDs without rewriting the pending index`() = runTest {
        // Given an index holding one expired and one live entry
        val now = System.currentTimeMillis()
        givenPendingIndex(nonce to 0L, secondNonce to now)
        givenPendingRecord(secondNonce, secondPairwiseDid, now)

        // When
        repository().pendingInviteDids()

        // Then nothing is written: the index has no lock, and only a sweep rewrites it
        verify(naviaRepository, never()).updateSecureData(any(), any(), any())
        verify(naviaRepository, never()).storeSecureData(any(), any(), any())
        verify(naviaRepository, never()).removeSecureData(any(), any())
    }

    private fun invitation(inviteId: String = nonce, senderDid: String = contactDid, timestamp: Long = System.currentTimeMillis()) = ConnectionInvitation(
        inviteId = inviteId,
        senderName = "Sara",
        senderDid = senderDid,
        receiverDid = myDid,
        timestamp = timestamp,
    )

    @Test
    fun `should store an incoming invitation once, however often the frame is replayed`() = runTest {
        // Given
        givenPendingRecord(nonce, myDid, System.currentTimeMillis())
        val repository = repository()

        // When - the INVITE handler runs twice over the same frame
        val first = repository.storePendingInvitation(invitation())
        val second = repository.storePendingInvitation(invitation())

        // Then - the second run stored nothing and said so, so the user is not notified twice
        assertTrue(first)
        assertFalse(second)
        assertEquals(listOf(invitation().copy(timestamp = 0)), repository.observePendingInvitations().first().map { it.copy(timestamp = 0) })
    }

    @Test
    fun `should keep two scans of one QR code apart, by their senders`() = runTest {
        // Given
        givenPendingRecord(nonce, myDid, System.currentTimeMillis())
        val repository = repository()

        // When
        repository.storePendingInvitation(invitation(senderDid = contactDid))
        repository.storePendingInvitation(invitation(senderDid = "did:peer:2.EzOther"))

        // Then
        assertEquals(2, repository.observePendingInvitations().first().size)
    }

    @Test
    fun `should remove one invitation when the user ignores it, and leave the other scan`() = runTest {
        // Given
        givenPendingRecord(nonce, myDid, System.currentTimeMillis())
        val repository = repository()
        repository.storePendingInvitation(invitation(senderDid = contactDid))
        repository.storePendingInvitation(invitation(senderDid = "did:peer:2.EzOther"))

        // When
        repository.removePendingInvitation(nonce, contactDid)

        // Then
        assertEquals(listOf("did:peer:2.EzOther"), repository.observePendingInvitations().first().map { it.senderDid })
    }

    @Test
    fun `should drop the invitations stored for a nonce when its pending connection is deleted`() = runTest {
        // Given - two scans of one code wait for the accept modal, and another code has one
        whenever(naviaRepository.getSecureData(eq("pending_connections"), eq(nonce))).thenReturn(Result.Success(storedRecord(pairwiseDid = secondPairwiseDid)))
        whenever(naviaRepository.removeSecureData(eq("pending_connections"), eq(nonce))).thenReturn(Result.Success(Unit))
        givenPendingRecord("another-code", secondPairwiseDid, System.currentTimeMillis())
        val repository = repository(mock())
        repository.storePendingInvitation(invitation(senderDid = contactDid))
        repository.storePendingInvitation(invitation(senderDid = "did:peer:2.EzOther"))
        repository.storePendingInvitation(invitation(inviteId = "another-code"))

        // When - a known contact's scan burns the nonce
        assertTrue(repository.deletePendingConnection(nonce).isSuccess)

        // Then - no modal offers an accept that could only fail
        assertEquals(listOf("another-code"), repository.observePendingInvitations().first().map { it.inviteId })
    }

    @Test
    fun `should still accept a request that waited two days for an answer`() = runTest {
        // Given - it came to a link made three days ago
        val day = 24 * 60 * 60 * 1_000L
        val now = System.currentTimeMillis()
        val repository = repository()
        repository.storePendingInvitation(invitation(timestamp = now - 2 * day))
        stubAcceptable(storedRecord(createdAt = now - 3 * day))

        // When
        val listed = repository.observePendingInvitations().first()
        val result = repository.acceptInvitation(acceptRequest())

        // Then
        assertEquals(listOf(nonce), listed.map { it.inviteId })
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
    }

    @Test
    fun `should drop a request once its pending connection has ended`() = runTest {
        // Given - one request whose record is past its time, one whose record is gone, one still live
        val now = System.currentTimeMillis()
        val repository = repository()
        listOf("expired", "gone", nonce).forEach { repository.storePendingInvitation(invitation(inviteId = it)) }
        givenPendingRecord("expired", secondPairwiseDid, now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 1)
        givenPendingRecord(nonce, myDid, now)

        // When / Then
        assertEquals(listOf(nonce), repository.observePendingInvitations().first().map { it.inviteId })
    }

    @Test
    fun `should drop the stored invitations of a nonce once its accept went through`() = runTest {
        // Given - an invitation on the table and an accept that succeeds
        val repository = repository()
        repository.storePendingInvitation(invitation())
        stubAcceptable(storedRecord())

        // When
        val result = repository.acceptInvitation(acceptRequest())

        // Then
        assertTrue("Expected Success but was $result", result is AcceptInvitationResult.Success)
        assertTrue(repository.observePendingInvitations().first().isEmpty())
    }

    private companion object {
        const val PENDING_INDEX = "__pending_index"
    }
}
