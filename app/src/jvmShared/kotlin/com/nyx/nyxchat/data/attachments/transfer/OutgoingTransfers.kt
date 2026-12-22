package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository

/** What the outbox asks of the transfer layer for a message whose items were not sent yet. */
interface OutgoingTransfers : AttachmentTransferRepository {
    suspend fun descriptorReplayable(messageId: String): Boolean

    suspend fun resend(messageId: String): ResendStep

    suspend fun resendAsNew(messageId: String): String?

    suspend fun failForLostSource(messageId: String): Boolean
}
