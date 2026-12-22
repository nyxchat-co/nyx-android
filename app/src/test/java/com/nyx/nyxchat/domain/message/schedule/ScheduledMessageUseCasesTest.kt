package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.domain.model.AppError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Changing and ending a scheduled message from its menu: the rules, and what is said when it went first. */
class ScheduledMessageUseCasesTest {

    private val scheduled = FakeScheduledMessages(scheduledMessage("m", at = 5_000))
    private var now = 1_000L
    private val clock = ScheduleClock { now }

    @Test
    fun `should move to a time ahead and refuse one that is not`() = runTest {
        val reschedule = RescheduleMessageUseCase(scheduled, clock)

        assertEquals(ScheduledChange.DONE, reschedule("m", 9_000))
        assertEquals(9_000L, scheduled.rows.value.single().scheduledAt)

        val refusal = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { reschedule("m", 1_000) } }
        assertEquals(ScheduleMessageUseCase.FIELD_TIME, refusal.field)
        assertEquals(9_000L, scheduled.rows.value.single().scheduledAt)
    }

    @Test
    fun `should say gone for a message that was sent or deleted meanwhile`() = runTest {
        val reschedule = RescheduleMessageUseCase(scheduled, clock)
        val edit = EditScheduledMessageUseCase(scheduled)
        val cancel = CancelScheduledMessageUseCase(scheduled)
        scheduled.sendScheduled("m", 2_000)

        assertEquals(ScheduledChange.GONE, reschedule("m", 9_000))
        assertEquals(ScheduledChange.GONE, edit("m", "text", hasAttachments = false))
        assertEquals(ScheduledChange.GONE, cancel("m"))
    }

    @Test
    fun `should replace the text trimmed, and refuse an empty one unless the message has attachments`() = runTest {
        val edit = EditScheduledMessageUseCase(scheduled)

        assertEquals(ScheduledChange.DONE, edit("m", "  new text \n", hasAttachments = false))
        assertEquals("new text", scheduled.rows.value.single().content)

        assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { edit("m", "   ", hasAttachments = false) } }
        assertEquals("new text", scheduled.rows.value.single().content)

        assertEquals(ScheduledChange.DONE, edit("m", "", hasAttachments = true))
        assertEquals("", scheduled.rows.value.single().content)
    }

    @Test
    fun `should hold an edited text to the budget of a chat text`() = runTest {
        val edit = EditScheduledMessageUseCase(scheduled)

        assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { edit("m", "x".repeat(200_000), hasAttachments = false) } }

        assertEquals("hello", scheduled.rows.value.single().content)
    }

    @Test
    fun `should hold the caption of an attachment message to the limit of a caption at send`() = runTest {
        val edit = EditScheduledMessageUseCase(scheduled)
        val max = com.nyx.nyxchat.constants.AppConstants.Validation.MAX_MESSAGE_LENGTH

        assertEquals(ScheduledChange.DONE, edit("m", "x".repeat(max), hasAttachments = true))
        val refusal = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { edit("m", "x".repeat(max + 1), hasAttachments = true) } }

        assertEquals(com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase.FIELD_CAPTION, refusal.field)
        assertEquals("x".repeat(max), scheduled.rows.value.single().content)
    }

    @Test
    fun `should strip U+0000 from an edited text`() = runTest {
        val edit = EditScheduledMessageUseCase(scheduled)

        assertEquals(ScheduledChange.DONE, edit("m", "a\u0000b", hasAttachments = true))

        assertEquals("ab", scheduled.rows.value.single().content)
    }

    @Test
    fun `should refuse a caption on a view-once message and take an empty one`() = runTest {
        val edit = EditScheduledMessageUseCase(scheduled)

        val refusal = assertThrows(AppError.ValidationError::class.java) { kotlinx.coroutines.runBlocking { edit("m", "a line", hasAttachments = true, viewOnce = true) } }

        assertEquals(com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase.FIELD_CAPTION, refusal.field)
        assertEquals("hello", scheduled.rows.value.single().content)
        assertEquals(ScheduledChange.DONE, edit("m", "  ", hasAttachments = true, viewOnce = true))
    }

    @Test
    fun `should delete a scheduled message`() = runTest {
        val cancel = CancelScheduledMessageUseCase(scheduled)

        assertEquals(ScheduledChange.DONE, cancel("m"))

        assertEquals(emptyList<Any>(), scheduled.rows.value)
    }

    @Test
    fun `should send now through the pass that sends what is due`() = runTest {
        val sendDue = SendDueScheduledMessagesUseCase(
            session = { true },
            scheduled = { scheduled },
            alarm = RecordingScheduledAlarm(),
            clock = clock,
        )
        val sendNow = SendScheduledNowUseCase(sendDue)

        assertEquals(ScheduledChange.DONE, sendNow("m"))
        assertEquals(ScheduledChange.GONE, sendNow("m"))
    }
}
