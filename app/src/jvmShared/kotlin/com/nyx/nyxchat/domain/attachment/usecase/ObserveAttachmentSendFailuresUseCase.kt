package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Follows why each attachment message of this process failed for good, by message id
 * (`docs/protocols/attachments.md`, "On the device"), so a chat can put the reason under the bubble beside
 * Retry. Every chat sees the same map; a message's reason goes when it is sent again or cancelled.
 */
@Singleton
class ObserveAttachmentSendFailuresUseCase @Inject constructor(
    private val transfers: AttachmentTransferRepository,
) : NoParamsSyncUseCase<Flow<Map<String, AttachmentSendFailure>>> {

    override operator fun invoke(): Flow<Map<String, AttachmentSendFailure>> = transfers.sendFailures
}
