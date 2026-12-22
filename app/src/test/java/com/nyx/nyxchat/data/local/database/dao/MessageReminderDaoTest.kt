package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import kotlinx.coroutines.flow.first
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

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageReminderDaoTest {

    private lateinit var database: TestAppDatabase
    private lateinit var messageDao: MessageDao
    private lateinit var conversationDao: ConversationDao

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
        messageDao = database.messageDao()
        conversationDao = database.conversationDao()
        conversationDao.insertConversation(conversation("note", "NOTE_TO_SELF"))
        conversationDao.insertConversation(conversation("chat", "DIRECT"))
        messageDao.insertMessage(message("n1", "note"))
        messageDao.insertMessage(message("n2", "note"))
        messageDao.insertMessage(message("d1", "chat"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should set the reminder of a note and read it back`() = runTest {
        assertEquals(1, messageDao.setReminder("n1", 5_000, "weekly"))

        val row = messageDao.observeReminders().first().single()
        assertEquals(ReminderRow("n1", 5_000, "weekly"), row)
        assertEquals(5_000L, messageDao.getMessageById("n1")?.remindAt)
    }

    @Test
    fun `should refuse a reminder on a message of any other chat`() = runTest {
        assertEquals(0, messageDao.setReminder("d1", 5_000, "none"))

        assertEquals(emptyList<ReminderRow>(), messageDao.observeReminders().first())
    }

    @Test
    fun `should replace and clear a reminder`() = runTest {
        messageDao.setReminder("n1", 5_000, "daily")
        messageDao.setReminder("n1", 9_000, "none")
        assertEquals(ReminderRow("n1", 9_000, "none"), messageDao.observeReminders().first().single())

        messageDao.clearReminder("n1")

        assertNull(messageDao.getMessageById("n1")?.remindAt)
        assertEquals(emptyList<ReminderRow>(), messageDao.observeReminders().first())
    }

    @Test
    fun `should drop the reminder with the note, or with the whole chat`() = runTest {
        messageDao.setReminder("n1", 5_000, "none")
        messageDao.setReminder("n2", 6_000, "none")

        messageDao.deleteMessage(messageDao.getMessageById("n1")!!)
        assertEquals(listOf("n2"), messageDao.observeReminders().first().map { it.id })

        conversationDao.deleteConversationById("note")
        assertEquals(emptyList<ReminderRow>(), messageDao.observeReminders().first())
    }

    @Test
    fun `should read the mute of the note to self chat`() = runTest {
        assertNull(conversationDao.observeNoteToSelfMutedUntil().first())

        conversationDao.insertConversation(conversation("note", "NOTE_TO_SELF").copy(mutedUntil = 7_000))

        assertEquals(7_000L, conversationDao.observeNoteToSelfMutedUntil().first())
    }

    @Test
    fun `should read whether the note to self chat is hidden`() = runTest {
        assertEquals(false, conversationDao.observeNoteToSelfHidden().first() ?: false)

        conversationDao.insertConversation(conversation("note", "NOTE_TO_SELF").copy(isHidden = true))

        assertEquals(true, conversationDao.observeNoteToSelfHidden().first())
    }

    private fun conversation(id: String, type: String) = ConversationEntity(
        id = id,
        displayName = "Chat",
        participants = "[]",
        timestamp = 1_000,
        type = type,
    )

    private fun message(id: String, conversationId: String) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = conversationId,
        senderId = "me",
        content = "text",
        timestamp = 1_000,
        status = "SENT",
        type = "TEXT",
    )
}
