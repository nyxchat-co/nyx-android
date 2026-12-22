package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportOptions

/**
 * Received items taken out of the app at the user's tap (`docs/protocols/attachments.md`, "On the device"): saved into a
 * document the user created, or handed to another app through a copy that lives for one intent.
 *
 * Every call decrypts under the session check, and every action is checked against what the item
 * offers again, whatever the UI showed.
 */
interface AttachmentExportRepository {
    /**
     * What [attachmentId] offers, with the name and the type a save of it creates, both from what
     * its bytes are (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"). Its first bytes are decrypted and sniffed for it,
     * since what may go to another app depends on them; a save takes the type the download
     * sniffed when there is one. Nothing is offered for an item that is gone, not on this device,
     * or whose content does not open, nor while the session is locked.
     */
    suspend fun options(attachmentId: String): ExportOptions

    /**
     * "Open with" or "Share" of [attachmentId]: its content is decrypted into a copy that only the
     * app the UI starts can read.
     *
     * @return [ExportAttachmentResult.HandedOver], or [ExportAttachmentResult.Refused] with nothing
     *   left behind
     */
    suspend fun handOver(attachmentId: String, action: ExportAction): ExportAttachmentResult

    /**
     * "Save to device" of [attachmentId] into [documentUri], the document the user created with SAF
     * `CreateDocument`: the content streams into it, with no copy anywhere else.
     *
     * @return [ExportAttachmentResult.Saved], or [ExportAttachmentResult.Refused], the document
     *   deleted where its provider allows
     */
    suspend fun save(attachmentId: String, documentUri: String): ExportAttachmentResult

    /** The other app returned from [handover]: its copy is deleted now. */
    suspend fun finished(handover: ExportHandover)
}
