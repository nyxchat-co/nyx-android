package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cancels an attachment message this device is still sending, or one that failed to send, from
 * the "Cancel" affordance under its bubble (`docs/protocols/attachments.md`, "On the device"): the blobs it
 * uploaded are deleted on the mediator, then its rows and files, so the bubble disappears.
 *
 * A message whose descriptor already left cannot be cancelled: it is `SENT` or beyond, and the
 * transfer layer returns false with nothing changed.
 */
@Singleton
class CancelAttachmentSendUseCase @Inject constructor(
    private val transfers: AttachmentTransferRepository,
) : UseCase<String, Boolean> {

    /**
     * @param params the message id
     * @return whether the message was cancelled; false, with nothing changed, when it is gone or
     *   was already sent
     */
    override suspend operator fun invoke(params: String): Boolean {
        if (params.isBlank()) return false
        return transfers.cancel(params)
    }
}
