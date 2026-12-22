package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.domain.model.Message
import kotlinx.coroutines.flow.Flow

/**
 * The messages that wait on this device for their time. A scheduled message is a row in
 * `SCHEDULED` with its time; nothing of it is packed, queued at the mediator or uploaded before
 * [sendScheduled] claims it, and from there it is an ordinary message in the send path.
 */
interface ScheduledMessageRepository {
    /**
     * Stores [message], a text of ours whose status is `SCHEDULED` and whose
     * [Message.scheduledAt] is its time, as the row the chat shows at the bottom. The
     * conversation's own time does not move: nothing was sent.
     */
    suspend fun storeScheduled(message: Message): Message

    /**
     * Sends [messageId] now, through the path every message takes: the row is claimed
     * `SCHEDULED → SENDING` by compare-and-set with [at] as its time, under the lifetime the chat
     * gives a message sent now, and then a text is packed and sent, while an attachment message goes
     * to the transfer layer, which uploads what it prepared and sends the descriptor. Of two sends
     * of one row, the alarm and "Send now", one wins and the other returns false.
     *
     * @return the message as claimed, `SENDING` with [at] for its time, or null when this call did not
     *   claim the row: it was sent or deleted meanwhile, or never scheduled
     */
    suspend fun sendScheduled(messageId: String, at: Long): Message?

    /** The scheduled messages whose time is at or before [now], in the order they were scheduled to go. */
    suspend fun dueMessages(now: Long): List<Message>

    /** The time of the next scheduled send, or null while nothing is scheduled; emits again on every change. */
    fun observeNextScheduledAt(): Flow<Long?>

    /**
     * Moves [messageId] to [at].
     *
     * @return false when the message was sent or deleted meanwhile
     */
    suspend fun reschedule(messageId: String, at: Long): Boolean

    /**
     * Replaces the text of [messageId] with [text], keeping the link preview only while its link is
     * still in it.
     *
     * @return false when the message was sent or deleted meanwhile
     */
    suspend fun editText(messageId: String, text: String): Boolean

    /**
     * Deletes [messageId] with its attachment items and files, if any. Nothing of it left this
     * device, so there is nobody to tell.
     *
     * @return false when the message was sent or deleted meanwhile
     */
    suspend fun cancel(messageId: String): Boolean
}
