package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.model.Message

/**
 * Step 4 of the send pipeline (`docs/protocols/attachments.md`, "On the device"): the descriptor of a message whose items are
 * all uploaded goes through the chat send path. `MessageRepositoryImpl` implements it.
 */
interface AttachmentDispatch {
    /**
     * Sends the descriptor of [messageId], a `SENDING` message whose items are all `UPLOADED`, the
     * way a text of its conversation goes: the conversation's send queue, the wait for an
     * authenticated socket, the group fan-out with the attachments protocol fallback for members that
     * cannot take it, and the compare-and-set settle. It never dials, and no packed copy goes into
     * the Navia store. A message another send of this process holds already, such as a resend's,
     * is left to it, so the descriptor goes once.
     *
     * @return the message as the database then holds it: `SENT`, `DELIVERED` or `FAILED`; a message
     *   that is no longer `SENDING`, or that another send holds, as it is; null when it is gone
     */
    suspend fun dispatchUploaded(messageId: String): Message?

    /**
     * Whether [messageId] waits for the other side alone, however much of it is uploaded: for the keys of a session, or for an
     * invitee of its group to join. Nothing this device does sends it, and what arrives then does.
     */
    suspend fun awaitsPeer(messageId: String): Boolean
}
