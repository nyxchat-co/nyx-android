package com.nyx.nyxchat.data.attachments.view

import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.media.video.BlobRandomBytes
import com.nyx.nyxchat.data.attachments.media.video.RandomBytes
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** A video of this device read through its cipher a chunk at a time, each chunk authenticated and the session checked before it, so the video is never whole in memory. */
@Singleton
class DecryptedVideo @Inject constructor(
    private val store: AttachmentViewStore,
    private val cipher: BlobCipher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    /**
     * The content of [attachmentId], a video that is whole on this device; the caller closes it.
     *
     * @throws AttachmentViewException when the item is missing, not a video, not whole here, too long or damaged
     */
    suspend fun open(attachmentId: String): RandomBytes {
        val item = store.item(attachmentId) ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
        if (item.kind != AttachmentKind.VIDEO.name) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        if (item.readability() != Readability.WHOLE) throw AttachmentViewException(AttachmentViewException.Reason.NOT_AVAILABLE)
        if (item.size > MAX_VIDEO_BYTES) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        val (reader, file) = withContext(ioDispatcher) { BlobPlaintextSource.openReader(item, store, cipher) }
        return BlobRandomBytes(reader, file, store::requireSession)
    }

    private companion object {
        const val MAX_VIDEO_BYTES = 100L * 1024 * 1024
    }
}
