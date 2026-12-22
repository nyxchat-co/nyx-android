package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.chat.ScheduleRules
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.MessageText
import javax.inject.Inject
import javax.inject.Singleton

/** What a change to a scheduled message came to. */
enum class ScheduledChange {
    /** The message changed. */
    DONE,

    /** The message was sent, deleted or never scheduled by the time the change reached it: nothing changed. */
    GONE,
}

/**
 * Moves a scheduled message to another time. The new time is held to the same rule as the
 * first: strictly in the future, [AppError.ValidationError] over
 * [ScheduleMessageUseCase.FIELD_TIME] otherwise. The alarm follows the row by itself
 * ([ScheduledMessageRepository.observeNextScheduledAt]).
 */
@Singleton
class RescheduleMessageUseCase @Inject constructor(
    private val scheduled: ScheduledMessageRepository,
    private val clock: ScheduleClock,
) {
    suspend operator fun invoke(messageId: String, at: Long): ScheduledChange {
        if (!ScheduleRules.isAcceptable(at, clock.now())) throw AppError.ValidationError("A message is scheduled for a time to come", field = ScheduleMessageUseCase.FIELD_TIME)
        return if (scheduled.reschedule(messageId, at)) ScheduledChange.DONE else ScheduledChange.GONE
    }
}

/**
 * Replaces the text of a scheduled message, held to the same budget as a send. The text
 * as typed is stored, trimmed; one with nothing in it is refused with [AppError.ValidationError],
 * since an empty message would have nothing to send.
 *
 * A scheduled message with attachment items takes the new text as its caption, which may be empty,
 * under the rules of a caption at send ([SendAttachmentsUseCase]): U+0000 removed, at most
 * [AppConstants.Validation.MAX_MESSAGE_LENGTH] characters, and none at all on a view-once message
 * ([SendAttachmentsUseCase.FIELD_CAPTION] when refused). Otherwise the message would be built
 * at its time, refused there and fail for good.
 */
@Singleton
class EditScheduledMessageUseCase @Inject constructor(
    private val scheduled: ScheduledMessageRepository,
) {
    suspend operator fun invoke(messageId: String, text: String, hasAttachments: Boolean, viewOnce: Boolean = false): ScheduledChange {
        val trimmed = MessageText.withoutNul(text).trim()
        if (MessageText.isOverChatBudget(trimmed)) throw AppError.ValidationError("Message is too long")
        if (!hasAttachments && !MessageText.hasText(trimmed)) throw AppError.ValidationError("A message has text to send")
        if (hasAttachments) {
            if (viewOnce && trimmed.isNotEmpty()) throw AppError.ValidationError("A view-once message takes no caption", field = SendAttachmentsUseCase.FIELD_CAPTION)
            if (trimmed.length > AppConstants.Validation.MAX_MESSAGE_LENGTH) throw AppError.ValidationError("Caption is too long", field = SendAttachmentsUseCase.FIELD_CAPTION)
        }
        return if (scheduled.editText(messageId, trimmed)) ScheduledChange.DONE else ScheduledChange.GONE
    }
}

/** Sends a scheduled message now, ahead of its time ("Send now"), through the path a due one takes. */
@Singleton
class SendScheduledNowUseCase @Inject constructor(
    private val sendDue: SendDueScheduledMessagesUseCase,
) {
    suspend operator fun invoke(messageId: String): ScheduledChange = if (sendDue.sendNow(messageId)) ScheduledChange.DONE else ScheduledChange.GONE
}

/** Deletes a scheduled message with its items and files; nothing of it had left the device. */
@Singleton
class CancelScheduledMessageUseCase @Inject constructor(
    private val scheduled: ScheduledMessageRepository,
) {
    suspend operator fun invoke(messageId: String): ScheduledChange = if (scheduled.cancel(messageId)) ScheduledChange.DONE else ScheduledChange.GONE
}
