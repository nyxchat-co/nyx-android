package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentRequest
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportRefusal
import com.nyx.nyxchat.domain.attachment.repository.AttachmentExportRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Takes an item out of the app at the user's tap (`docs/protocols/attachments.md`, "On the device"), one received and here or
 * one this device sent, and never a view-once item:
 *
 * - [ExportAttachmentRequest.Options]: what the item offers, the confirmation an "Open with" or a
 *   "Share" of it asks for first, and the document a save of it creates, named and typed by what
 *   its bytes are. Direct and group conversations only; nothing in a whistle thread, and nothing
 *   for an item that is not on this device.
 * - [ExportAttachmentRequest.HandOver]: "Open with" or "Share", once the user confirmed. The item is
 *   decrypted into a copy that the one app the UI starts can read; the copy goes when that app
 *   returns ([ExportAttachmentRequest.Finished]), after 10 minutes at the latest, and at the app
 *   lock.
 * - [ExportAttachmentRequest.Save]: "Save to device" into the document the user created with SAF
 *   `CreateDocument` from the options' [com.nyx.nyxchat.domain.attachment.model.SaveDocument],
 *   with no copy anywhere else.
 *
 * Each action is checked again against what the item offers, whatever the UI showed, so a hand-off
 * asked for [ExportAction.SAVE] is refused here and a save of an item that offers none there.
 */
@Singleton
class ExportAttachmentUseCase @Inject constructor(
    private val exports: AttachmentExportRepository,
) : UseCase<ExportAttachmentRequest, ExportAttachmentResult> {

    override suspend operator fun invoke(params: ExportAttachmentRequest): ExportAttachmentResult = when (params) {
        is ExportAttachmentRequest.Options -> ExportAttachmentResult.Offered(exports.options(params.attachmentId))
        is ExportAttachmentRequest.HandOver -> when (params.action) {
            ExportAction.SAVE -> ExportAttachmentResult.Refused(ExportRefusal.NOT_OFFERED)
            ExportAction.OPEN_WITH, ExportAction.SHARE -> exports.handOver(params.attachmentId, params.action)
        }
        is ExportAttachmentRequest.Save -> exports.save(params.attachmentId, params.documentUri)
        is ExportAttachmentRequest.Finished -> {
            exports.finished(params.handover)
            ExportAttachmentResult.Finished
        }
    }
}
