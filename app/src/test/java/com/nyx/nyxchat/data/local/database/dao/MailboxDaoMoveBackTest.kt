package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The `moves_to` column of `mailboxes`: a chat on a mailbox moving back to a main DID, one move per row. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MailboxDaoMoveBackTest {

    private lateinit var database: TestAppDatabase
    private lateinit var dao: MailboxDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
        dao = database.mailboxDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun insert(did: String, conversation: String? = "chat", state: String = "ACTIVE", replaces: String? = null, movesTo: String? = null, sentAt: Long = 0L, confirmedAt: Long = 0L, closeAt: Long = 0L) {
        dao.insert(MailboxEntity(did = did, conversation = conversation, wakeKey = did, state = state, replaces = replaces, movesTo = movesTo, rebindSentAt = sentAt, confirmedAt = confirmedAt, oldCloseAt = closeAt))
    }

    @Test
    fun `starting a move back zeroes the stamps of a finished forward move and refuses a row that has a move`() = runTest {
        insert("finished", sentAt = 10L, confirmedAt = 20L, closeAt = 30L)
        insert("forward", replaces = "old")
        insert("back", movesTo = "other")
        insert("closing", state = "CLOSING")

        assertEquals(1, dao.startMoveBack("finished", "main"))
        assertEquals(0, dao.startMoveBack("forward", "main"))
        assertEquals(0, dao.startMoveBack("back", "main"))
        assertEquals(0, dao.startMoveBack("closing", "main"))

        val row = dao.get("finished")!!
        assertEquals("main", row.movesTo)
        assertEquals(listOf(0L, 0L, 0L), listOf(row.rebindSentAt, row.confirmedAt, row.oldCloseAt))
        assertEquals("other", dao.get("back")!!.movesTo)
    }

    @Test
    fun `a move back is a rebind, is awaited until confirmed, and is cleared with its stamps`() = runTest {
        insert("back")
        insert("plain", conversation = "other")
        dao.startMoveBack("back", "main")

        assertEquals(listOf("back"), dao.rebinding().map { it.did })
        assertEquals(listOf("main"), dao.movingBackDids())
        assertEquals("back", dao.pendingOldOf("main"))
        assertNull(dao.pendingOldOf("unknown"))

        dao.markBackSent("back", 5L)
        dao.markRebindConfirmed("back", 6L, 7L)
        assertEquals(emptyList<String>(), dao.movingBackDids())
        assertNull(dao.pendingOldOf("main"))

        dao.clearMoveBack("back")
        val row = dao.get("back")!!
        assertNull(row.movesTo)
        assertEquals(listOf(0L, 0L, 0L), listOf(row.rebindSentAt, row.confirmedAt, row.oldCloseAt))
        assertEquals(emptyList<String>(), dao.rebinding().map { it.did })
    }

    @Test
    fun `ending a move back keeps the due time of a row that is closing`() = runTest {
        insert("closing", state = "CLOSING", movesTo = "main", closeAt = 77L)
        insert("active", movesTo = "main", closeAt = 88L)

        dao.clearMoveBack("closing")
        dao.clearMoveBack("active")

        assertEquals(77L, dao.get("closing")!!.oldCloseAt)
        assertEquals(0L, dao.get("active")!!.oldCloseAt)
    }

    @Test
    fun `handing a confirmed move back to the closer ends the move and marks the row closing in one step`() = runTest {
        insert("back", movesTo = "main", sentAt = 5L, confirmedAt = 6L, closeAt = 7L)

        dao.closeMovedBack("back", 99L)

        val row = dao.get("back")!!
        assertEquals("CLOSING", row.state)
        assertNull(row.movesTo)
        assertEquals(99L, row.oldCloseAt)
        assertEquals(emptyList<String>(), dao.rebinding().map { it.did })
    }

    @Test
    fun `the unconfirmed new did of a forward move names the did it replaces`() = runTest {
        insert("new", replaces = "old")

        assertEquals("old", dao.pendingOldOf("new"))
    }

    @Test
    fun `a chat whose contact did not follow is noted until that is cleared, and only while the chat is there`() = runTest {
        val chat = Conversation(
            id = "chat", name = null, participants = emptyList(), lastMessage = null, unreadCount = 0, isPinned = false,
            createdAt = 0, updatedAt = 0, type = ConversationType.DIRECT, status = ConversationStatus.ACTIVE, avatarUrl = null,
        )
        database.conversationDao().insertConversation(ConversationMapper.toEntity(chat))
        repeat(2) { dao.markQuietMove("chat") }
        dao.markQuietMove("deleted")
        assertEquals(listOf("chat"), dao.quietMoves())

        dao.clearQuietMove("chat")
        assertEquals(emptyList<String>(), dao.quietMoves())
    }

    @Test
    fun `a mailbox that is leaving or closing no longer serves its chat`() = runTest {
        insert("serving")
        insert("leaving", conversation = "left", movesTo = "main", confirmedAt = 9L)
        insert("moving", conversation = "moving", movesTo = "main")
        insert("closing", conversation = "gone", state = "CLOSING")

        assertEquals(listOf("serving"), dao.forConversation("chat").map { it.did })
        assertEquals(emptyList<String>(), dao.forConversation("left").map { it.did })
        assertEquals(listOf("moving"), dao.forConversation("moving").map { it.did })
        assertEquals(emptyList<String>(), dao.forConversation("gone").map { it.did })
    }
}
