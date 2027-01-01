package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.control.BlobRetry
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import java.io.File
import javax.inject.Inject

/**
 * Step 3 of the send pipeline (`docs/protocols/attachments.md`, "On the device") for one item: an upload grant from the
 * mediator, then the resumable upload of its file to what the grant names.
 *
 * - **The grant.** Asked for over `[relay]` alone, for the exact `ct_size`, on the connection
 *   that is open: the request never dials. The blob id and the upload target are stored with the
 *   row `UPLOADING` before a byte is sent.
 * - **A whistle thread's limits.** Before its grant, an item of a whistle thread is held to what
 *   the thread's organisation takes: its kind in the thread's `receive`, its padded size,
 *   known now that it is prepared, within `max_bytes`. Otherwise it fails for good
 *   ([SendFailure.NOT_ACCEPTED]) and nothing is uploaded.
 * - **The upload.** One PUT for an object of up to 8 MiB, otherwise chunks of 8 MiB, each a
 *   multiple of 256 KiB but the last. After each `308` the next chunk starts at what the host says
 *   it persisted, and that offset is stored, so an upload stored as `UPLOADING` resumes from the
 *   status query (an empty PUT naming the total) rather than from zero. Complete, the row becomes `UPLOADED`
 *   with `uploaded_at` on the local clock, and its upload target is cleared.
 * - **What a failure is**: [UploadOutcome.Failed] for good,
 *   [UploadOutcome.Retry] for now, [UploadOutcome.WaitForConnection] for a connection newer than
 *   this one, as [BlobControlFailure.retry] says for the grant. A target the host no longer knows
 *   (`401`, `404`, `410`) is dropped, and the item asks for a new grant, at once.
 *
 * - **What it writes** goes by compare-and-set from the state it last stored ([TransferStore.update]):
 *   an item that a permanent failure, a cancel or a delete moved meanwhile is [UploadOutcome.Gone],
 *   and no further chunk is sent for it.
 * - **The session** is checked again before each chunk: once it is not usable, at a logout
 *   or past the lock deadline, the upload stops by a [CancellationException], with the grant and
 *   the offset stored to resume after the next PIN.
 *
 * An item of the note-to-self conversation is never uploaded: the call ends [UploadOutcome.Gone]
 * before any grant is requested.
 *
 * Each call is one attempt; the back-off between attempts is [TransferRunner]'s. No blob id, URL,
 * handle or token reaches a log: only codes and types do.
 */
class ItemUploader internal constructor(
    private val store: TransferStore,
    private val grants: BlobGrants,
    private val uploads: BlobUploads,
    private val files: AttachmentFileStore,
    private val session: SessionUsableCheck,
    private val whistles: WhistleAttachmentsRepository,
    private val whistleLanes: WhistleBlobLanes = NoWhistleBlobLanes,
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        store: TransferStore,
        grants: BlobGrants,
        uploads: BlobUploads,
        files: AttachmentFileStore,
        session: SessionUsableCheck,
        whistles: WhistleAttachmentsRepository,
        whistleLanes: WhistleBlobLanes,
    ) : this(store, grants, uploads, files, session, whistles, whistleLanes, System::currentTimeMillis)

    /** Uploads [item], an `ENCRYPTED` or `UPLOADING` row. */
    suspend fun upload(item: AttachmentEntity): UploadOutcome {
        val localFile = item.localFile ?: return UploadOutcome.Failed(SendFailure.LOCAL_FILE)
        val file = files.fileFor(localFile)
        val ciphertextSize = NyxBlob.ciphertextSize(item.paddedSize)
        if (!file.isFile || file.length() != ciphertextSize) return UploadOutcome.Failed(SendFailure.LOCAL_FILE)
        // Deleted meanwhile, with its message and conversation: nothing left to send for it
        val conversationType = store.conversationTypeOf(item.messageId) ?: run {
            if (store.message(item.messageId) == null) {
                Logger.w(TAG, "Item's message is gone; nothing to upload")
                return UploadOutcome.Gone
            }
            // Failed for good: left ENCRYPTED, the re-arm would offer it again on every connection
            Logger.w(TAG, "Item's conversation type is unknown; not uploaded")
            return UploadOutcome.Failed(SendFailure.NOT_ACCEPTED)
        }
        // The note to self of an account of one device never leaves it: no grant is asked for, no byte is sent
        if (store.staysLocal(item.messageId)) {
            Logger.w(TAG, "Item belongs to the note to self; not uploaded")
            return UploadOutcome.Gone
        }
        if (conversationType == ConversationType.WHISTLE && !takenByWhistle(item)) {
            Logger.w(TAG, "Item not taken by the whistle thread's organisation")
            return UploadOutcome.Failed(SendFailure.NOT_ACCEPTED)
        }
        // A whistle thread's blob and a mailbox chat's go by their own lane, over the account's own link and Tor, never the main account's
        val lane = whistleLanes.laneOf(item.conversationId)?.let { UploadLane(it.grants, it.uploads, it.mailbox) } ?: if (conversationType == ConversationType.WHISTLE) {
            Logger.w(TAG, "Item's whistle thread has no blob lane; not uploaded")
            return UploadOutcome.Failed(SendFailure.NOT_ACCEPTED)
        } else {
            UploadLane(grants, uploads)
        }
        val transports = TRANSPORTS

        var current = item
        // A fresh grant starts at zero; anything stored asks the host where it stands first
        var queryFirst = true
        repeat(MAX_NEW_GRANTS) {
            val target = UploadSession.decode(current.uploadUrl).takeIf { current.transferState == TransferState.UPLOADING.name }
            if (target == null) {
                current = when (val granted = grant(lane, current, ciphertextSize, transports)) {
                    is Granted.Stored -> granted.item
                    is Granted.Refused -> return granted.outcome
                }
                queryFirst = false
            }
            when (val sent = send(lane, current, file, ciphertextSize, queryFirst)) {
                is Sent.Done -> return sent.outcome
                is Sent.NewGrant -> {
                    current = sent.item
                    queryFirst = true
                }
            }
        }
        return UploadOutcome.Retry(RETRY_AFTER_MS)
    }

    /** The grants and the upload calls an item goes by: the main account's, or its whistle thread's. */
    private class UploadLane(val grants: BlobGrants, val uploads: BlobUploads, val mailbox: Boolean = false)

    private sealed interface Granted {
        class Stored(val item: AttachmentEntity) : Granted
        class Refused(val outcome: UploadOutcome) : Granted
    }

    private sealed interface Sent {
        class Done(val outcome: UploadOutcome) : Sent

        /** The host forgot the target: [item] is stored `ENCRYPTED` again, for a new grant. */
        class NewGrant(val item: AttachmentEntity) : Sent
    }

    /** Whether [item], of a whistle thread, is of a kind and a padded size the thread's organisation takes. */
    private suspend fun takenByWhistle(item: AttachmentEntity): Boolean {
        val conversationId = store.message(item.messageId)?.conversationId ?: return false
        val support = whistles.support(conversationId) as? PeerAttachmentSupport.Supported ?: return false
        val kind = AttachmentKind.entries.firstOrNull { it.name == item.kind } ?: return false
        return support.accepts(kind, item.paddedSize)
    }

    private suspend fun grant(lane: UploadLane, item: AttachmentEntity, ciphertextSize: Long, transports: List<BlobTransport>): Granted {
        val result = lane.grants.requestUpload(ciphertextSize, transports)
        val grant = when (result) {
            is BlobControlResult.Success -> result.value
            is BlobControlResult.Failed -> return Granted.Refused(outcomeOf(result.failure))
        }
        val granted = item.copy(
            blobId = grant.blobId,
            uploadUrl = UploadSession.encode(grant.target, lane.mailbox),
            transferState = TransferState.UPLOADING.name,
            transferredBytes = 0,
        )
        if (!store.update(granted, from = item.transferState)) return Granted.Refused(UploadOutcome.Gone)
        return Granted.Stored(granted)
    }

    /** Sends [item]'s object from where the host stands: the status query first when [queryFirst]. */
    private suspend fun send(lane: UploadLane, item: AttachmentEntity, file: File, ciphertextSize: Long, queryFirst: Boolean): Sent {
        val target = UploadSession.decode(item.uploadUrl) ?: return Sent.NewGrant(forgetTarget(item) ?: return Sent.Done(UploadOutcome.Gone))
        var current = item
        var offset = 0L
        if (queryFirst) {
            when (val status = lane.uploads.queryUpload(target, ciphertextSize)) {
                BlobPutResult.Complete -> return Sent.Done(uploaded(lane, current, ciphertextSize))
                is BlobPutResult.Incomplete -> offset = status.persistedBytes
                is BlobPutResult.Failed -> return failedSend(current, status.failure)
            }
        }
        while (offset < ciphertextSize) {
            // A logout or the lock deadline stops it between chunks; what is stored resumes it
            if (!session.checkSessionUsable()) throw CancellationException("Session not usable")
            val length = minOf(CHUNK_BYTES, ciphertextSize - offset)
            when (val put = lane.uploads.put(target, ciphertextSize, file, offset, length)) {
                BlobPutResult.Complete -> return Sent.Done(uploaded(lane, current, ciphertextSize))
                is BlobPutResult.Incomplete -> {
                    offset = put.persistedBytes
                    val next = current.copy(transferredBytes = offset)
                    if (!store.update(next, from = current.transferState)) return Sent.Done(UploadOutcome.Gone)
                    current = next
                }
                is BlobPutResult.Failed -> return failedSend(current, put.failure)
            }
        }
        // Every byte sent and still no completion: ask again where it stands, from the next attempt
        return Sent.Done(UploadOutcome.Retry(RETRY_AFTER_MS))
    }

    private suspend fun uploaded(lane: UploadLane, item: AttachmentEntity, ciphertextSize: Long): UploadOutcome {
        val done = item.copy(
            transferState = TransferState.UPLOADED.name,
            transferredBytes = ciphertextSize,
            uploadUrl = UploadSession.complete(lane.mailbox),
            uploadedAt = clock(),
        )
        return if (store.update(done, from = item.transferState)) UploadOutcome.Uploaded(done) else UploadOutcome.Gone
    }

    /** What a failed PUT or status query means for the item. */
    private suspend fun failedSend(item: AttachmentEntity, failure: BlobHttpFailure): Sent = when (failure) {
        is BlobHttpFailure.Status -> when (failure.code) {
            // The token or the session is gone: start again with a new grant
            HTTP_UNAUTHORIZED, HTTP_NOT_FOUND, HTTP_GONE -> forgetTarget(item)?.let { Sent.NewGrant(it) } ?: Sent.Done(UploadOutcome.Gone)
            // Too slow, or an offset the host disagrees with: ask where it stands, next attempt
            HTTP_TIMEOUT, HTTP_CONFLICT -> Sent.Done(UploadOutcome.Retry(RETRY_SOON_MS))
            HTTP_TOO_MANY_REQUESTS -> Sent.Done(UploadOutcome.Retry(retryAfterMs(failure.retryAfterSeconds)))
            in HTTP_SERVER_ERRORS -> Sent.Done(UploadOutcome.Retry(retryAfterMs(failure.retryAfterSeconds)))
            else -> {
                Logger.w(TAG, "Upload refused by the host: ${failure.code}")
                Sent.Done(UploadOutcome.Failed(SendFailure.UPLOAD_REFUSED))
            }
        }
        BlobHttpFailure.Network, BlobHttpFailure.Timeout, BlobHttpFailure.Tls, BlobHttpFailure.Malformed -> Sent.Done(UploadOutcome.Retry(RETRY_AFTER_MS))
        BlobHttpFailure.LocalIo -> Sent.Done(UploadOutcome.Failed(SendFailure.LOCAL_FILE))
        BlobHttpFailure.Refused, BlobHttpFailure.BadRequest, BlobHttpFailure.TooLarge -> {
            Logger.w(TAG, "Upload not sent: $failure")
            Sent.Done(UploadOutcome.Failed(SendFailure.UPLOAD_REFUSED))
        }
    }

    /** Drops the target the host no longer knows; the item goes back to `ENCRYPTED`. Null when its row is gone. */
    private suspend fun forgetTarget(item: AttachmentEntity): AttachmentEntity? {
        val forgotten = item.copy(transferState = TransferState.ENCRYPTED.name, blobId = null, uploadUrl = null, transferredBytes = 0)
        return forgotten.takeIf { store.update(it, from = item.transferState) }
    }

    /** What a refused grant request means for the item. */
    private fun outcomeOf(failure: BlobControlFailure): UploadOutcome = when (failure.retry) {
        BlobRetry.NEXT_CONNECTION -> UploadOutcome.WaitForConnection
        BlobRetry.LATER -> UploadOutcome.Retry(retryAfterMs((failure as? BlobControlFailure.Refused)?.retryAfterSeconds))
        BlobRetry.NEVER -> when (failure) {
            is BlobControlFailure.FeatureMissing -> UploadOutcome.Failed(SendFailure.ATTACHMENTS_UNAVAILABLE)
            is BlobControlFailure.Refused -> when (failure.code) {
                NackCode.RATE_LIMITED -> UploadOutcome.Failed(SendFailure.DAILY_LIMIT, failure.retryAfterSeconds)
                NackCode.TOO_LARGE -> UploadOutcome.Failed(SendFailure.TOO_LARGE)
                else -> UploadOutcome.Failed(SendFailure.REFUSED)
            }
            else -> UploadOutcome.Failed(SendFailure.REFUSED)
        }
    }

    private fun retryAfterMs(seconds: Long?): Long = seconds?.takeIf { it > 0 }?.let { it * 1_000 } ?: RETRY_AFTER_MS

    private companion object {
        const val TAG = "ItemUploader"

        /** Every transfer is `relay`. */
        val TRANSPORTS = listOf(BlobTransport.RELAY)

        /** 8 MiB, a multiple of 256 KiB. */
        const val CHUNK_BYTES = 8L * 1024 * 1024

        /** How many times one attempt starts again with a new grant before it backs off. */
        const val MAX_NEW_GRANTS = 2

        /** The wait before the next attempt when nothing names one. */
        const val RETRY_AFTER_MS = 2_000L

        /** The wait before asking a host that timed out or disagreed where it stands. */
        const val RETRY_SOON_MS = 500L

        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TIMEOUT = 408
        const val HTTP_CONFLICT = 409
        const val HTTP_GONE = 410
        const val HTTP_TOO_MANY_REQUESTS = 429
        val HTTP_SERVER_ERRORS = 500..599
    }
}
