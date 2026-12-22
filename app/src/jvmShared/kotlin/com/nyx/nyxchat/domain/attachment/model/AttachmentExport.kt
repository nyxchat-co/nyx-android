package com.nyx.nyxchat.domain.attachment.model

/**
 * What the user can do with an item outside the app (`docs/protocols/attachments.md`, "On the device"): a received item that
 * is here, or one this device sent. Viewing in the app is not one of them, and nothing is ever
 * saved to the gallery or MediaStore on its own. A view-once item has none of them.
 */
enum class ExportAction {
    /** "Save to device": into a document the user creates with SAF `CreateDocument`. */
    SAVE,

    /** "Open with": `ACTION_VIEW` in another app, a video in the default player or a file. */
    OPEN_WITH,

    /** "Share": `ACTION_SEND` to another app. */
    SHARE,
}

/** The confirmation an "Open with" or a "Share" asks for before it hands the item over. */
enum class ExportWarning {
    /** No confirmation: images, video and voice notes, which a video's default player opens too, cannot fetch anything when they open. */
    NONE,

    /** A file: "The other app may connect to the internet and reveal your IP address and when you opened this file." */
    OTHER_APP,

    /** An OOXML or ODF document: [OTHER_APP], then "Office documents often load content from the internet when they open." */
    OFFICE_DOCUMENT,
}

/**
 * What an item offers: the [actions], the [warning] an "Open with" or a "Share" of it asks the
 * user to confirm first, and the document a "Save to device" of it creates ([save]), there when
 * [actions] holds [ExportAction.SAVE]. [NONE] offers nothing.
 */
data class ExportOptions(
    val actions: Set<ExportAction>,
    val warning: ExportWarning,
    val save: SaveDocument? = null,
) {
    companion object {
        val NONE = ExportOptions(emptySet(), ExportWarning.NONE)
    }
}

/**
 * The document "Save to device" creates with SAF `CreateDocument` (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`",
 * "Saving on the device"): the name it suggests and the type it is created as, both from what the
 * item's bytes are, so a file never lands with an extension its content does not have.
 *
 * @property fileName the sanitised stem with the extension of the bytes' type, or `.bin`
 * @property mediaType that type, or `application/octet-stream` for `.bin`
 */
data class SaveDocument(
    val fileName: String,
    val mediaType: String,
) {
    /** The name and the type stay out, so a save never leaks them into a log. */
    override fun toString(): String = "SaveDocument"
}

/**
 * An item handed to another app for "Open with" or "Share": a copy of its content, readable by
 * that one app until it returns, for 10 minutes at most. The UI starts [action] on
 * [contentUri] and reports back once the other app returns, so the copy goes at once.
 *
 * @property action [ExportAction.OPEN_WITH] or [ExportAction.SHARE]
 * @property contentUri the copy's `content://` URI, as text; it names a random file, never the item
 * @property mediaType the type the item claims, which is on the attachments protocol list
 * @property displayName the item's sanitised file name, for the UI only; the copy is not named by it
 */
data class ExportHandover(
    val action: ExportAction,
    val contentUri: String,
    val mediaType: String,
    val displayName: String,
) {
    /** The URI, the type and the name stay out, so a hand-off never leaks them into a log. */
    override fun toString(): String = "ExportHandover(action=$action)"
}

/** What `ExportAttachmentUseCase` is asked. Each item is named by its local id, never its blob id. */
sealed interface ExportAttachmentRequest {
    /** What the item offers, for the UI to show. */
    data class Options(val attachmentId: String) : ExportAttachmentRequest

    /** "Open with" or "Share", after the user confirmed the item's [ExportOptions.warning]. */
    data class HandOver(val attachmentId: String, val action: ExportAction) : ExportAttachmentRequest

    /** "Save to device" into [documentUri], the document the user created with SAF `CreateDocument`. */
    data class Save(val attachmentId: String, val documentUri: String) : ExportAttachmentRequest {
        override fun toString(): String = "Save(attachmentId=$attachmentId)"
    }

    /** The other app returned from [handover]. */
    data class Finished(val handover: ExportHandover) : ExportAttachmentRequest
}

/** What `ExportAttachmentUseCase` answers. */
sealed interface ExportAttachmentResult {
    /** What the item offers. */
    data class Offered(val options: ExportOptions) : ExportAttachmentResult

    /** The copy is ready: the UI starts [handover] and reports back when the other app returns. */
    data class HandedOver(val handover: ExportHandover) : ExportAttachmentResult

    /** The content is in the user's document. */
    data object Saved : ExportAttachmentResult

    /** The hand-off's copy is gone. */
    data object Finished : ExportAttachmentResult

    /** Nothing was exported, for [reason]. */
    data class Refused(val reason: ExportRefusal) : ExportAttachmentResult
}

/** Why an export did not happen. */
enum class ExportRefusal {
    /** The item does not offer this action: its conversation, its kind, its type or its bytes. */
    NOT_OFFERED,

    /** The item is not on this device: gone, not downloaded, expired, corrupt or refused. */
    NOT_AVAILABLE,

    /** The session is locked: nothing is decrypted until the next PIN. */
    LOCKED,

    /** Its content did not open, or the copy could not be written. */
    FAILED,
}
