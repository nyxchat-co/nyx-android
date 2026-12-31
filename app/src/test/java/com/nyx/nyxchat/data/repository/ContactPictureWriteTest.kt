package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The picture the user gives a contact: each one has a later revision than the last, and only a direct chat takes one. */
@RunWith(RobolectricTestRunner::class)
class ContactPictureWriteTest {
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
    private var now = 100L
    private val repository = ContactRepositoryImpl(database.contactDao(), database.conversationDao(), database.contactPictureDao(), InlineTransactionRunner) { now }

    @After
    fun tearDown() = database.close()

    private suspend fun chat(id: String, type: ConversationType) = database.conversationDao().insertConversation(
        ConversationMapper.toEntity(Conversation(id, "Ana", emptyList(), null, 0, false, 0, 0, type, ConversationStatus.ACTIVE, null)),
    )

    @Test
    fun `should store a picture with a later revision than the one it replaces, even when the clock went back, and remove it`() = runTest {
        chat("c", ConversationType.DIRECT)
        val pictures = database.contactPictureDao()

        repository.setPicture("c", byteArrayOf(1))
        now = 5
        repository.setPicture("c", byteArrayOf(2))

        assertArrayEquals(byteArrayOf(2), pictures.of("c"))
        assertEquals(101L, pictures.revOf("c"))

        repository.setPicture("c", null)
        assertNull(pictures.of("c"))
    }

    @Test
    fun `should give no picture to a group, a whistle or a chat that is gone`() = runTest {
        chat("g", ConversationType.GROUP)
        chat("w", ConversationType.WHISTLE)

        for (id in listOf("g", "w", "gone")) {
            repository.setPicture(id, byteArrayOf(1))

            assertNull(id, database.contactPictureDao().of(id))
        }
    }
}
