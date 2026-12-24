package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.ContactFingerprint
import com.nyx.nyxchat.domain.control.ContactMerge
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.control.VerifiedVia
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.repository.ShownCode
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * Contact recognition, `contact-confirm` and `contact-merge` over a real in-memory database
 * ([ContactVerificationRepositoryImpl]): which chats get a tag, what a scanner recognises, and which
 * proofs verify a chat or fold one into another.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ContactVerificationRepositoryImplTest {

    private companion object {
        const val CHAT = "chat-j"
        const val OTHER_CHAT = "chat-k"
        const val PEER = "did:key:zPeer"
        const val OUR = "did:key:zOur"
        const val CODE_DID = "did:key:zShownCode"
        const val NONCE = "nonce-of-the-code-on-the-screen"
        const val NOW = 1_800_000_000_000L
        val PAIR = ByteArray(32) { it.toByte() }
    }

    private lateinit var database: TestAppDatabase
    private val advertiser: MediatorAuthAdvertiser = mock()
    private val navia: NaviaManager = mock()
    private val messages: MessageRepository = mock()
    private val invites: InviteRepository = mock()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(row(CHAT, OUR, PEER, PAIR))
        whenever(invites.shownCodes()).thenReturn(listOf(ShownCode(NONCE, CODE_DID)))
        whenever(invites.parkMerge(any(), any(), any())).thenReturn(false)
        givenSession(PEER)
    }

    private suspend fun givenSession(peer: String) = database.ratchetDao().putSession(RatchetSessionEntity("$OUR-$peer", OUR, peer, ByteArray(1), 1L, 1L))

    @After
    fun tearDown() {
        database.close()
    }

    private fun repository() = ContactVerificationRepositoryImpl(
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

    private fun row(id: String, ours: String, peer: String, pair: ByteArray?, status: ConversationStatus = ConversationStatus.ACTIVE) = ConversationMapper.toEntity(
        Conversation(
            id = id, name = "Peer", lastMessage = null, unreadCount = 0, isPinned = false, createdAt = 0L, updatedAt = NOW,
            type = ConversationType.DIRECT, status = status, avatarUrl = null,
            participants = listOf(Participant(ours, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true), Participant(peer, "Peer", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false)),
        ),
    ).copy(pairSecret = pair?.let(Base64Url::encode))

    private fun proof(nonce: String = NONCE, codeDid: String = CODE_DID, pair: ByteArray = ContactFingerprint.pairFp(OUR, PEER)) = ContactFingerprint.confirmProof(nonce, pair, codeDid)

    private suspend fun verifiedVia() = database.conversationDao().getConversationById(CHAT)?.verifiedVia

    // contact-confirm

    @Test
    fun `should verify the chat on a proof that answers a code this device shows`() = runTest {
        assertTrue(repository().applyContactConfirm(CHAT, PEER, OUR, proof()))

        assertEquals(VerifiedVia.SCAN, verifiedVia())
        assertEquals(NOW, database.conversationDao().getConversationById(CHAT)?.verifiedAt)
    }

    @Test
    fun `should refuse a proof under another nonce, another code DID, another pair or no shown code`() = runTest {
        assertFalse(repository().applyContactConfirm(CHAT, PEER, OUR, proof(nonce = "someone-elses-nonce")))
        assertFalse(repository().applyContactConfirm(CHAT, PEER, OUR, proof(codeDid = "did:key:zOtherCode")))
        assertFalse(repository().applyContactConfirm(CHAT, PEER, OUR, proof(pair = ContactFingerprint.pairFp(OUR, "did:key:zStranger"))))
        whenever(invites.shownCodes()).thenReturn(emptyList())
        assertFalse(repository().applyContactConfirm(CHAT, PEER, OUR, proof()))

        assertNull(verifiedVia())
    }

    @Test
    fun `should refuse a chat that is not an active direct one`() = runTest {
        database.conversationDao().insertConversation(row("group-1", OUR, PEER, PAIR).copy(type = ConversationType.GROUP.name))

        assertFalse(repository().applyContactConfirm("group-1", PEER, OUR, proof()))
        assertFalse(repository().applyContactConfirm("missing", PEER, OUR, proof()))
    }

    @Test
    fun `should keep the first method and time of a chat that was verified already`() = runTest {
        database.conversationDao().markVerified(CHAT, VerifiedVia.INVITE, 5L)

        repository().applyContactConfirm(CHAT, PEER, OUR, proof())

        assertEquals(VerifiedVia.INVITE, verifiedVia())
        assertEquals(5L, database.conversationDao().getConversationById(CHAT)?.verifiedAt)
    }

    @Test
    fun `should queue a confirm only on the tap of verified in person`() = runTest {
        repository().recognise(KnownTags.of(KnownTags.build(emptyList()))!!, CODE_DID, NONCE, null, includingBlocked = true)
        assertTrue("a match alone queues nothing", database.messageControlOutboxDao().getAll().isEmpty())
        assertNull(verifiedVia())

        assertTrue(repository().confirmInPerson(CHAT, CODE_DID, NONCE))

        assertEquals(VerifiedVia.SCAN, verifiedVia())
        val queued = database.messageControlOutboxDao().getAll().single()
        assertEquals("CONFIRM", queued.kind)
        assertEquals(PEER, queued.recipientDid)
        assertEquals(Base64Url.encode(proof()), queued.payload)
    }

    // tags and recognition

    @Test
    fun `should tag only kept chats that hold a pair secret and have a session`() = runTest {
        database.conversationDao().insertConversation(row("hidden", OUR, "did:key:zHidden", PAIR).copy(isHidden = true))
        database.conversationDao().insertConversation(row("blocked", OUR, "did:key:zBlocked", PAIR).copy(blocked = true))
        database.conversationDao().insertConversation(row("old", OUR, "did:key:zOld", null))
        database.conversationDao().insertConversation(row("pending", OUR, "did:key:zPending", PAIR, ConversationStatus.PENDING))

        val tags = repository().knownTags(CODE_DID, NONCE)

        assertEquals(1, tags.size)
        assertArrayEqualsTag(ContactFingerprint.knownTag(PAIR, CODE_DID, NONCE), tags.single())
        database.ratchetDao().deleteSessionsOf(OUR, PEER)
        assertTrue("a restored chat whose contact has not answered", repository().knownTags(CODE_DID, NONCE).isEmpty())
    }

    @Test
    fun `should recognise a chat in the set, a blocked one included, and neither the chat excluded nor one without a session`() = runTest {
        val other = ByteArray(32) { (100 + it).toByte() }
        database.conversationDao().insertConversation(row(OTHER_CHAT, OUR, "did:key:zBlocked", other).copy(blocked = true))
        val set = KnownTags.of(KnownTags.build(listOf(ContactFingerprint.knownTag(PAIR, CODE_DID, NONCE), ContactFingerprint.knownTag(other, CODE_DID, NONCE))))!!

        assertEquals(CHAT, repository().recognise(set, CODE_DID, NONCE, OTHER_CHAT, includingBlocked = true)?.conversationId)
        assertEquals(OTHER_CHAT, repository().recognise(set, CODE_DID, NONCE, CHAT, includingBlocked = true)?.conversationId)
        assertNull(repository().recognise(set, CODE_DID, "another-nonce", null, includingBlocked = true))
        assertNull(repository().recognise(KnownTags.of(KnownTags.build(emptyList()))!!, CODE_DID, NONCE, null, includingBlocked = true))
        assertNull("a merge never recognises a blocked chat", repository().recognise(set, CODE_DID, NONCE, CHAT, includingBlocked = false))
        database.ratchetDao().deleteSessionsOf(OUR, PEER)
        assertEquals("only the blocked one is named", OTHER_CHAT, repository().recognise(set, CODE_DID, NONCE, null, includingBlocked = true)?.conversationId)
    }

    @Test
    fun `should keep the pair secret of a scan when it goes active`() = runTest {
        database.conversationDao().insertConversation(row("scan", "did:key:zScanDid", PEER, null, ConversationStatus.PENDING))

        assertTrue(repository().activateScan("scan", shown = false, pair = PAIR))

        assertEquals(Base64Url.encode(PAIR), database.conversationDao().getConversationById("scan")?.pairSecret)
    }

    // contact-merge

    private suspend fun givenFreshChat() = database.conversationDao().insertConversation(row(OTHER_CHAT, "did:key:zNewSelf", "did:key:zNewPeer", PAIR))

    @Test
    fun `should fold the chat the merge names into the chat it arrived in, on a proof of the pair`() = runTest {
        givenFreshChat()
        whenever(messages.foldDirectConversation(any(), any())).thenReturn(true)
        val merge = ContactMerge("did:key:zNewPeer", "did:key:zNewSelf", ContactFingerprint.mergeProof(PAIR, "did:key:zNewPeer", "did:key:zNewSelf"))

        assertTrue(repository().applyContactMerge(CHAT, PEER, OUR, merge))

        verify(messages).foldDirectConversation(OTHER_CHAT, CHAT)
    }

    @Test
    fun `should refuse a merge with a wrong proof, no pair secret or no chat of the new DIDs`() = runTest {
        givenFreshChat()
        val good = ContactMerge("did:key:zNewPeer", "did:key:zNewSelf", ContactFingerprint.mergeProof(PAIR, "did:key:zNewPeer", "did:key:zNewSelf"))

        assertFalse(repository().applyContactMerge(CHAT, PEER, OUR, ContactMerge(good.didNewSelf, good.didNewPeer, ByteArray(32))))
        assertFalse(repository().applyContactMerge(CHAT, PEER, OUR, ContactMerge("did:key:zNowhere", good.didNewPeer, ContactFingerprint.mergeProof(PAIR, "did:key:zNowhere", good.didNewPeer))))
        database.conversationDao().insertConversation(row(CHAT, OUR, PEER, null))
        assertFalse(repository().applyContactMerge(CHAT, PEER, OUR, good))

        verify(messages, never()).foldDirectConversation(any(), any())
    }

    @Test
    fun `should queue a merge in the kept chat and fold the new one into it`() = runTest {
        givenFreshChat()
        whenever(messages.foldDirectConversation(any(), any())).thenReturn(true)

        assertTrue(repository().mergeChats(keeping = CHAT, folding = OTHER_CHAT))

        val queued = database.messageControlOutboxDao().getAll().single()
        assertEquals("MERGE", queued.kind)
        assertEquals(CHAT, queued.conversationId)
        assertEquals(PEER, queued.recipientDid)
        verify(messages).foldDirectConversation(OTHER_CHAT, CHAT)
        assertFalse(repository().mergeChats(keeping = CHAT, folding = CHAT))
    }

    private val newSelf = "did:key:zNewSelf"
    private val newPeer = "did:key:zNewPeer"
    private fun goodMerge() = ContactMerge(newPeer, newSelf, ContactFingerprint.mergeProof(PAIR, newPeer, newSelf))

    @Test
    fun `should keep a merge that arrives before the new chat is active, and fold it once it is`() = runTest {
        database.conversationDao().insertConversation(row(OTHER_CHAT, newSelf, newPeer, null, ConversationStatus.PENDING))
        whenever(invites.parkMerge(newSelf, newPeer, CHAT)).thenReturn(true)
        whenever(messages.foldDirectConversation(any(), any())).thenReturn(true)

        assertTrue(repository().applyContactMerge(CHAT, PEER, OUR, goodMerge()))
        verify(messages, never()).foldDirectConversation(any(), any())

        database.conversationDao().activateScan(OTHER_CHAT, shown = false, via = VerifiedVia.INVITE, at = NOW, pair = null)
        assertEquals(CHAT, repository().foldInto(OTHER_CHAT, CHAT))
        verify(messages).foldDirectConversation(OTHER_CHAT, CHAT)
    }

    @Test
    fun `should fold at once when the chat went active while the merge was being kept, and keep nothing for a merge no accept waits for`() = runTest {
        givenFreshChat()
        whenever(invites.parkMerge(newSelf, newPeer, CHAT)).thenReturn(true)
        whenever(messages.foldDirectConversation(any(), any())).thenReturn(true)
        assertTrue(repository().applyContactMerge(CHAT, PEER, OUR, goodMerge()))
        verify(messages).foldDirectConversation(OTHER_CHAT, CHAT)

        whenever(invites.parkMerge(any(), any(), any())).thenReturn(false)
        assertFalse(repository().applyContactMerge(CHAT, PEER, OUR, ContactMerge("did:key:zNowhere", newSelf, ContactFingerprint.mergeProof(PAIR, "did:key:zNowhere", newSelf))))
        assertNull("a chat that is not an active direct one is never folded", repository().foldInto("missing", CHAT))
    }

    @Test
    fun `should not merge into or out of a blocked or hidden chat`() = runTest {
        givenFreshChat()
        whenever(messages.foldDirectConversation(any(), any())).thenReturn(true)
        val merge = ContactMerge(newPeer, newSelf, ContactFingerprint.mergeProof(PAIR, newPeer, newSelf))

        for (shut in listOf({ c: com.nyx.nyxchat.data.local.database.entity.ConversationEntity -> c.copy(blocked = true) }, { c -> c.copy(isHidden = true) })) {
            database.conversationDao().insertConversation(shut(row(CHAT, OUR, PEER, PAIR)))
            assertFalse(repository().applyContactMerge(CHAT, PEER, OUR, merge))
            assertFalse(repository().mergeChats(keeping = CHAT, folding = OTHER_CHAT))
        }

        verify(messages, never()).foldDirectConversation(any(), any())
        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should queue one merge row for each chat folded into the same old chat`() = runTest {
        givenFreshChat()
        database.conversationDao().insertConversation(row("chat-m", "did:key:zThirdSelf", "did:key:zThirdPeer", PAIR))
        whenever(messages.foldDirectConversation(any(), any())).thenReturn(true)

        assertTrue(repository().mergeChats(keeping = CHAT, folding = OTHER_CHAT))
        assertTrue(repository().mergeChats(keeping = CHAT, folding = "chat-m"))

        assertEquals(2, database.messageControlOutboxDao().getAll().count { it.kind == "MERGE" })
    }

    // verification state

    @Test
    fun `should clear a verified chat whatever verified it, once, and let it be verified again`() = runTest {
        listOf(VerifiedVia.INVITE, VerifiedVia.SCAN, VerifiedVia.LINK, VerifiedVia.DIGITS).forEach { via ->
            database.conversationDao().markVerified(CHAT, via, 5L)

            assertTrue(via, repository().clearVerification(CHAT))
            assertNull(via, verifiedVia())
            assertNull(via, database.conversationDao().getConversationById(CHAT)?.verifiedAt)
            assertFalse(via, repository().securityOf(CHAT)!!.verified)
            assertFalse(via, repository().clearVerification(CHAT))
            assertTrue(via, repository().markVerified(CHAT, VerifiedVia.DIGITS))
            assertEquals(via, VerifiedVia.DIGITS, verifiedVia())

            repository().clearVerification(CHAT)
        }
    }

    private fun assertArrayEqualsTag(expected: ByteArray, actual: ByteArray) = assertTrue(expected.contentEquals(actual))
}
