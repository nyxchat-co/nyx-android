package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stops the download of a received item, from the control on the progress ring of its bubble
 * (`docs/protocols/attachments.md`, "On the device"): the transfer layer ends the download, keeps what landed for a later
 * tap, and leaves the item `REMOTE` again, out of the automatic downloads' hands.
 */
@Singleton
class CancelAttachmentDownloadUseCase @Inject constructor(
    private val transfers: AttachmentTransferRepository,
) : UseCase<String, Boolean> {

    /**
     * @param params the local id of the item, never its blob id
     * @return whether a download was stopped; false, with nothing changed, when the item was not
     *   downloading
     */
    override suspend operator fun invoke(params: String): Boolean {
        if (params.isBlank()) return false
        return transfers.stopDownload(params)
    }
}
