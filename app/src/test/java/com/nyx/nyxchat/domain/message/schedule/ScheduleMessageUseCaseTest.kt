package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Scheduling a text: the row it stores, and the refusals that store nothing. */
class ScheduleMessageUseCaseTest {

    private val messages: MessageRepository = mock()
    private val scheduled = FakeScheduledMessages()
    private var now = 1_000L
    private val useCase = ScheduleMessageUseCase(messages, scheduled, ScheduleClock { now })

    private fun conversation(type: ConversationType, status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
        id = "c",
        name = null,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = status,
        avatarUrl = null,
    )

    private suspend fun chat(type: ConversationType = ConversationType.DIRECT) = whenever(messages.getConversationById("c")).thenReturn(conversation(type))

    private fun params(at: Long = 5_000L, content: String = "Good morning") = ScheduleMessageParams("c", content, "me", at)

    @Test
    fun `should store a scheduled message with its time, in its time order, and send nothing`() = runTest {
        chat()

        val stored = useCase(params(at = 5_000))

        assertEquals(MessageStatus.SCHEDULED, stored.status)
        assertEquals(5_000L, stored.scheduledAt)
        // Its time stands in for a send time, so the bubble sits at the bottom
        assertEquals(5_000L, stored.timestamp)
        assertEquals(listOf(stored), scheduled.rows.value)
        assertTrue(scheduled.claims.isEmpty())
        verify(messages, never()).sendMessage(any())
    }

    @Test
    fun `should refuse a time that is now or past, and store nothing`() = runTest {
        chat()

        listOf(1_000L, 999L, 0L).forEach { at ->
            val refusal = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params(at = at)) } }
            assertEquals(ScheduleMessageUseCase.FIELD_TIME, refusal.field)
        }
        assertTrue(scheduled.rows.value.isEmpty())
    }

    @Test
    fun `should refuse a whistle thread and the note to self, and store nothing`() = runTest {
        listOf(ConversationType.WHISTLE, ConversationType.NOTE_TO_SELF).forEach { type ->
            chat(type)

            val refusal = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params()) } }

            assertEquals(type.name, ScheduleMessageUseCase.FIELD_CONVERSATION, refusal.field)
        }
        assertTrue(scheduled.rows.value.isEmpty())
    }

    @Test
    fun `should refuse a chat that is gone`() = runTest {
        whenever(messages.getConversationById("c")).thenReturn(null)

        assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params()) } }

        assertTrue(scheduled.rows.value.isEmpty())
    }

    @Test
    fun `should hold a scheduled text to the budget of any chat text`() = runTest {
        chat()

        assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params(content = "x".repeat(200_000))) } }

        assertTrue(scheduled.rows.value.isEmpty())
    }

    @Test
    fun `should judge the time against the clock when it is asked, not when the use case was built`() = runTest {
        chat()
        now = 6_000

        assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { useCase(params(at = 5_000)) } }

        assertTrue(scheduled.rows.value.isEmpty())
    }
}
