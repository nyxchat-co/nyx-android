package com.nyx.nyxchat.data.attachments.transfer

import java.io.OutputStream

/**
 * The download call of the blob transports (`docs/protocols/attachments.md`, "Mediator control frames and transport"): one GET of an object from an
 * offset. [BlobHttpClient] implements it; the transfer layer reaches it through this port, so its
 * tests answer with fakes.
 */
interface BlobDownloads {
    /** [BlobHttpClient.get]. */
    suspend fun get(target: BlobTarget, blobId: String, ciphertextSize: Long, offset: Long, sink: OutputStream): BlobGetResult
}
