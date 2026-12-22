package com.nyx.nyxchat.data.local.database.mapper

import com.nyx.nyxchat.data.local.database.entity.AttachmentSummary
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageWithAttachments
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.domain.model.MentionsCodec
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderRepeat

/**
 * Mapper for converting between MessageEntity and Message domain model.
 *
 * A message's attachments live in their own rows (`attachments`, v7), which the repository writes
 * and reads next to the message; [AttachmentMapper] turns them into the domain items.
 * `messages.attachment_references` stays in the schema, because dropping it would not be additive,
 * but it is neither written nor read.
 */
object MessageMapper {

    /**
     * Convert MessageEntity to domain Message model, with the message's attachment rows.
     */
    fun toDomainModel(entity: MessageEntity, attachments: List<AttachmentSummary> = emptyList()): Message = Message(
        id = entity.id,
        wireId = entity.wireId,
        wireSenderId = entity.wireSenderId,
        conversationId = entity.conversationId,
        senderId = entity.senderId,
        content = entity.content,
        timestamp = entity.timestamp,
        status = MessageStatus.valueOf(entity.status),
        type = MessageType.valueOf(entity.type),
        attachments = AttachmentMapper.toDomainModels(attachments),
        replyTo = replyToOf(entity),
        linkPreview = LinkPreviewCodec.decodeStored(entity.linkPreview),
        mentions = MentionsCodec.decodeStored(entity.mentions, entity.content),
        editedAt = entity.editedAt,
        ttlSecs = entity.ttlSecs,
        expiresAt = entity.expiresAt,
        viewOnce = entity.viewOnce,
        viewedAt = entity.viewedAt,
        scheduledAt = entity.scheduledAt,
        reminder = entity.remindAt?.let { Reminder(it, ReminderRepeat.fromWire(entity.repeat)) },
    )

    /**
     * The quote a row keeps. A row with only the id column, which nothing wrote before v15, still
     * reads as a reply, with nothing but the id to show.
     */
    private fun replyToOf(entity: MessageEntity): ReplyTo? = ReplyToCodec.decode(entity.replyQuote)
        ?: entity.replyToMessageId?.let { ReplyTo(id = it, senderId = "", kind = ReplyKind.TEXT) }

    /**
     * Convert a message row loaded with its attachment rows to the domain Message model.
     */
    fun toDomainModel(row: MessageWithAttachments): Message = toDomainModel(row.message, row.attachments)

    /**
     * Convert domain Message model to MessageEntity. The attachments are not part of the row.
     */
    fun toEntity(message: Message): MessageEntity = MessageEntity(
        id = message.id,
        wireId = message.wireId,
        wireSenderId = message.wireSenderId,
        conversationId = message.conversationId,
        senderId = message.senderId,
        content = message.content,
        timestamp = message.timestamp,
        status = message.status.name,
        type = message.type.name,
        attachmentReferences = null,
        replyToMessageId = message.replyTo?.id,
        replyQuote = message.replyTo?.let(ReplyToCodec::encode),
        linkPreview = message.linkPreview?.let(LinkPreviewCodec::encodeStored),
        mentions = MentionsCodec.encodeStored(message.mentions),
        ttlSecs = message.ttlSecs,
        expiresAt = message.expiresAt,
        viewOnce = message.viewOnce,
        viewedAt = message.viewedAt,
        editedAt = message.editedAt,
        scheduledAt = message.scheduledAt,
        remindAt = message.reminder?.at,
        repeat = (message.reminder?.repeat ?: ReminderRepeat.NONE).wire,
    )

    /**
     * Convert multiple entities to domain models.
     */
    fun toDomainModels(entities: List<MessageEntity>): List<Message> = entities.map { toDomainModel(it) }

    /**
     * Convert multiple message rows, each loaded with its attachment rows, to domain models.
     */
    fun toDomainModelsWithAttachments(rows: List<MessageWithAttachments>): List<Message> = rows.map { toDomainModel(it) }

    /**
     * Convert multiple domain models to entities.
     */
    fun toEntities(messages: List<Message>): List<MessageEntity> = messages.map { toEntity(it) }
}
