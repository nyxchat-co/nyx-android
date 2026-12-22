package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.chat.ScheduleRules
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.repository.MessageRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parameters for scheduling a text.
 *
 * @property at when it is to be sent, epoch millis
 */
data class ScheduleMessageParams(
    val conversationId: String,
    val content: String,
    val senderId: String,
    val at: Long,
    val replyTo: ReplyTo? = null,
    val linkPreview: LinkPreview? = null,
    val mentions: List<Mention> = emptyList(),
)

/**
 * Schedules a text of ours: the row is stored `SCHEDULED` with its time, in its time order at
 * the bottom of the chat, and nothing leaves the device. An attachment message is scheduled through
 * [com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase] with its time.
 *
 * Refused, with nothing stored, as [AppError.ValidationError] over [FIELD_TIME] for a time that is
 * not in the future, [FIELD_CONVERSATION] for a chat that takes no scheduled message
 * ([ScheduleRules.takes]: not a whistle thread, not the note to self), and with no field for a text
 * over the chat budget.
 */
@Singleton
class ScheduleMessageUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val scheduled: ScheduledMessageRepository,
    private val clock: ScheduleClock,
) : UseCase<ScheduleMessageParams, Message> {

    companion object {
        /** `field` of a refusal over the time. */
        const val FIELD_TIME = "time"

        /** `field` of a refusal over the conversation. */
        const val FIELD_CONVERSATION = "conversation"
    }

    override suspend operator fun invoke(params: ScheduleMessageParams): Message {
        if (!ScheduleRules.isAcceptable(params.at, clock.now())) throw AppError.ValidationError("A message is scheduled for a time to come", field = FIELD_TIME)
        if (MessageText.isOverChatBudget(params.content)) throw AppError.ValidationError("Message is too long")
        val conversation = messageRepository.getConversationById(params.conversationId)
        if (!ScheduleRules.takes(conversation)) throw AppError.ValidationError("This conversation takes no scheduled message", field = FIELD_CONVERSATION)

        val id = UUID.randomUUID().toString()
        val message = Message(
            id = id,
            conversationId = params.conversationId,
            senderId = params.senderId,
            content = params.content,
            // Its time stands in for the send's: the bubble sits at the bottom, in the order it will go
            timestamp = params.at,
            status = MessageStatus.SCHEDULED,
            type = MessageType.TEXT,
            replyTo = params.replyTo,
            linkPreview = params.linkPreview,
            mentions = params.mentions.takeIf { conversation?.type == ConversationType.GROUP }.orEmpty(),
            scheduledAt = params.at,
        )
        return scheduled.storeScheduled(message)
    }
}
