package com.nyx.nyxchat.domain.attachment.model

import com.nyx.nyxchat.domain.model.AppError

/**
 * Why a whistle thread takes no attachment message of this shape (`docs/protocols/attachments.md`).
 * `SendAttachmentsUseCase` refuses it before anything is stored, with the
 * [AppError.ValidationError] of [error], whose `field` names the reason; [of] reads it back, so the
 * composer can say which rule the message broke.
 *
 * @property field the `field` of the validation error that carries this reason
 */
enum class AttachmentRefusal(val field: String) {
    /** The thread lists no `attachments/1`, or has said nothing yet: its organisation takes no attachment. */
    NOT_ACCEPTED("whistle_attachments"),

    /** An item's kind is not in the thread's `receive` list. */
    KIND_NOT_ACCEPTED("whistle_attachment_kind"),

    /** An item's padded size is over the thread's `max_bytes`. */
    TOO_LARGE("whistle_attachment_size"),

    /** A photo or video sent as a file: in a whistle every photo is re-encoded, and there is no "send as file". */
    PHOTO_AS_FILE("whistle_photo_as_file"),
    ;

    /** The error the refusal is thrown as; its message names the rule and no value. */
    fun error(): AppError.ValidationError = AppError.ValidationError(message = "Whistle refuses this attachment: $name", field = field)

    companion object {
        /** The reason [error] carries, or null when it is not an attachment refusal. */
        fun of(error: AppError): AttachmentRefusal? {
            val field = (error as? AppError.ValidationError)?.field ?: return null
            return entries.firstOrNull { it.field == field }
        }
    }
}
