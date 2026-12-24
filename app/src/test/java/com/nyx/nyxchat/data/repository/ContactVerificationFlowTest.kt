package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.ContactFingerprint
import com.nyx.nyxchat.domain.control.ContactMerge
import com.nyx.nyxchat.domain.control.ContactMergeCodec
import com.nyx.nyxchat.domain.control.InviteVerificationCodec
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.control.LinkMatch
import com.nyx.nyxchat.domain.control.ScanIntake
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.control.VerifiedVia
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.repository.ShownCode
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * Contact verification end to end over two real in-memory databases, one per phone, with the real
 * fingerprints and the real wire shapes (the sealed tag set, `shown`, the `contact-confirm` and `contact-merge` proofs): what an
 * in-person scan verifies on both sides, what a link or an image does not, and the later scan of
 * "My QR" that verifies a chat that already exists without a prompt on either side.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ContactVerificationFlowTest {

    private companion object {
        const val NONCE = "9f86d081884c7d659a2feaa0c55ad015"
        const val NOW = 1_800_000_000_000L
        val PAIR = ByteArray(32) { (it + 1).toByte() }

        // The pairwise DIDs of the chat the two phones already have
        const val A_IN_CHAT = "did:peer:2.Ez6LSaliceInChat"
        const val B_IN_CHAT = "did:peer:2.Ez6LSbobInChat"

        // The fresh DID the scanner minted for a scan of the inviter's code
        const val B_SCAN_DID = "did:peer:2.Ez6LSbobFreshScan"
        const val A_INVITE_DID = "did:peer:2.Ez6LSaliceInviteCode"
    }

    /** One phone: its database, its repository and the mocks the repository advertises through. */
    private inner class Phone {
        val database: TestAppDatabase = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Executor { it.run() })
            .setTransactionExecutor(Executor { it.run() })
            .build()
        val advertiser: MediatorAuthAdvertiser = mock()
        val navia: NaviaManager = mock()
        val messages: MessageRepository = mock { onBlocking { foldDirectConversation(any(), any()) } doReturn true }
        val invites: InviteRepository = mock()
        val repository = ContactVerificationRepositoryImpl(
            database.conversationDao(),
            database.contactDao(),
            database.messageControlOutboxDao(),
            database.ratchetDao(),
            InlineTransactionRunner,
            advertiser,
            navia,
            messages,
            dagger.Lazy { invites },
        ) { NOW }

        suspend fun put(id: String, ours: String, peer: String, status: ConversationStatus, intake: String? = null, nonce: String? = null, pair: ByteArray? = null) {
            database.conversationDao().insertConversation(entity(id, ours, peer, status).copy(timestamp = NOW - 1_000L, scanIntake = intake, scanNonce = nonce, pairSecret = pair?.let(Base64Url::encode)))
        }

        suspend fun row(id: String): ConversationEntity? = database.conversationDao().getConversationById(id)

        suspend fun verifiedVia(id: String): String? = row(id)?.verifiedVia

        suspend fun outbox() = database.messageControlOutboxDao().getAll()

        fun close() = database.close()
    }

    private val phones = mutableListOf<Phone>()

    private fun phone(): Phone = Phone().also { phones += it }

    @Before
    fun setUp() {
        phones.clear()
    }

    @After
    fun tearDown() {
        phones.forEach { it.close() }
    }

    private fun entity(id: String, ours: String, peer: String, status: ConversationStatus): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = id, name = "n", lastMessage = null, unreadCount = 0, isPinned = false, createdAt = 0L, updatedAt = 0L,
            type = ConversationType.DIRECT, status = status, avatarUrl = null,
            participants = listOf(
                Participant(ours, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                Participant(peer, "Contact", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
            ),
        ),
    )

    // first contact

    @Test
    fun `an in-person QR scan verifies both sides`() = runTest {
        // Given - the scanner read the code with its camera; the inviter never exported it
        val scanner = phone()
        val inviter = phone()
        scanner.put("scan", B_SCAN_DID, A_INVITE_DID, ConversationStatus.PENDING)
        inviter.put("invite", A_INVITE_DID, B_SCAN_DID, ConversationStatus.PENDING)
        assertTrue(scanner.repository.recordScan("scan", ScanIntake.CAMERA, NONCE))

        // When - the inviter answers shown, the scanner activates on it, the inviter on its own accept
        assertTrue(inviter.repository.activateShownInvite("invite"))
        assertTrue(scanner.repository.activateScan("scan", shown = InviteVerificationCodec.parseShown(JSONObject("""{"shown":true}""")), pair = null))

        // Then
        assertEquals(VerifiedVia.INVITE, inviter.verifiedVia("invite"))
        assertEquals(VerifiedVia.INVITE, scanner.verifiedVia("scan"))
        assertEquals(ConversationStatus.ACTIVE.name, scanner.row("scan")?.status)
        assertNull("the scan columns are cleared with the activation", scanner.row("scan")?.scanNonce)
    }

    @Test
    fun `a link or a typed code does not verify the scanner`() = runTest {
        for (intake in listOf(ScanIntake.LINK, ScanIntake.CODE)) {
            val scanner = phone()
            scanner.put("scan", B_SCAN_DID, A_INVITE_DID, ConversationStatus.PENDING)
            scanner.repository.recordScan("scan", intake, NONCE)

            // Even a `shown` claim cannot verify what was not read off a screen
            assertTrue(scanner.repository.activateScan("scan", shown = true, pair = null))

            assertEquals(ConversationStatus.ACTIVE.name, scanner.row("scan")?.status)
            assertNull("for $intake", scanner.verifiedVia("scan"))
        }
    }

    @Test
    fun `a camera scan without the shown claim does not verify the scanner`() = runTest {
        val scanner = phone()
        scanner.put("scan", B_SCAN_DID, A_INVITE_DID, ConversationStatus.PENDING)
        scanner.repository.recordScan("scan", ScanIntake.CAMERA, NONCE)

        assertTrue(scanner.repository.activateScan("scan", shown = false, pair = null))

        assertNull(scanner.verifiedVia("scan"))
    }

    @Test
    fun `a scan that was never recorded does not verify, whatever the accept says`() = runTest {
        val scanner = phone()
        scanner.put("scan", B_SCAN_DID, A_INVITE_DID, ConversationStatus.PENDING)

        assertTrue(scanner.repository.activateScan("scan", shown = true, pair = null))

        assertNull(scanner.verifiedVia("scan"))
    }

    @Test
    fun `a redelivered accept activates nothing a second time and changes nothing`() = runTest {
        val scanner = phone()
        scanner.put("scan", B_SCAN_DID, A_INVITE_DID, ConversationStatus.PENDING)
        scanner.repository.recordScan("scan", ScanIntake.CAMERA, NONCE)
        assertTrue(scanner.repository.activateScan("scan", shown = true, pair = null))
        val first = scanner.row("scan")

        assertFalse(scanner.repository.activateScan("scan", shown = true, pair = null))

        assertEquals(first, scanner.row("scan"))
    }

    // later scan of My QR

    /** Both phones hold the chat; the scanner (Bob) has a fresh PENDING row for the scan of Alice's code. */
    private suspend fun chatOnBothPhones(pair: ByteArray? = null): Pair<Phone, Phone> {
        val alice = phone()
        val bob = phone()
        alice.put("chat", A_IN_CHAT, B_IN_CHAT, ConversationStatus.ACTIVE, pair = pair)
        bob.put("chat", B_IN_CHAT, A_IN_CHAT, ConversationStatus.ACTIVE, pair = pair)
        bob.put("scan", B_SCAN_DID, A_INVITE_DID, ConversationStatus.PENDING)
        alice.database.ratchetDao().putSession(RatchetSessionEntity("a", A_IN_CHAT, B_IN_CHAT, ByteArray(1), 1L, 1L))
        bob.database.ratchetDao().putSession(RatchetSessionEntity("b", B_IN_CHAT, A_IN_CHAT, ByteArray(1), 1L, 1L))
        assertTrue(bob.repository.recordScan("scan", ScanIntake.CAMERA, NONCE))
        return alice to bob
    }

    @Test
    fun `a restored device draws a neutral line and drops the verified flag`() = runTest {
        val (alice, _) = chatOnBothPhones()
        alice.repository.markVerified("chat", VerifiedVia.SCAN)
        val db = alice.database
        val control = MessageControlRepositoryImpl(db.messageDao(), db.conversationDao(), db.contactDao(), db.groupMemberDao(), db.avatarDao(), InlineTransactionRunner) { NOW }

        control.applyDeviceRestored("chat")

        assertNull(alice.verifiedVia("chat"))
        val lines = db.messageDao().getMessagesForConversation("chat").first().map { SystemLineCodec.decode(it.content) }
        assertEquals(listOf<SystemLine?>(SystemLine.DeviceRestored), lines)
    }

    @Test
    fun `a scan of a contact's code is recognised from the sealed set, sends nothing, and verifies only on the tap`() = runTest {
        val (alice, bob) = chatOnBothPhones(pair = PAIR)
        whenever(alice.invites.shownCodes()).thenReturn(listOf(ShownCode(NONCE, A_INVITE_DID)))
        val known = KnownTags.of(KnownTags.build(alice.repository.knownTags(A_INVITE_DID, NONCE)))!!

        val matched = bob.repository.recognise(known, A_INVITE_DID, NONCE)!!

        assertEquals("chat", matched.conversationId)
        assertTrue("a match queues nothing", bob.outbox().isEmpty())
        assertNull(bob.verifiedVia("chat"))

        assertTrue(bob.repository.confirmInPerson("chat", A_INVITE_DID, NONCE))
        val queued = bob.outbox().single()
        assertEquals(ControlOutboxKind.CONFIRM.name, queued.kind)
        assertEquals(A_IN_CHAT, queued.recipientDid)
        val proof = Base64Url.decode(queued.payload!!, ContactFingerprint.PROOF_BYTES)!!
        assertTrue(alice.repository.applyContactConfirm("chat", B_IN_CHAT, A_IN_CHAT, proof))
        assertEquals(VerifiedVia.SCAN, alice.verifiedVia("chat"))
        assertEquals(VerifiedVia.SCAN, bob.verifiedVia("chat"))
    }

    @Test
    fun `a hidden or blocked chat is not tagged by the owner and a hidden one is not recognised by the scanner`() = runTest {
        val (alice, bob) = chatOnBothPhones(pair = PAIR)
        val known = KnownTags.of(KnownTags.build(alice.repository.knownTags(A_INVITE_DID, NONCE)))!!
        alice.database.conversationDao().insertConversation(alice.row("chat")!!.copy(blocked = true))
        bob.database.conversationDao().insertConversation(bob.row("chat")!!.copy(isHidden = true))

        assertTrue(alice.repository.knownTags(A_INVITE_DID, NONCE).isEmpty())
        assertNull(bob.repository.recognise(known, A_INVITE_DID, NONCE))
    }

    @Test
    fun `the tags differ per code, so two codes of one owner cannot be linked`() = runTest {
        val (alice, _) = chatOnBothPhones(pair = PAIR)

        val first = alice.repository.knownTags(A_INVITE_DID, NONCE).first()
        val second = alice.repository.knownTags(A_INVITE_DID, "another-nonce-of-another-code").first()

        assertFalse(first.contentEquals(second))
    }

    @Test
    fun `a word code accept merges the new chat into the old one and the contact folds its own the same way`() = runTest {
        val (alice, bob) = chatOnBothPhones(pair = PAIR)
        bob.put("new", B_SCAN_DID, A_INVITE_DID, ConversationStatus.ACTIVE)
        alice.put("new", A_INVITE_DID, B_SCAN_DID, ConversationStatus.ACTIVE)

        val known = KnownTags.of(KnownTags.build(alice.repository.knownTags(A_INVITE_DID, NONCE)))!!
        assertEquals("chat", bob.repository.foldIntoKnown("new", known, A_INVITE_DID, NONCE))

        verify(bob.messages).foldDirectConversation("new", "chat")
        val queued = bob.outbox().single()
        assertEquals(ControlOutboxKind.MERGE.name, queued.kind)
        assertEquals(A_IN_CHAT, queued.recipientDid)
        val merge = ContactMergeCodec.parse(JSONObject(queued.payload!!))!!
        assertTrue(alice.repository.applyContactMerge("chat", B_IN_CHAT, A_IN_CHAT, merge))
        verify(alice.messages).foldDirectConversation("new", "chat")
    }

    @Test
    fun `a merge of a stranger or with a proof of another pair folds nothing`() = runTest {
        val (alice, _) = chatOnBothPhones(pair = PAIR)
        alice.put("new", A_INVITE_DID, B_SCAN_DID, ConversationStatus.ACTIVE)

        val forged = ContactMerge(B_SCAN_DID, A_INVITE_DID, ContactFingerprint.mergeProof(ByteArray(32) { 7 }, B_SCAN_DID, A_INVITE_DID))

        assertFalse(alice.repository.applyContactMerge("chat", B_IN_CHAT, A_IN_CHAT, forged))
        verify(alice.messages, never()).foldDirectConversation(any(), any())
    }

    @Test
    fun `a link scan keeps its nonce`() = runTest {
        val bob = phone()
        bob.put("scan", B_SCAN_DID, A_INVITE_DID, ConversationStatus.PENDING)

        assertTrue(bob.repository.recordScan("scan", ScanIntake.LINK, NONCE))

        assertEquals(NONCE, bob.row("scan")?.scanNonce)
    }

    // digits and the link

    private fun fixtureDids(): Pair<String, String> {
        val text = checkNotNull(javaClass.getResourceAsStream("/control_frames_fixture.json")).use { String(it.readBytes(), Charsets.UTF_8) }
        val case = JSONObject(text).getJSONArray("fingerprints").getJSONObject(0)
        return case.getString("did_a") to case.getString("did_b")
    }

    private fun fixtureDigits(): String {
        val text = checkNotNull(javaClass.getResourceAsStream("/control_frames_fixture.json")).use { String(it.readBytes(), Charsets.UTF_8) }
        return JSONObject(text).getJSONArray("fingerprints").getJSONObject(0).getString("digits")
    }

    @Test
    fun `the Advanced digits are the fixture digits on both sides`() = runTest {
        val (a, b) = fixtureDids()
        val phoneA = phone()
        val phoneB = phone()
        phoneA.put("chat", a, b, ConversationStatus.ACTIVE)
        phoneB.put("chat", b, a, ConversationStatus.ACTIVE)

        val onA = phoneA.repository.securityOf("chat")!!
        val onB = phoneB.repository.securityOf("chat")!!

        assertEquals(fixtureDigits(), onA.digits)
        assertEquals(fixtureDigits(), onB.digits)
        assertEquals(12, onA.digitGroups.size)
        assertFalse(onA.verified)
    }

    @Test
    fun `the link of one side resolves to a match on the other, and to Own on the same side`() = runTest {
        val (a, b) = fixtureDids()
        val phoneA = phone()
        val phoneB = phone()
        phoneA.put("chat", a, b, ConversationStatus.ACTIVE)
        phoneB.put("chat", b, a, ConversationStatus.ACTIVE)

        val linkOfA = VerifyLinkCodec.decode(phoneA.repository.securityOf("chat")!!.link)!!

        assertEquals(LinkMatch.Match("chat", "Contact"), phoneB.repository.resolveLink(linkOfA))
        assertEquals(LinkMatch.Own, phoneA.repository.resolveLink(linkOfA))
        val stranger = VerifyLinkCodec.decode(VerifyLinkCodec.encode("did:peer:2.Ez6LSx", "did:peer:2.Ez6LSy"))!!
        assertEquals(LinkMatch.None, phoneB.repository.resolveLink(stranger))
    }

    @Test
    fun `a chat verified by the link keeps that method and time, and a later mark changes neither`() = runTest {
        val (a, b) = fixtureDids()
        val phoneB = phone()
        phoneB.put("chat", b, a, ConversationStatus.ACTIVE)

        assertTrue(phoneB.repository.markVerified("chat", VerifiedVia.LINK))
        assertFalse(phoneB.repository.markVerified("chat", VerifiedVia.DIGITS))

        assertEquals(VerifiedVia.LINK, phoneB.verifiedVia("chat"))
        assertEquals(NOW, phoneB.row("chat")?.verifiedAt)
        assertTrue(phoneB.repository.securityOf("chat")!!.verified)
    }

    @Test
    fun `only an active direct chat can be marked verified or read`() = runTest {
        val phoneA = phone()
        phoneA.put("pending", A_IN_CHAT, B_IN_CHAT, ConversationStatus.PENDING)

        assertFalse(phoneA.repository.markVerified("pending", VerifiedVia.DIGITS))
        assertFalse(phoneA.repository.markVerified("missing", VerifiedVia.DIGITS))
        assertNull(phoneA.repository.securityOf("pending"))
        assertNull(phoneA.repository.securityOf("missing"))
    }
}
