package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Follows what a whistle thread's organisation takes from the source, its `whistle_features`
 * record (`docs/protocols/attachments.md`), so the composer's attach control and mic follow a
 * change of it without the chat being reopened.
 */
class ObserveWhistleAttachmentSupportUseCase @Inject constructor(
    private val whistleAttachments: WhistleAttachmentsRepository,
) {
    /** [conversationId]'s record, now and on every change. */
    operator fun invoke(conversationId: String): Flow<PeerAttachmentSupport> = whistleAttachments.observeSupport(conversationId)
}

/**
 * Whether this device has sent an image in a whistle thread yet, in any state: the photo warning
 * of the attachments protocol comes before the first one only.
 */
class HasSentWhistleImageUseCase @Inject constructor(
    private val whistleAttachments: WhistleAttachmentsRepository,
) {
    suspend operator fun invoke(conversationId: String): Boolean = whistleAttachments.hasSentImage(conversationId)
}
