package com.nyx.nyxchat.data.attachments.view

import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.buffer
import javax.inject.Inject
import javax.inject.Singleton

/** Reads a whole attachment of this device through its cipher, each chunk authenticated and the session checked before it. */
@Singleton
class DecryptedBytes @Inject constructor(
    private val store: AttachmentViewStore,
    private val cipher: BlobCipher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    /**
     * The plaintext of [attachmentId], which must be of [kind] and at most [maxBytes] long. The caller overwrites the array when it is done.
     *
     * @throws AttachmentViewException when the item is missing, not whole on this device, of another kind, too long or damaged
     */
    suspend fun of(attachmentId: String, kind: AttachmentKind, maxBytes: Long): ByteArray {
        val item = store.item(attachmentId) ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
        if (item.kind != kind.name) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        if (item.readability() != Readability.WHOLE) throw AttachmentViewException(AttachmentViewException.Reason.NOT_AVAILABLE)
        if (item.size > maxBytes) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        return withContext(ioDispatcher) { BlobPlaintextSource.open(item, store, cipher).buffer().use { it.readByteArray(item.size) } }
    }
}
