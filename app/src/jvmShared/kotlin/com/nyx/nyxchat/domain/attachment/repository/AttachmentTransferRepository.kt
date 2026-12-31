package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.model.TransferState
import kotlinx.coroutines.flow.Flow

/**
 * The attachment transfers of this device (`docs/protocols/attachments.md`, "On the device"): preparing and uploading
 * the items of a message being sent, then sending its descriptor; and downloading the items of a
 * message received, automatically as the attachments protocol allows or when the user taps one.
 *
 * Every call returns once the work is handed over; the work itself runs in a transfer job or in
 * the automatic downloads of this process, and only while the session is usable.
 */
interface AttachmentTransferRepository {
    /**
     * Why each message of this process failed for good, by message id,
     * for the line its bubble shows beside Retry. A reason the attachments protocol gives no line for is left out; a
     * message's reason goes when it is sent again or cancelled. Kept in memory only, so a process
     * that restarts knows none.
     */
    val sendFailures: Flow<Map<String, AttachmentSendFailure>>

    /**
     * Starts sending [messageId], a message [OutgoingAttachmentRepository.createMessage] stored:
     * its items are prepared, uploaded, and its descriptor sent once every item is uploaded.
     * Called while the app is visible, when the user sends.
     *
     * A `SCHEDULED` message is only prepared: its items are encrypted and kept, and nothing is
     * uploaded or sent until the send at its time has moved the message to `SENDING`.
     */
    suspend fun enqueueSend(messageId: String)

    /**
     * Keeps [messageId] out of the transfer jobs until [enqueueSend] or [releaseSend], or until this process ends. An
     * [enqueueSend] that ends a hold is a chat's turn of an act on several: at Maximum a mailbox chat uploads after the turns
     * before it have ended.
     */
    fun holdSend(messageId: String) = Unit

    /** Ends [holdSend] for a message whose turn will not come now: the next job takes it. */
    fun releaseSend(messageId: String) = Unit

    /**
     * Cancels sending [messageId] before its descriptor left the device: deletes the blobs it
     * uploaded, then its rows and its files. A scheduled message has uploaded
     * nothing, so only its preparation stops, and its rows and files go.
     *
     * @return false when there is nothing to cancel: the message is gone, or already sent
     */
    suspend fun cancel(messageId: String): Boolean

    /**
     * What an outbox replay of [messageId], a `FAILED` message, needs:
     * nothing beyond the send path for a text or for a message whose items are all uploaded within
     * their window, a transfer job for one with an item still to prepare or upload. A message past
     * its window is [OutboxReplay.EXPIRED], and its items become
     * [TransferState.EXPIRED_BEFORE_SENDING] here.
     */
    suspend fun replayOf(messageId: String): OutboxReplay

    /**
     * After a PIN, once the session is usable: empties the export directory of the copies another
     * app was handed, deletes the attachment files no row references and empties `tmp/`, marks
     * the `FAILED` messages whose blobs outlived their replay window as expired before sending,
     * and schedules the transfers left unfinished: a job the system started in a process with no
     * session ended without doing anything. With no usable session it touches nothing.
     */
    suspend fun rescheduleAfterPin()

    /**
     * Stops every transfer at a logout, as the app lock does: the passes in flight (a chunk
     * in flight is aborted), the jobs and the preparation, and empties `tmp/` and the export
     * directory. Nothing runs on once the session is gone; what is stored is left as it is.
     */
    suspend fun stopAtLogout()

    /**
     * A received descriptor was stored with [messageId]: its items are queued for the automatic
     * downloads, which start each one that the policy allows once the app is in the
     * foreground with a usable session and a network. Only enqueues: it reads nothing, writes
     * nothing and touches no network, so the inbound handler that calls it returns at once.
     */
    fun onDescriptorStored(messageId: String)

    /**
     * Downloads the received item [attachmentId], which the user tapped: it becomes `DOWNLOADING`
     * and goes to the download job ("Downloading attachment"), which goes on when the user leaves
     * the app, until the lock. Called while the app is visible.
     *
     * @return false, with nothing changed, when the item is not one that can be downloaded: not a
     *   received item, or already `AVAILABLE`, `EXPIRED`, `CORRUPT` or `REFUSED`
     */
    suspend fun download(attachmentId: String): Boolean

    /**
     * Stops downloading the received item [attachmentId], from the control on its progress ring:
     * the download running on it ends, what landed is kept for a later tap, and the item is
     * `REMOTE` again. The automatic downloads leave it alone from then on: only a tap
     * starts it again.
     *
     * @return false, with nothing changed, when the item is not downloading
     */
    suspend fun stopDownload(attachmentId: String): Boolean
}
