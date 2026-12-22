package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentImageRef
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.chat.components.AttachmentBubbleDefaults
import java.util.Locale

/**
 * The media of one attachment message, as its bubble draws it (`docs/protocols/attachments.md`, "On the device"): one
 * [AttachmentUi] per item, in item order. A row holds this instead of the domain list, so the
 * `@Immutable` stays one the Compose compiler can verify.
 *
 * @property failure why the message failed to send, when the transfer layer knows gives it
 *   a line (`AttachmentSendFailure`); null for a message that is not failed, or failed for a
 *   reason the row's own "Not sent" covers.
 */
@Immutable
data class MediaSummary(
    val items: List<AttachmentUi>,
    val failure: AttachmentSendFailure? = null,
) {
    /**
     * Whether the message's send can still be cancelled: it is ours, and still `SENDING` or
     * `FAILED`, so its descriptor has not left. False for a message sent, however
     * its items stand, since nothing can take a descriptor back.
     */
    val canCancel: Boolean
        get() = items.any { AttachmentAction.CANCEL in it.actions }
}

/**
 * One attachment item as a bubble draws it, mapped from the domain [Attachment] by
 * [toAttachmentUi]. Everything the tile needs is decided here, once per list rebuild, so the
 * composable only draws: which kind of tile, what it says, and which actions it offers.
 *
 * @property kind the kind the item is shown as: a [AttachmentKind.FILE] card when its bytes do not
 *   fit the kind it claims ([typeMismatch]), its own kind otherwise.
 * @property claimedKind the kind the descriptor claims.
 * @property mediaType the media type the descriptor claims.
 * @property sniffedType what the bytes were recognised as, once they were; null before.
 * @property shownMediaType the type a file card prints: what the bytes were recognised as when the
 *   data layer found that they are not what [mediaType] claims, the claim otherwise.
 * @property typeMismatch the sniffed bytes do not fit the claimed kind and type, so the
 *   item shows as a file with "Content doesn't match its type".
 * @property aspectRatio width over height, for images and video, held to the bubble's range; for
 *   an organisation's image in a whistle thread, the one fixed shape every such tile has.
 * @property durationMs voice and video length.
 * @property size the plaintext length in bytes.
 * @property name the sanitised file name, files only.
 * @property waveform a voice note's levels, 0 to 255, fitted to [WAVEFORM_BARS] bars for the tile;
 *   null for the other kinds, and for a voice note that came with none.
 * @property state where the item is in its pipeline.
 * @property progress 0 to 1 while it uploads or downloads; null otherwise.
 * @property isOwn whether this device sent the message.
 * @property previewRef the thumbnail to ask Coil for, images and video; shown blurred until the
 *   content is decoded, and never once it is.
 * @property contentRef the decoded image to ask Coil for, once the item is readable on this device.
 * @property animated whether [contentRef] is an animated image, which the tile plays in place and
 *   the viewer plays full screen; false for a still.
 * @property actions what the user may do with the item in this state.
 * @property status the line the tile says about this state, or null when the state speaks for itself.
 */
@Immutable
data class AttachmentUi(
    val id: String,
    val messageId: String,
    val kind: AttachmentKind,
    val claimedKind: AttachmentKind,
    val mediaType: String,
    val sniffedType: String?,
    val shownMediaType: String,
    val typeMismatch: Boolean,
    val aspectRatio: Float?,
    val durationMs: Long?,
    val size: Long,
    val name: String?,
    val waveform: List<Int>?,
    val state: TransferState,
    val progress: Float?,
    val isOwn: Boolean,
    val previewRef: AttachmentImageRef?,
    val contentRef: AttachmentImageRef?,
    val actions: Set<AttachmentAction>,
    val status: AttachmentStatus?,
    val animated: Boolean = false,
)

/** What a tap or a long press on an attachment tile, or on the affordance under its bubble, does. */
enum class AttachmentAction {
    /** Fetch a received item the automatic downloads left alone. */
    DOWNLOAD,

    /** Stop a received item's download where it is, keeping what landed for a later tap. */
    CANCEL_DOWNLOAD,

    /** Stop sending the message and delete it, blobs first. */
    CANCEL,

    /** Send the failed message again. */
    RETRY,

    /** Open the viewer on an image or a video. */
    OPEN,

    /** Play or pause a voice note in place. */
    PLAY,

    /**
     * Raise the export menu of an item that is on this device, received or sent: "Open with",
     * "Share" and "Save to device", as far as the item offers them.
     */
    EXPORT,
}

/** The line a tile says about its state; the composable resolves each to its string resource. */
enum class AttachmentStatus {
    PREPARING,
    WAITING_TO_SEND,
    SENDING,
    DOWNLOADING,
    EXPIRED,

    /** The item's file is gone from this phone, taken off by Storage or expired on the mediator: "No longer available". */
    UNAVAILABLE,
    EXPIRED_BEFORE_SENDING,
    CORRUPT,
    UNOPENABLE,
    TYPE_MISMATCH,

    /** A whistle source's item the organisation refused: "The organisation doesn't accept this file". */
    NOT_ACCEPTED_BY_ORGANISATION,

    /** A whistle source's item whose download failed at the gateway: "Couldn't be opened by the organisation". */
    UNOPENABLE_BY_ORGANISATION,
}

/**
 * Maps a message's item to what its bubble draws.
 *
 * @param messageId the message the item belongs to, for the message-level actions.
 * @param isOwn whether this device sent the message: the sender's states and the receiver's never
 *   mix on one item, but the actions differ by side.
 * @param messageStatus the message's own status: a send is cancellable only while the message is
 *   `SENDING` or `FAILED`, whatever its items say, since a descriptor that left cannot be taken
 *   back.
 * @param canExport whether the conversation lets items out of the app at all: a direct or group
 *   conversation that has loaded, never a whistle thread. False offers no export.
 * @param isWhistle whether the message is in a whistle thread: an image the organisation sent
 *   there takes the one fixed tile shape whatever its size, and the source's own items say
 *   what the gateway reported about them.
 */
internal fun Attachment.toAttachmentUi(
    messageId: String,
    isOwn: Boolean,
    messageStatus: MessageStatus,
    canExport: Boolean = false,
    isWhistle: Boolean = false,
): AttachmentUi {
    val mismatch = sniffedType != null && !fitsKind(kind, mediaType, sniffedType)
    val shownKind = if (mismatch) AttachmentKind.FILE else kind
    val hasPicture = shownKind == AttachmentKind.IMAGE || shownKind == AttachmentKind.VIDEO
    val organisationImage = isWhistle && !isOwn && shownKind == AttachmentKind.IMAGE
    val readable = !mismatch && isReadable(transferState, isOwn)
    val cancellable = isOwn && (messageStatus == MessageStatus.SENDING || messageStatus == MessageStatus.FAILED)
    return AttachmentUi(
        id = id,
        messageId = messageId,
        kind = shownKind,
        claimedKind = kind,
        mediaType = mediaType,
        sniffedType = sniffedType,
        shownMediaType = if (matchesClaim == false && sniffedType != null) sniffedType else mediaType,
        typeMismatch = mismatch,
        aspectRatio = when {
            organisationImage -> AttachmentBubbleDefaults.ORGANISATION_IMAGE_ASPECT_RATIO
            hasPicture -> aspectRatio(width, height)
            else -> null
        },
        durationMs = durationMs,
        size = size,
        name = filename,
        waveform = waveform?.takeIf { shownKind == AttachmentKind.VOICE && it.isNotEmpty() }?.let { fitWaveform(it, WAVEFORM_BARS) },
        state = transferState,
        progress = progress(transferState, transferredBytes, size),
        isOwn = isOwn,
        // The thumbnail is stored when preparation ends; a request made before then fails and is not made again
        previewRef = if (hasPicture && transferState != TransferState.PREPARING) AttachmentImageRef.preview(id) else null,
        // An image decodes from the whole object only; a video is the one kind that opens while it grows
        contentRef = if (shownKind == AttachmentKind.IMAGE && readable && transferState != TransferState.DOWNLOADING) AttachmentImageRef.item(id) else null,
        actions = actions(shownKind, transferState, isOwn, cancellable, readable) + exportActions(transferState, isOwn, canExport),
        status = when {
            mismatch -> AttachmentStatus.TYPE_MISMATCH
            else -> organisationStatus(peerFetchState, isWhistle && isOwn) ?: status(transferState)
        },
        animated = shownKind == AttachmentKind.IMAGE && AnimatedImageTypes.isAnimated(mediaType),
    )
}

/**
 * Whether bytes sniffed as [sniffedType] may be shown as [kind] while claiming [mediaType]: an
 * image only as the JPEG or PNG it claims, a video only as MP4, a voice note only as MP4 or M4A. A
 * file is a file whatever it holds. An animated type ([AnimatedImageTypes]) fits its own GIF, WebP or PNG. The same rule the data layer's sniffer applies before anything
 * decodes (`MediaSniffer.fitsKind`), repeated here on the media types the row carries, so the
 * bubble shows the item as the data layer would open it.
 */
internal fun fitsKind(kind: AttachmentKind, mediaType: String, sniffedType: String): Boolean = when (kind) {
    AttachmentKind.IMAGE -> ((sniffedType == JPEG || sniffedType == PNG) && mediaType == sniffedType) || AnimatedImageTypes.sniffedTypeOf(mediaType) == sniffedType
    AttachmentKind.VIDEO -> sniffedType == MP4 && mediaType == MP4
    AttachmentKind.VOICE -> (sniffedType == MP4 || sniffedType == M4A) && mediaType == M4A
    AttachmentKind.FILE -> true
}

/**
 * Whether the item's object can be opened on this device: a received item once verified, a video
 * while it still downloads, and a sent item from its encryption on.
 * An item of ours that is `AVAILABLE` is one the note to self kept: it is here and
 * verified, as a received one is. A failed send is left out: a preparation that failed wrote no
 * file, and the row does not say which failure it was.
 */
private fun isReadable(state: TransferState, isOwn: Boolean): Boolean = when (state) {
    TransferState.AVAILABLE -> true
    TransferState.DOWNLOADING -> !isOwn
    TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED -> isOwn
    else -> false
}

/**
 * The actions [state] allows on each side: the sender's Cancel while the message can still be
 * cancelled ([cancellable]) and Retry on a failure; the receiver's Download on an item that is not
 * here and the stop on one that is coming; and, when the object is [readable], what opens or plays.
 */
private fun actions(kind: AttachmentKind, state: TransferState, isOwn: Boolean, cancellable: Boolean, readable: Boolean): Set<AttachmentAction> {
    val actions = mutableSetOf<AttachmentAction>()
    if (isOwn) {
        when (state) {
            TransferState.PREPARING, TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED -> if (cancellable) actions += AttachmentAction.CANCEL
            TransferState.FAILED, TransferState.EXPIRED_BEFORE_SENDING -> {
                actions += AttachmentAction.RETRY
                if (cancellable) actions += AttachmentAction.CANCEL
            }
            else -> Unit
        }
    } else {
        when (state) {
            TransferState.REMOTE -> actions += AttachmentAction.DOWNLOAD
            TransferState.DOWNLOADING -> actions += AttachmentAction.CANCEL_DOWNLOAD
            else -> Unit
        }
    }
    if (readable) {
        when (kind) {
            AttachmentKind.IMAGE -> if (state != TransferState.DOWNLOADING) actions += AttachmentAction.OPEN
            AttachmentKind.VIDEO -> if (canPlayVideo && (canPlayVideoWhileDownloading || state != TransferState.DOWNLOADING)) actions += AttachmentAction.OPEN
            // A voice note is downloaded whole first: nothing plays while it downloads.
            AttachmentKind.VOICE -> if (state != TransferState.DOWNLOADING) actions += AttachmentAction.PLAY
            // Nothing renders documents in the app: a file card's tap raises its export menu.
            AttachmentKind.FILE -> Unit
        }
    }
    return actions
}

/**
 * [AttachmentAction.EXPORT] for an item whose file holds its whole object, in a conversation that
 * lets items out ([canExport]): a received item once verified, and an item of ours from its
 * encryption on, so a file we sent can be downloaded again; nothing for one not here, one that
 * failed, or a whistle. A view-once message has no item here at all: the caller passes
 * `canExport = false` for it. What the menu then offers is the export use case's to say, from the
 * item's bytes.
 */
private fun exportActions(state: TransferState, isOwn: Boolean, canExport: Boolean): Set<AttachmentAction> = if (canExport && (state == TransferState.AVAILABLE || (isOwn && state in SENT_WHOLE_STATES))) {
    setOf(AttachmentAction.EXPORT)
} else {
    emptySet()
}

/** The states of an item we sent whose file holds the whole object under its key and is not a failed send. */
private val SENT_WHOLE_STATES = setOf(TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED)

/**
 * The attachments protocol line for [state], or null where the tile shows the state another way: a progress ring
 * while bytes move, the Download control for a remote item, nothing for one that is here. A failed
 * send says nothing on the item: its row reads "Not sent", and the reason the transfer layer knows
 * goes under the bubble ([MediaSummary.failure]).
 */
private fun status(state: TransferState): AttachmentStatus? = when (state) {
    TransferState.PREPARING -> AttachmentStatus.PREPARING
    TransferState.ENCRYPTED -> AttachmentStatus.WAITING_TO_SEND
    TransferState.UPLOADING -> AttachmentStatus.SENDING
    TransferState.DOWNLOADING -> AttachmentStatus.DOWNLOADING
    TransferState.EXPIRED -> AttachmentStatus.UNAVAILABLE
    TransferState.EXPIRED_BEFORE_SENDING -> AttachmentStatus.EXPIRED_BEFORE_SENDING
    TransferState.CORRUPT -> AttachmentStatus.CORRUPT
    TransferState.REFUSED -> AttachmentStatus.UNOPENABLE
    TransferState.UPLOADED, TransferState.FAILED, TransferState.REMOTE, TransferState.AVAILABLE -> null
}

/**
 * What the gateway reported about a whistle source's own item, on
 * [ownWhistleItem] only, and only when something went wrong: "The organisation doesn't accept this
 * file", "Expired" and "Couldn't be opened by the organisation". A fetched item says nothing, like
 * a delivered message (no receipts in the conversation); null before any report too, and on every
 * other item.
 */
private fun organisationStatus(state: PeerFetchState?, ownWhistleItem: Boolean): AttachmentStatus? = if (!ownWhistleItem) {
    null
} else {
    when (state) {
        PeerFetchState.REFUSED -> AttachmentStatus.NOT_ACCEPTED_BY_ORGANISATION
        PeerFetchState.EXPIRED -> AttachmentStatus.EXPIRED
        PeerFetchState.CORRUPT -> AttachmentStatus.UNOPENABLE_BY_ORGANISATION
        PeerFetchState.FETCHED, PeerFetchState.NONE, null -> null
    }
}

/** 0 to 1 of the bytes moved, while they move; the ciphertext runs a little past the size, so it is held to 1. */
private fun progress(state: TransferState, transferredBytes: Long, size: Long): Float? {
    if (state != TransferState.UPLOADING && state != TransferState.DOWNLOADING) return null
    if (size <= 0L) return 0f
    return (transferredBytes.toDouble() / size).toFloat().coerceIn(0f, 1f)
}

/**
 * Width over height from the descriptor's hints, held to the range a bubble can frame: a panorama
 * is framed at [MAX_ASPECT_RATIO] and a tall screenshot at [MIN_ASPECT_RATIO], and the picture
 * is drawn whole inside that frame, letterboxed. Null without both sides, which falls back to
 * the tile's default shape.
 */
private fun aspectRatio(width: Int?, height: Int?): Float? {
    if (width == null || height == null || width <= 0 || height <= 0) return null
    return (width.toFloat() / height).coerceIn(MIN_ASPECT_RATIO, MAX_ASPECT_RATIO)
}

/**
 * [levels] fitted to exactly [bars] bars: bar `i` is the loudest of the levels from
 * `i · n / bars` up to `(i + 1) · n / bars`, so a short peak is never lost when there are more
 * levels than bars, and a level is repeated when there are fewer, so a short note still fills the
 * track. Empty for no levels.
 */
internal fun fitWaveform(levels: List<Int>, bars: Int): List<Int> {
    if (levels.isEmpty() || bars <= 0) return emptyList()
    val count = levels.size
    return List(bars) { bar ->
        val from = bar * count / bars
        val to = maxOf(from + 1, (bar + 1) * count / bars)
        var loudest = 0
        for (index in from until to) loudest = maxOf(loudest, levels[index].coerceIn(0, MAX_LEVEL))
        loudest
    }
}

/** `m:ss`, or `h:mm:ss` from an hour, for a voice note's or a video's time. */
internal fun formatPlaybackTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) + MS_ROUNDING) / MS_PER_SECOND
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = totalSeconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

/** The widest frame a tile gives a picture; a wider picture is letterboxed in it. */
internal const val MAX_ASPECT_RATIO = 2f

/** The tallest frame a tile gives a picture; a taller picture is letterboxed in it. */
internal const val MIN_ASPECT_RATIO = 0.5f

/** How many bars a voice tile draws: at 3 dp a bar on a 200 dp track, a 5 dp pitch. */
internal const val WAVEFORM_BARS = 40

/** The loudest level a waveform byte holds. */
internal const val MAX_LEVEL = 255

private const val JPEG = "image/jpeg"
private const val PNG = "image/png"
private const val MP4 = "video/mp4"
private const val M4A = "audio/mp4"

private const val MS_PER_SECOND = 1_000L
private const val MS_ROUNDING = 500L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
