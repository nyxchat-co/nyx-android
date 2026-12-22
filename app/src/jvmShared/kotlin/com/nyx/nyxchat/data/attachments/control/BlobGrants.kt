package com.nyx.nyxchat.data.attachments.control

import com.nyx.nyxchat.data.attachments.transfer.BlobTransport

/**
 * The `blob-*` requests the transfer layer makes (`docs/protocols/attachments.md`, "Mediator control frames and transport"): an upload grant and a
 * delete for the sender, a download grant for the receiver. [BlobControl] implements it; the
 * transfer layer reaches it through this port, so its tests answer with fakes.
 */
interface BlobGrants {
    /** [BlobControl.requestUpload]. */
    suspend fun requestUpload(ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobUploadGrant>

    /** [BlobControl.requestDownload]. */
    suspend fun requestDownload(blobId: String, ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobDownloadGrant>

    /** [BlobControl.delete]. */
    suspend fun delete(blobId: String): BlobControlResult<Unit>
}
