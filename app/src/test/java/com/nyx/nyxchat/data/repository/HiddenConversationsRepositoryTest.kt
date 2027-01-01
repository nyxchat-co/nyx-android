package com.nyx.nyxchat.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ContactPictureEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.model.ContactLocal
import com.nyx.nyxchat.domain.sync.SentSync
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pin order, the bulk actions and the hidden flag over a real Room database and the real
 * repository: a hidden conversation is left out of every list and count the user reads, and found
 * again only by the surfaces that must open it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class HiddenConversationsRepositoryTest {

    private lateinit var database: TestAppDatabase
    private lateinit var conversationDao: ConversationDao
    private lateinit var repository: MessageRepositoryImpl

    private val sync: SentSync = mock()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries().build()
        conversationDao = database.conversationDao()
        repository = MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = conversationDao,
            groupMemberDao = database.groupMemberDao(),
            groupInviteDao = database.groupInviteDao(),
            groupRosterOutboxDao = database.groupRosterOutboxDao(),
            contactDao = database.contactDao(),
            naviaManager = mock(),
            webSocketRepository = mock(),
            groupRepository = mock(),
            transaction = transaction,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
            sync = dagger.Lazy { sync },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun insert(
        id: String,
        timestamp: Long,
        type: String = "DIRECT",
        status: String = "ACTIVE",
        pinned: Boolean = false,
        hidden: Boolean = false,
        unread: Int = 0,
        markedUnread: Boolean = false,
        muted: Boolean = false,
    ) {
        conversationDao.insertConversation(
            ConversationEntity(
                id = id,
                displayName = id,
                participants = """[{"userId":"me","displayName":"Me","role":"OWNER","isCurrentUser":true,"joinedAt":1},{"userId":"peer-$id","displayName":"Peer","role":"MEMBER","isCurrentUser":false,"joinedAt":1}]""",
                unreadCount = unread,
                isPinned = pinned,
                mutedUntil = if (muted) Long.MAX_VALUE else null,
                timestamp = timestamp,
                type = type,
                status = status,
                isHidden = hidden,
                markedUnread = markedUnread,
            ),
        )
    }

    @Test
    fun `a group names its members by nickname, except the contact of a hidden chat`() = runTest {
        insert("open", 2_000L)
        insert("secret", 1_000L, hidden = true)
        insert("group", 3_000L, type = "GROUP")
        for (chat in listOf("open", "secret")) {
            database.contactDao().insertContact(ContactEntity(chat, "Peer", "peer-$chat", nickname = "Nick $chat"))
            database.groupInviteDao().insertGroupInvite(GroupInviteEntity("invite-$chat", "group", "peer-$chat", "us", "nonce-$chat", "Peer", 0L, "ACCEPTED", accepterGroupDid = "member-$chat"))
        }

        assertEquals(mapOf("member-open" to "Nick open"), repository.getConversations().first().single { it.id == "group" }.memberNicknames)
    }

    private suspend fun listed() = repository.getConversations().first().map { it.id }

    // Pin order

    @Test
    fun `pinned conversations come first, each group newest first`() = runTest {
        insert("old", 1_000L)
        insert("new", 3_000L)
        insert("pinned-old", 500L, pinned = true)
        insert("pinned-new", 2_000L, pinned = true)

        assertEquals(listOf("pinned-new", "pinned-old", "new", "old"), listed())
    }

    @Test
    fun `pinning moves a conversation to the top, and unpinning puts it back by time`() = runTest {
        insert("a", 3_000L)
        insert("b", 2_000L)
        insert("c", 1_000L)

        repository.setConversationsPinned(listOf("c"), true)
        assertEquals(listOf("c", "a", "b"), listed())

        repository.setConversationsPinned(listOf("c"), false)
        assertEquals(listOf("a", "b", "c"), listed())
    }

    @Test
    fun `pinning several touches exactly those`() = runTest {
        insert("a", 3_000L)
        insert("b", 2_000L)
        insert("c", 1_000L)

        repository.setConversationsPinned(listOf("b", "c"), true)

        val rows = repository.getConversations().first().associateBy { it.id }
        assertFalse(rows.getValue("a").isPinned)
        assertTrue(rows.getValue("b").isPinned)
        assertTrue(rows.getValue("c").isPinned)
    }

    @Test
    fun `a pinned conversation that is hidden is not on the list, and is first in the hidden list`() = runTest {
        insert("visible", 3_000L)
        insert("hidden-old", 1_000L, hidden = true)
        insert("hidden-pinned", 500L, hidden = true, pinned = true)

        assertEquals(listOf("visible"), listed())
        assertEquals(listOf("hidden-pinned", "hidden-old"), repository.getHiddenConversations().first().map { it.id })
    }

    // Hidden: every surface

    @Test
    fun `hiding takes a conversation out of the list, unhiding puts it back`() = runTest {
        insert("a", 2_000L)
        insert("b", 1_000L)

        repository.setConversationsHidden(listOf("a"), true)
        assertEquals(listOf("b"), listed())
        assertEquals(listOf("a"), repository.getHiddenConversations().first().map { it.id })

        repository.setConversationsHidden(listOf("a"), false)
        assertEquals(listOf("a", "b"), listed())
        assertTrue(repository.getHiddenConversations().first().isEmpty())
    }

    @Test
    fun `every type and status is hidden alike, a whistle and a pending chat included`() = runTest {
        insert("direct", 1L, hidden = true)
        insert("group", 2L, type = "GROUP", hidden = true)
        insert("whistle", 3L, type = "WHISTLE", hidden = true)
        insert("closed-whistle", 4L, type = "WHISTLE", status = "CLOSED", hidden = true)
        insert("pending", 5L, status = "PENDING", hidden = true)

        assertTrue(listed().isEmpty())
        assertEquals(
            setOf("direct", "group", "whistle", "closed-whistle", "pending"),
            repository.getHiddenConversations().first().map { it.id }.toSet(),
        )
    }

    @Test
    fun `the surfaces that must open a hidden conversation still find it`() = runTest {
        insert("hidden", 1_000L, hidden = true)

        assertEquals(listOf("hidden"), repository.getConversationsIncludingHidden().first().map { it.id })
        assertNotNull(conversationDao.getConversationById("hidden"))
        assertTrue(listed().isEmpty())
    }

    @Test
    fun `the recent contacts leave out a hidden conversation`() = runTest {
        insert("shown", 2_000L)
        insert("hidden", 1_000L, hidden = true)

        val visible = conversationDao.getVisibleConversations().first().map { it.id }

        assertEquals(listOf("shown"), visible)
    }

    @Test
    fun `the contact of a hidden conversation is left out of the contact list`() = runTest {
        insert("shown", 2_000L)
        insert("hidden", 1_000L, hidden = true)
        database.contactDao().insertContacts(
            listOf(
                ContactEntity(id = "shown", displayName = "Shown", did = "did:peer:shown"),
                ContactEntity(id = "hidden", displayName = "Hidden", did = "did:peer:hidden"),
            ),
        )

        val contacts = database.contactDao().getAllContacts().first().map { it.id }

        assertEquals(listOf("shown"), contacts)
    }

    @Test
    fun `a hidden note to self is found again, so an account keeps one note whether it is hidden or not`() = runTest {
        val note = repository.getOrCreateNoteToSelf()

        repository.setConversationsHidden(listOf(note.id), true)
        val found = repository.getOrCreateNoteToSelf()

        assertEquals(note.id, found.id)
        assertTrue(found.isHidden)
        assertEquals(listOf(note.id), conversationDao.getConversationsByType("NOTE_TO_SELF").map { it.id })

        repository.setConversationsHidden(listOf(note.id), false)

        assertEquals(listOf(note.id), conversationDao.getConversationsByType("NOTE_TO_SELF").map { it.id })
        assertFalse(repository.getOrCreateNoteToSelf().isHidden)
    }

    // The unread count

    @Test
    fun `the unread badge leaves out hidden and muted conversations and whistles`() = runTest {
        insert("a", 1L, unread = 2)
        insert("hidden", 2L, unread = 5, hidden = true)
        insert("muted", 3L, unread = 7, muted = true)
        insert("whistle", 4L, type = "WHISTLE", unread = 11)

        assertEquals(2, repository.observeUnreadCount().first())
    }

    @Test
    fun `a conversation marked unread by hand counts as one in the badge, until it is read`() = runTest {
        insert("a", 1L, unread = 2)
        insert("b", 2L, markedUnread = true)

        assertEquals(3, repository.observeUnreadCount().first())

        repository.markConversationsRead(listOf("b"))
        assertEquals(2, repository.observeUnreadCount().first())
    }

    // Bulk actions leave the rest alone

    @Test
    fun `marking read clears the unread count and the hand mark of the chosen conversations only`() = runTest {
        insert("a", 3L, unread = 2, markedUnread = true)
        insert("b", 2L, markedUnread = true)
        insert("c", 1L, unread = 4)

        repository.markConversationsRead(listOf("a", "b"))

        val rows = repository.getConversations().first().associateBy { it.id }
        assertFalse(rows.getValue("a").markedUnread)
        assertFalse(rows.getValue("b").markedUnread)
        assertEquals(4, rows.getValue("c").unreadCount)
    }

    @Test
    fun `marking unread sets the hand mark on exactly the chosen conversations`() = runTest {
        insert("a", 3L)
        insert("b", 2L)

        repository.setConversationsMarkedUnread(listOf("a"), true)

        val rows = repository.getConversations().first().associateBy { it.id }
        assertTrue(rows.getValue("a").markedUnread)
        assertFalse(rows.getValue("b").markedUnread)
        assertTrue(rows.getValue("a").hasUnreadMessages)
    }

    @Test
    fun `an empty selection changes nothing`() = runTest {
        insert("a", 1L)

        repository.setConversationsPinned(emptyList(), true)
        repository.setConversationsHidden(emptyList(), true)
        repository.setConversationsMarkedUnread(emptyList(), true)
        repository.markConversationsRead(emptyList())

        val row = repository.getConversations().first().single()
        assertFalse(row.isPinned)
        assertFalse(row.isHidden)
        assertFalse(row.markedUnread)
    }

    @Test
    fun `a chat folded into another by a repeated pairing hands over the name and the picture, only where the kept one has none`() = runTest {
        for (chat in listOf("old", "bare", "older", "kept")) insert(chat, 1_000L)
        for ((chat, nickname) in listOf("old" to "Nick old", "bare" to null, "older" to "Nick older", "kept" to "Nick kept")) {
            database.contactDao().insertContact(ContactEntity(chat, "Peer", "peer-$chat", nickname = nickname))
        }
        for ((rev, chat) in listOf("old", "older", "kept").withIndex()) {
            database.contactPictureDao().put(ContactPictureEntity(chat, byteArrayOf(rev.toByte()), rev + 1L))
        }

        repository.foldDirectConversation("old", "bare")
        repository.foldDirectConversation("older", "kept")

        assertEquals(ContactLocal("Nick old", 1L), conversationDao.localOf("bare"))
        assertEquals(ContactLocal("Nick kept", 3L), conversationDao.localOf("kept"))
        // Both kept chats are reported; a picture only where one moved
        verify(sync).conversationsChanged(listOf("bare"))
        verify(sync).conversationsChanged(listOf("kept"))
        verify(sync).pictureChanged("bare")
        verify(sync, never()).pictureChanged("kept")
    }
}
