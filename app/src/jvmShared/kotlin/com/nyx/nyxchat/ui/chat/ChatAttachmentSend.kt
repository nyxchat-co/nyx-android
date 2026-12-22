package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentRefusal
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.utils.logging.Logger

/**
 * The attachments protocol text for what [SendAttachmentsUseCase] refused, by the field its refusal names: a
 * whistle thread's refusal, whichever rule it names ([AttachmentRefusal]), is "The organisation
 * doesn't accept this file".
 */
internal fun refusalMessage(error: Exception): Int {
    // The refusal's kind and field only: they name a rule, never the user's content
    Logger.w(TAG, "Send refused: ${error.javaClass.simpleName} ${(error as? AppError.ValidationError)?.field.orEmpty()} ${(error as? AppError)?.let(AttachmentRefusal::of)}")
    if ((error as? AppError)?.let(AttachmentRefusal::of) != null) return R.string.attachment_error_not_accepted
    return when ((error as? AppError.ValidationError)?.field) {
        SendAttachmentsUseCase.FIELD_CAPTION -> R.string.error_message_too_long
        SendAttachmentsUseCase.FIELD_ITEMS -> R.string.attachment_error_too_many_items
        SendAttachmentsUseCase.FIELD_CONVERSATION -> R.string.attachment_error_not_available
        SendAttachmentsUseCase.FIELD_TIME -> R.string.schedule_past_time
        else -> R.string.attachment_error_not_sent
    }
}

/**
 * What Send was pressed on: the items, in selection order, the draft as typed, its caption and
 * our DID. In a whistle thread it waits while the warnings are up, so what was confirmed is what
 * goes, and a pick that lands meanwhile stays in the selection for the next Send.
 */
internal data class AttachmentSend(
    val items: List<PendingAttachment>,
    val typed: String,
    val caption: String?,
    val senderDid: String,
)
