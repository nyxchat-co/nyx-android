package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.reminder.Reminder
import java.util.UUID

/**
 * Domain model representing a message in the application.
 *
 * This model is independent of the data layer implementation and contains
 * all information needed to display and manage messages in conversations.
 *
 * @property id Identifier of the message on this device. It is a local key, never compared with an
 * id read from a frame; the message's identity is ([wireSenderId], [wireId]) ([MessageRef])
 * @property conversationId ID of the conversation this message belongs to
 * @property senderId ID of the user who sent the message, as this device attributes it: when we join a
 * group again our earlier messages move to our new group DID, so it can differ from [wireSenderId]
 * @property content Text content of the message
 * @property timestamp When the message was sent (Unix timestamp)
 * @property status Current delivery status of the message
 * @property type Type of message content
 * @property attachments The message's attachment items, in item order; empty for a text message
 * @property replyTo What this message replies to, if it is a reply
 * @property linkPreview The preview of a link in [content], if it has one; sender-built, never fetched on receive
 * @property mentions The members a group message names, checked against [content]; empty for any other message
 * @property editedAt The author's counter of the last edit applied (epoch millis), if it was edited
 * @property ttlSecs The lifetime in seconds the message carries (its own `timer`), or null for none
 * @property expiresAt When the message goes (epoch millis), or null while its clock has not started
 * @property viewOnce Whether the message is a view-once photo or video
 * @property viewedAt When a view-once message was opened (epoch millis), or null
 * @property scheduledAt When a [MessageStatus.SCHEDULED] message is to be sent (epoch millis); null for every other message, except a scheduled message that failed before its time, which keeps it so the outbox does not send it early. While it is scheduled [timestamp] holds the same time, which puts it at the bottom of the chat, and the send replaces it with the send's own time
 * @property reminder When the note reminds its owner, in the Note to self chat; null for a message with none
 * @property wireId The DIDComm id the message travels under, unique per sender. Our own message has
 * the same value as [id]; a received one has the id of its frame, and a local [id] of its own
 * @property wireSenderId The DID the message travelled under, which peers know it by and which a
 * quote or a delete of it names. [senderId] at creation, and unlike it rewritten only when a whistle's organisation moves its thread to a new DID
 */
data class Message(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val content: String,
    val timestamp: Long,
    val status: MessageStatus,
    val type: MessageType,
    val attachments: List<Attachment> = emptyList(),
    val replyTo: ReplyTo? = null,
    val linkPreview: LinkPreview? = null,
    val mentions: List<Mention> = emptyList(),
    val editedAt: Long? = null,
    val wireId: String = id,
    val wireSenderId: String = senderId,
    val ttlSecs: Int? = null,
    val expiresAt: Long? = null,
    val viewOnce: Boolean = false,
    val viewedAt: Long? = null,
    val scheduledAt: Long? = null,
    val reminder: Reminder? = null,
) {

    /** The message's identity: the DID it travelled under and the id its sender gave it. */
    val ref: MessageRef
        get() = MessageRef(wireSenderId, wireId)

    companion object {
        /**
         * Create a new text message
         */
        fun createTextMessage(
            conversationId: String,
            senderId: String,
            content: String,
        ): Message = Message(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderId = senderId,
            content = content,
            timestamp = System.currentTimeMillis(),
            status = MessageStatus.SENDING,
            type = MessageType.TEXT,
        )
    }
}

/**
 * Message delivery status.
 */
enum class MessageStatus {
    /** Message is being sent to server */
    SENDING,

    /** Message was successfully sent to server */
    SENT,

    /** Message was delivered to recipient's device */
    DELIVERED,

    /** Message was read by recipient */
    READ,

    /** Message failed to send */
    FAILED,

    /**
     * Message is held on this device until its time ([Message.scheduledAt]): nothing of it
     * has reached the mediator or the blob store, and a text or an attachment message leaves
     * through the normal send path once the time has come and the session is unlocked.
     */
    SCHEDULED,
}

/**
 * Type of message content.
 */
enum class MessageType {
    /** Plain text message */
    TEXT,

    /** Image attachment */
    IMAGE,

    /** Video attachment */
    VIDEO,

    /** Audio/voice message */
    AUDIO,

    /** Generic file attachment */
    FILE,

    /** Location sharing */
    LOCATION,

    /** System-generated message (e.g., "User joined") */
    SYSTEM,
}
