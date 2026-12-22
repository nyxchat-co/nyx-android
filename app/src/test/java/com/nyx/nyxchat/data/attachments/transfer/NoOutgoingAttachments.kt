package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.ConversationType

/**
 * [OutgoingAttachments] for tests of the text send path: no message has attachment items, so every
 * send, resend, sweep and delete takes the text path as it did before attachments.
 */
object NoOutgoingAttachments : OutgoingAttachments {
    override suspend fun hasItems(messageId: String): Boolean = false

    override suspend fun replayOf(messageId: String): OutboxReplay = OutboxReplay.SEND

    override suspend fun descriptorReplayable(messageId: String): Boolean = false

    override suspend fun resumeClaimed(messageId: String): ResendStep = error("no attachment message")

    override suspend fun resendAsNew(messageId: String): String? = error("no attachment message")

    override suspend fun cancel(messageId: String): Boolean = false

    override suspend fun deleteItemsOf(messageId: String): List<String> = emptyList()

    override suspend fun payloadOf(
        messageId: String,
        caption: String,
        recipientDids: List<String>,
        conversationType: ConversationType,
        timer: ChatTimer?,
        viewOnce: Boolean,
    ): AttachmentPayload? = null

    override suspend fun staleState(messageId: String): StaleAttachments = StaleAttachments.NONE

    override suspend fun failForLostSource(messageId: String): Boolean = false

    override suspend fun localFilesOf(conversationId: String): List<String> = emptyList()

    override suspend fun pickedSourcesOf(conversationId: String): List<String> = emptyList()

    override fun releaseSources(sourceUris: List<String>) = Unit

    override suspend fun deleteLocalFiles(localFiles: List<String>) = Unit
}
