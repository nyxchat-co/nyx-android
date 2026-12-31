package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ChatDeleteOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The control outbox at Maximum: chats `c1` and `c2` speak from mailboxes of their own, `c3` from a DID on the main
 * connection. Nothing may write on, or dial, the mailboxes of two chats at once ([MailboxHold]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlOutboxMailboxTest {

    private companion object {
        const val BOX_1 = "did:mb:one"
        const val BOX_2 = "did:mb:two"
        const val MAIN = "did:peer:main"
        const val PEER_1 = "did:peer:p1"
        const val PEER_2 = "did:peer:p2"
        const val PEER_3 = "did:peer:p3"
        const val GONE = "did:peer:gone"
        const val NOW = 1_800_000_000_000L
    }

    private data class Frame(val from: String, val to: String, val dial: Boolean)

    private lateinit var database: TestAppDatabase
    private var now = NOW
    private var maximum = true
    private val sent = mutableListOf<Frame>()
    private val down = mutableSetOf<String>()
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val wire = object : ControlWire {
        override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
            sent += Frame(from, to, dial)
            return if (from in down) WireResult.HELD else WireResult.ACKED
        }
    }

    private val repo by lazy {
        ControlOutboxRepositoryImpl(
            database.conversationDao(),
            database.messageDao(),
            database.messageControlOutboxDao(),
            database.groupMemberDao(),
            database.accountDao(),
            database.avatarDao(),
            database.chatDeleteOutboxDao(),
            database.groupRingKeyDao(),
            InlineTransactionRunner,
            wire,
            scope,
            removePacked = {},
            mailboxes = MailboxHold { maximum && it.startsWith("did:mb:") },
        ) { now }
    }

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        for ((id, ours, peer) in listOf(Triple("c1", BOX_1, PEER_1), Triple("c2", BOX_2, PEER_2), Triple("c3", MAIN, PEER_3))) {
            val participants = listOf(Participant(peer, "Peer", null, ParticipantRole.MEMBER, 0L, false), Participant(ours, "Me", null, ParticipantRole.MEMBER, 0L, true))
            database.conversationDao().insertConversation(
                ConversationMapper.toEntity(Conversation(id, null, participants, null, 0, false, 0, 0, ConversationType.DIRECT, ConversationStatus.ACTIVE, null)),
            )
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** Each chat owes its timer, and the deleted chat of [BOX_2] its `chat-delete`. */
    private suspend fun oweEveryChat() {
        for (chat in listOf("c1", "c2", "c3")) repo.setChatTimer(chat, 60)
        database.chatDeleteOutboxDao().enqueue(ChatDeleteOutboxEntity(BOX_2, GONE, now))
    }

    private fun drainedFrames() = sent.toList().also { sent.clear() }

    @Test
    fun `a connection or a session writes on no chat's mailbox, and the chat on the main connection still sends`() = runTest {
        oweEveryChat()

        repo.flush()

        assertEquals(listOf(Frame(MAIN, PEER_3, true)), drainedFrames())
    }

    @Test
    fun `a frame of one chat takes that chat's rows behind it, without a dial, and no other's`() = runTest {
        oweEveryChat()

        repo.releaseBehind(PEER_1)

        assertEquals(listOf(Frame(BOX_1, PEER_1, false)), drainedFrames())
    }

    @Test
    fun `the mailbox that came up sends what its chat owed, a deleted chat's request too, and dials nothing`() = runTest {
        oweEveryChat()

        repo.flushFrom(BOX_2, queuedBy = now)

        assertEquals(listOf(Frame(BOX_2, GONE, false), Frame(BOX_2, PEER_2, false)), drainedFrames())
    }

    @Test
    fun `what is queued after a link came up waits for the next trigger`() = runTest {
        val up = now
        now = up + 1
        repo.setChatTimer("c2", 60)

        repo.flushFrom(BOX_2, queuedBy = up)
        assertTrue(drainedFrames().isEmpty())

        repo.flushFrom(BOX_2, queuedBy = now)
        assertEquals(listOf(Frame(BOX_2, PEER_2, false)), drainedFrames())
    }

    @Test
    fun `what the person does in a chat sends that chat's rows and may dial its link, and no other chat's`() = runTest {
        oweEveryChat()

        repo.flush(FlushCause.Chat("c1"))

        assertEquals(setOf(Frame(BOX_1, PEER_1, true), Frame(MAIN, PEER_3, true)), drainedFrames().toSet())

        repo.flush(FlushCause.ChatDeleted(BOX_2))

        assertEquals(setOf(Frame(BOX_2, GONE, true), Frame(BOX_2, PEER_2, true)), drainedFrames().toSet())
    }

    @Test
    fun `a mailbox link that is down holds its own chat only, and the row stays owed`() = runTest {
        oweEveryChat()
        down += BOX_1

        repo.flush(FlushCause.Chat("c1"))

        assertEquals(setOf(Frame(BOX_1, PEER_1, true), Frame(MAIN, PEER_3, true)), drainedFrames().toSet())
        down.clear()
        repo.flushFrom(BOX_1, queuedBy = now)
        assertEquals(listOf(Frame(BOX_1, PEER_1, false)), drainedFrames())
    }

    @Test
    fun `a session that arrives on a mailbox sends what waited for it on that link, and dials nothing`() = runTest {
        oweEveryChat()

        repo.flushSession(BOX_2, PEER_2)
        assertEquals(listOf(Frame(BOX_2, PEER_2, false)), drainedFrames())

        // A DID on the main connection is the ordinary pass's
        repo.flushSession(MAIN, PEER_3)
        assertTrue(drainedFrames().isEmpty())
    }

    @Test
    fun `below Maximum a connection sends everything`() = runTest {
        maximum = false
        oweEveryChat()

        repo.flush()

        assertEquals(setOf(PEER_1, PEER_2, PEER_3, GONE), drainedFrames().map { it.to }.toSet())
    }
}
