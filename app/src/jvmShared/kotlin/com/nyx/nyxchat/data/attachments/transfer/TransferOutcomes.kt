package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.TransferState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** A step of the transfer pipeline, and of the notification that goes with it. */
enum class TransferPhase {
    /** Reading the source and encrypting it into its file: "Preparing attachment". */
    PREPARE,

    /** Asking for grants, uploading, and sending the descriptor: "Sending attachment". */
    UPLOAD,

    /** Downloading the received items the user tapped: "Downloading attachment". */
    DOWNLOAD,
}

/** Why an item, and with it its message, failed for good (`docs/protocols/attachments.md`, "On the device"). */
enum class SendFailure {
    /** The source's grant is gone, or so is the source: "Source no longer available". */
    SOURCE_GONE,

    /** Over 100 MiB padded (`too_large`, or the app's own check first): "This file is too large (max 100 MB)". */
    TOO_LARGE,

    /** Reading or encrypting the source failed in a way another try cannot fix: "Couldn't prepare this item". */
    PREPARE_FAILED,

    /** A video over 15 minutes, refused before it is transcoded: "This video is too long (max 15 min)". */
    TOO_LONG,

    /** `blob/1` was missing on two connections in a row: "Attachments aren't available on this server yet." */
    ATTACHMENTS_UNAVAILABLE,

    /** `rate_limited` above 60 s, a daily limit: "Daily attachment limit reached", with Retry. */
    DAILY_LIMIT,

    /** The mediator refused the request (`invalid`, `forbidden`), or the request broke the attachments protocol. */
    REFUSED,

    /** The storage host refused the upload for good. */
    UPLOAD_REFUSED,

    /** The item's own ciphertext file is missing or damaged. */
    LOCAL_FILE,

    /**
     * A whistle thread's organisation does not take the item: its kind is not in the thread's
     * `receive`, or its padded size is over the thread's `max_bytes`, or the thread says
     * nothing of attachments any more.
     */
    NOT_ACCEPTED,

    /**
     * Transient failures, or failures nobody expected, ended [TransferRunner.MAX_STALLED_PASSES]
     * passes in a row with nothing of the message stored further along.
     */
    RETRIES_SPENT,
}

/** What preparing one item came to. */
sealed interface PrepareOutcome {
    /** Encrypted into its file: [item] is the row as now stored, `ENCRYPTED`. */
    data class Prepared(val item: AttachmentEntity) : PrepareOutcome

    /** For good, for [reason]; nothing of it is left on disk. */
    data class Failed(val reason: SendFailure) : PrepareOutcome

    /** For now, such as a provider that failed to read: try again after [afterMs]. */
    data class Retry(val afterMs: Long) : PrepareOutcome
}

/** What uploading one item came to. */
sealed interface UploadOutcome {
    /** The object is complete: [item] is the row as now stored, `UPLOADED`. */
    data class Uploaded(val item: AttachmentEntity) : UploadOutcome

    /**
     * For good, for [reason]. [retryAfterSeconds] is the `retry_after_s` of a `rate_limited` above
     * 60 s, kept for the Retry hint.
     */
    data class Failed(val reason: SendFailure, val retryAfterSeconds: Long? = null) : UploadOutcome

    /** The step needs a connection newer than this one, or any connection at all; the job never dials. */
    data object WaitForConnection : UploadOutcome

    /** For now: try again after [afterMs], resuming from what is stored. */
    data class Retry(val afterMs: Long) : UploadOutcome

    /**
     * The item's row is gone, or no longer this upload's: its message was cancelled, deleted, or
     * failed meanwhile.
     */
    data object Gone : UploadOutcome
}

/** What downloading one received item came to (`docs/protocols/attachments.md`, "On the device"). */
sealed interface DownloadOutcome {
    /**
     * The item ended in [state] for good: `AVAILABLE` once verified, `EXPIRED` when the mediator no
     * longer has the blob, `CORRUPT` when a check of the attachments protocol failed (its file is deleted), or the
     * state of the same blob held on this device.
     */
    data class Settled(val state: TransferState) : DownloadOutcome

    /** Refused for good by the mediator or the host: the item is `REMOTE` again, for a tap to try once more. */
    data object Stopped : DownloadOutcome

    /** The grant needs a connection newer than this one, or any connection at all; nothing dials. */
    data object WaitForConnection : DownloadOutcome

    /** For now: try again after [afterMs], resuming from what is stored. */
    data class Retry(val afterMs: Long) : DownloadOutcome

    /** The row is gone, or no longer `DOWNLOADING`: its message was deleted, or another download settled it. */
    data object Gone : DownloadOutcome
}

/**
 * The received items the user tapped to download in this process (`docs/protocols/attachments.md`, "On the device",
 * "Transfers the user started"): the download job's queue is the `DOWNLOADING` rows among them,
 * and the automatic downloads leave them to it. The `attachments` table has no column for it, so it
 * lives as long as the process does; after a process death the automatic downloads resume such an
 * item in the foreground.
 */
@Singleton
class TappedDownloads @Inject constructor() {
    private val items = ConcurrentHashMap.newKeySet<String>()

    fun add(itemId: String) {
        items += itemId
    }

    fun remove(itemId: String) {
        items -= itemId
    }

    operator fun contains(itemId: String): Boolean = itemId in items
}

/** What one pass of [TransferRunner] came to. */
sealed interface TransferPassResult {
    /** The session is not usable: nothing was read, nothing was touched. */
    data object NoSession : TransferPassResult

    /** Nothing is left for the phases this pass ran. */
    data object Done : TransferPassResult

    /** A grant or a descriptor needs a socket that is not there; the next connection or foregrounding resumes it. */
    data object WaitForConnection : TransferPassResult

    /** A transient failure outlasted the retries of this pass; the job tries again after [afterMs]. */
    data class Retry(val afterMs: Long) : TransferPassResult

    /** The app lock, or a cancel, stopped the pass; what is stored resumes it. */
    data object Stopped : TransferPassResult
}

/** A message that failed for good, and why: its [reason], and a daily limit's wait. */
data class TransferFailure(val reason: SendFailure, val retryAfterSeconds: Long?)

/**
 * The reason each message of this process failed for good, so its Retry hint can say why
 *, and how many passes in a row
 * ended on each message still sending with nothing of it stored further along. The `attachments`
 * table has no column for either, so they live as long as the process does. The reasons are
 * observable ([recorded]), so a chat on screen shows a failure's line as it is recorded.
 */
@Singleton
class TransferFailures @Inject constructor() {
    private val failures = MutableStateFlow<Map<String, TransferFailure>>(emptyMap())
    private val stalled = ConcurrentHashMap<String, Int>()

    /** Every message that failed for good in this process, by message id, as it stands now. */
    val recorded: StateFlow<Map<String, TransferFailure>> = failures.asStateFlow()

    fun record(messageId: String, failure: TransferFailure) {
        failures.update { it + (messageId to failure) }
        stalled.remove(messageId)
    }

    fun of(messageId: String): TransferFailure? = failures.value[messageId]

    /** Another pass ended on [messageId] with nothing stored further along; how many in a row now. */
    fun stalled(messageId: String): Int = stalled.merge(messageId, 1, Int::plus) ?: 1

    /** A pass stored [messageId] further along: its run of stalled passes starts again. */
    fun progressed(messageId: String) {
        stalled.remove(messageId)
    }

    fun clear(messageId: String) {
        failures.update { it - messageId }
        stalled.remove(messageId)
    }
}
