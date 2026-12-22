package com.nyx.nyxchat.data.attachments.transfer

import java.io.File

/**
 * The upload calls of the blob transports (`docs/protocols/attachments.md`, "Mediator control frames and transport"): one PUT of a byte range and the
 * status query. [BlobHttpClient] implements it; the transfer layer reaches it through this port, so
 * its tests answer with fakes.
 */
interface BlobUploads {
    /** [BlobHttpClient.put]. */
    suspend fun put(target: BlobTarget, ciphertextSize: Long, file: File, offset: Long, length: Long): BlobPutResult

    /** [BlobHttpClient.queryUpload]. */
    suspend fun queryUpload(target: BlobTarget, ciphertextSize: Long): BlobPutResult
}
