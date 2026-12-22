package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.crypto.FilenameSanitizer
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** How long a caption may be, by conversation kind (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`", `text`). */
enum class CaptionLimit(val maxLength: Int) {
    /** Direct and group conversations: `AppConstants.Validation.MAX_MESSAGE_LENGTH`. */
    CHAT(AppConstants.Validation.MAX_MESSAGE_LENGTH),

    /** Whistle threads (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). */
    WHISTLE(MessageText.MAX_WHISTLE_TEXT_LENGTH),
}

/** The rule of the attachments protocol a descriptor broke. It names a member, never its value. */
enum class DescriptorRejection {
    BODY_TOO_LARGE,
    VERSION,
    TEXT,

    /** `items` is missing, not an array, or holds no item or more than ten. */
    ITEMS,

    /** An entry of `items` is not an object. */
    ITEM,
    KIND,
    MEDIA_TYPE,
    BLOB,
    ALG,
    KEY,
    DIGEST,
    SIZE,
    PADDED_SIZE,
    DIMENSIONS,
    DURATION,
    THUMBNAIL,
    WAVEFORM,
    FILENAME,

    /** `view_once` is not a boolean, or is true for a shape a view-once message may not have. */
    VIEW_ONCE,
}

sealed interface DescriptorParseResult {
    data class Valid(val descriptor: AttachmentDescriptor) : DescriptorParseResult

    /**
     * The message is dropped whole: ACKed, no row, no receipt.
     * [itemIndex] names the item that failed, for an item rule.
     */
    data class Invalid(val reason: DescriptorRejection, val itemIndex: Int? = null) : DescriptorParseResult
}

sealed interface DescriptorBuildResult {
    data class Built(val body: JSONObject) : DescriptorBuildResult

    /** Over 24 576 bytes even with every thumbnail dropped, which only a long caption can cause. */
    data object TooLarge : DescriptorBuildResult
}

/**
 * Builds, parses and validates the body of `navia-media/1.0/attachment` (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`").
 *
 * [parse] is the receiver's steps 2 and 3: the body, by the size it had on the wire, then every
 * item, against the member table, where one failing item drops the whole message. [isRefused] is
 * step 4. [build] is the sender's side: it holds outgoing items to the same table, so this app
 * never sends what a receiver would drop, and keeps the body to the sender limit ([CompactJsonSize]).
 *
 * Readings this code takes where the attachments protocol leaves room, each written down so the design can settle it:
 * - A member that is JSON `null` is read as absent. An optional member is then simply missing; a
 *   required one fails as missing. serde writes `None` as `null` unless told otherwise, so a Rust
 *   sender that forgets `skip_serializing_if` still interoperates.
 * - Members that mean nothing for an item's kind (a `thumb` on a voice note, a `filename` on an
 *   image, `width` on a file) are ignored without being checked, like unknown members, and are
 *   never stored.
 * - Integers must be JSON integers: `1.0`, `1e3`, strings and booleans fail, and so does an
 *   integer beyond a Kotlin `Long`.
 * - The 127-character limit of a `file` media type covers the whole `type/subtype` string, and its
 *   characters are RFC 6838's restricted-name characters in lowercase.
 * - `blob`, `key`, `digest`, `thumb` and `waveform` must be canonical base64url ([Base64Url]).
 * - A thumbnail's "baseline JPEG ... at most 128 px" is checked by reading its frame header in
 *   Kotlin ([MediaSniffer.jpegFrame]); no pixel is decoded here.
 * - On receipt the caption counts Unicode scalar values, as the gateway does; [build] counts
 *   UTF-16 units, which is stricter, as the composers do (`MessageText`).
 * - An empty caption is read as no caption.
 * - `view_once` is a boolean; `false` is a normal message. `true` needs exactly one image or video
 *   item and no caption, and is dropped whole in a whistle thread or for any other shape. A
 *   thumbnail on a view-once item is discarded unread, so no preview of it is ever stored.
 * - `timer` is read as a chat message's is ([ChatTimerCodec.ofMessage]): it never fails the
 *   descriptor, and is ignored in a whistle thread.
 */
@Singleton
class AttachmentDescriptorCodec @Inject constructor() {

    /**
     * the attachments protocol receiver steps 2 and 3. Never throws; anything unexpected is [DescriptorParseResult.Invalid].
     *
     * [bodyBytes] is the size step 2 holds to 65 536: the UTF-8 length of the body text the Navia
     * FFI hands over (`DIDCommMessage.body`), which is serde_json's compact form with every number
     * as the sender wrote it. It has to be taken from that text before anything parses it. `org.json`
     * reads an integer beyond `Long`, and every number with a fraction or an exponent, as a `Double`
     * and writes it back in its own form: an unknown member `0.000…1` of 70 000 digits comes back
     * as `0.0`. No length measured from [body], or from text rendered from it, can stand in.
     * A count below zero, which no measurement gives, is [DescriptorRejection.BODY_TOO_LARGE] too.
     */
    fun parse(body: JSONObject, bodyBytes: Int, captionLimit: CaptionLimit): DescriptorParseResult {
        if (bodyBytes !in 0..RECEIVER_MAX_BODY_BYTES) return invalid(DescriptorRejection.BODY_TOO_LARGE)
        if (body.integer(FIELD_V) != VERSION) return invalid(DescriptorRejection.VERSION)

        val items = body.optional(FIELD_ITEMS) as? JSONArray ?: return invalid(DescriptorRejection.ITEMS)
        if (items.length() !in 1..MAX_ITEMS) return invalid(DescriptorRejection.ITEMS)

        val text = when (val caption = body.optional(FIELD_TEXT)) {
            null -> null
            is String -> caption
            else -> return invalid(DescriptorRejection.TEXT)
        }
        if (text != null && (text.indexOf(NUL) >= 0 || text.codePointCount(0, text.length) > captionLimit.maxLength)) {
            return invalid(DescriptorRejection.TEXT)
        }

        // A whistle thread's timer is device-local and its messages are never view-once
        val whistle = captionLimit == CaptionLimit.WHISTLE
        val viewOnce = when (val flag = body.optional(FIELD_VIEW_ONCE)) {
            null -> false
            is Boolean -> flag
            else -> return invalid(DescriptorRejection.VIEW_ONCE)
        }
        // Storing a view-once message as a normal photo would break what its sender asked for, so
        // any other shape is dropped whole rather than read as something else
        if (viewOnce && (whistle || items.length() != 1 || !text.isNullOrEmpty())) return invalid(DescriptorRejection.VIEW_ONCE)

        val parsed = ArrayList<AttachmentDescriptorItem>(items.length())
        for (index in 0 until items.length()) {
            val item = items.opt(index) as? JSONObject ?: return DescriptorParseResult.Invalid(DescriptorRejection.ITEM, index)
            try {
                parsed += parseItem(item, keepThumbnail = !viewOnce)
            } catch (e: Rejected) {
                return DescriptorParseResult.Invalid(e.reason, index)
            }
        }
        if (viewOnce && parsed.single().kind != AttachmentKind.IMAGE && parsed.single().kind != AttachmentKind.VIDEO) return invalid(DescriptorRejection.VIEW_ONCE)

        val timer = if (whistle) null else ChatTimerCodec.ofMessage(body.optional(ChatTimerCodec.FIELD_TIMER))
        return DescriptorParseResult.Valid(AttachmentDescriptor(text?.takeIf { it.isNotEmpty() }, parsed, timer, viewOnce))
    }

    /**
     * the attachments protocol receiver step 4: whether [item] is stored as `REFUSED` rather than downloaded. That is
     * any kind outside this receiver's own [receivable] list, and, for an organisation's item to a
     * source, anything but an image of exactly the 2 097 152-byte size class.
     */
    fun isRefused(item: AttachmentDescriptorItem, receivable: Set<AttachmentKind>, fromOrganisationToSource: Boolean): Boolean = item.kind !in receivable ||
        (fromOrganisationToSource && (item.kind != AttachmentKind.IMAGE || item.paddedSize != ORGANISATION_IMAGE_PADDED_SIZE))

    /**
     * The body for [items] and the caption [text], within the sender limit of 24 576 bytes.
     *
     * U+0000 is removed from the caption first, the way every outgoing text loses it, and each
     * `filename` is sanitised. When the body is over the limit, thumbnails are dropped
     * last item first until it fits; [includeThumbnails] false leaves them all out, which
     * senders do in groups of more than 32 members.
     *
     * [timer] is the chat's disappearing-messages setting, written as a message's is (`timer`);
     * [viewOnce] marks the one image or video as view-once (`view_once`), which has no caption and
     * no thumbnail: a caption or a preview of it would outlive the one look.
     *
     * @throws IllegalArgumentException if there are not 1 to 10 items, the caption is longer than
     * [captionLimit] in UTF-16 units, an item breaks the member table, or a view-once descriptor
     * has a caption, more than one item, or an item that is neither an image nor a video. Each of
     * those is a bug in the caller, because the composer and the preparation step enforce them
     * first.
     */
    fun build(
        text: String?,
        items: List<AttachmentDescriptorItem>,
        captionLimit: CaptionLimit,
        includeThumbnails: Boolean = true,
        timer: ChatTimer? = null,
        viewOnce: Boolean = false,
    ): DescriptorBuildResult {
        require(items.size in 1..MAX_ITEMS) { "A descriptor carries 1 to $MAX_ITEMS items" }
        val caption = text?.let(MessageText::withoutNul)?.takeIf { it.isNotEmpty() }
        require(caption == null || caption.length <= captionLimit.maxLength) { "Caption is over ${captionLimit.maxLength} characters" }

        require(!viewOnce || (items.size == 1 && caption == null && items.single().kind.let { it == AttachmentKind.IMAGE || it == AttachmentKind.VIDEO })) {
            "A view-once descriptor is one image or video with no caption"
        }

        val itemBodies = items.map { itemBody(it, includeThumbnails && !viewOnce) }
        itemBodies.forEachIndexed { index, itemBody ->
            try {
                parseItem(itemBody)
            } catch (e: Rejected) {
                throw IllegalArgumentException("Outgoing item $index breaks docs/protocols/attachments.md: ${e.reason}")
            }
        }

        val body = JSONObject().apply {
            put(FIELD_V, VERSION)
            caption?.let { put(FIELD_TEXT, it) }
            put(FIELD_ITEMS, JSONArray(itemBodies))
            if (timer != null) put(ChatTimerCodec.FIELD_TIMER, ChatTimerCodec.toJson(timer))
            if (viewOnce) put(FIELD_VIEW_ONCE, true)
        }
        for (index in itemBodies.indices.reversed()) {
            if (fitsSenderLimit(body)) return DescriptorBuildResult.Built(body)
            itemBodies[index].remove(FIELD_THUMB)
        }
        return if (fitsSenderLimit(body)) DescriptorBuildResult.Built(body) else DescriptorBuildResult.TooLarge
    }

    /** Exact here: [itemBody] writes only strings and `Int` or `Long` integers. */
    private fun fitsSenderLimit(body: JSONObject) = CompactJsonSize.of(body, SENDER_MAX_BODY_BYTES) <= SENDER_MAX_BODY_BYTES

    private fun itemBody(item: AttachmentDescriptorItem, includeThumbnail: Boolean): JSONObject = JSONObject().apply {
        put(FIELD_KIND, WIRE_KINDS.getValue(item.kind))
        put(FIELD_MEDIA_TYPE, item.mediaType)
        if (item.kind == AttachmentKind.FILE) item.filename?.let { put(FIELD_FILENAME, FilenameSanitizer.sanitize(it)) }
        put(FIELD_BLOB, item.blobId)
        put(FIELD_ALG, NyxBlob.ALG)
        put(FIELD_KEY, Base64Url.encode(item.key))
        put(FIELD_DIGEST, Base64Url.encode(item.digest))
        put(FIELD_SIZE, item.size)
        put(FIELD_PADDED_SIZE, item.paddedSize)
        if (item.kind.hasFrame) {
            item.width?.let { put(FIELD_WIDTH, it) }
            item.height?.let { put(FIELD_HEIGHT, it) }
            if (includeThumbnail) item.thumbnail?.let { put(FIELD_THUMB, Base64Url.encode(it)) }
        }
        if (item.kind == AttachmentKind.VOICE || item.kind == AttachmentKind.VIDEO) item.durationMs?.let { put(FIELD_DURATION_MS, it) }
        if (item.kind == AttachmentKind.VOICE) item.waveform?.let { put(FIELD_WAVEFORM, Base64Url.encode(it)) }
    }

    /**
     * One item against the member table of the attachments protocol, in table order. A thumbnail is read only when
     * [keepThumbnail]: a view-once item's is discarded unread.
     */
    private fun parseItem(item: JSONObject, keepThumbnail: Boolean = true): AttachmentDescriptorItem {
        val kind = KINDS[item.optional(FIELD_KIND) as? String] ?: reject(DescriptorRejection.KIND)

        val mediaType = item.optional(FIELD_MEDIA_TYPE) as? String ?: reject(DescriptorRejection.MEDIA_TYPE)
        if (!isAllowedMediaType(kind, mediaType)) reject(DescriptorRejection.MEDIA_TYPE)

        val blobId = item.optional(FIELD_BLOB) as? String ?: reject(DescriptorRejection.BLOB)
        if (!BlobId.isValid(blobId)) reject(DescriptorRejection.BLOB)

        if (item.optional(FIELD_ALG) != NyxBlob.ALG) reject(DescriptorRejection.ALG)

        val key = item.bytes(FIELD_KEY, NyxBlob.KEY_SIZE) ?: reject(DescriptorRejection.KEY)
        val digest = item.bytes(FIELD_DIGEST, NyxBlob.DIGEST_SIZE) ?: reject(DescriptorRejection.DIGEST)

        val size = item.integer(FIELD_SIZE)?.takeIf { it >= 0 } ?: reject(DescriptorRejection.SIZE)
        val paddedSize = item.integer(FIELD_PADDED_SIZE)?.takeIf { it in 0..NyxBlob.MAX_PADDED_SIZE } ?: reject(DescriptorRejection.PADDED_SIZE)
        if (size > paddedSize) reject(DescriptorRejection.SIZE)

        val width = if (kind.hasFrame) item.dimension(FIELD_WIDTH) else null
        val height = if (kind.hasFrame) item.dimension(FIELD_HEIGHT) else null
        val durationMs = when (kind) {
            AttachmentKind.VOICE -> item.integer(FIELD_DURATION_MS)?.takeIf { it in 1..MAX_VOICE_DURATION_MS } ?: reject(DescriptorRejection.DURATION)
            AttachmentKind.VIDEO -> item.integer(FIELD_DURATION_MS)?.takeIf { it in 1..MAX_VIDEO_DURATION_MS } ?: reject(DescriptorRejection.DURATION)
            else -> null
        }

        val thumbnail = if (kind.hasFrame && keepThumbnail) item.optional(FIELD_THUMB)?.let(::thumbnail) else null
        val waveform = if (kind == AttachmentKind.VOICE) item.optional(FIELD_WAVEFORM)?.let(::waveform) else null
        val filename = if (kind == AttachmentKind.FILE) {
            item.optional(FIELD_FILENAME)?.let { FilenameSanitizer.sanitize(it as? String ?: reject(DescriptorRejection.FILENAME)) }
        } else {
            null
        }

        return AttachmentDescriptorItem(kind, mediaType, blobId, key, digest, size, paddedSize, width, height, durationMs, thumbnail, waveform, filename)
    }

    private fun isAllowedMediaType(kind: AttachmentKind, mediaType: String): Boolean = when (kind) {
        AttachmentKind.IMAGE -> mediaType == MEDIA_TYPE_JPEG || mediaType == MEDIA_TYPE_PNG || AnimatedImageTypes.isAnimated(mediaType)
        AttachmentKind.VIDEO -> mediaType == MEDIA_TYPE_VIDEO
        AttachmentKind.VOICE -> mediaType == MEDIA_TYPE_VOICE
        AttachmentKind.FILE -> isFileMediaType(mediaType)
    }

    /**
     * A baseline JPEG of at most 2 048 bytes, starting `FF D8 FF`, whose frame header says at most
     * 128 px on either side.
     */
    private fun thumbnail(value: Any): ByteArray {
        val text = value as? String ?: reject(DescriptorRejection.THUMBNAIL)
        if (text.length > MAX_THUMBNAIL_CHARS) reject(DescriptorRejection.THUMBNAIL)
        val bytes = Base64Url.decode(text)?.takeIf { it.size <= MAX_THUMBNAIL_BYTES } ?: reject(DescriptorRejection.THUMBNAIL)
        val frame = MediaSniffer.jpegFrame(bytes) ?: reject(DescriptorRejection.THUMBNAIL)
        if (!frame.baseline || frame.width !in 1..MAX_THUMBNAIL_SIDE || frame.height !in 1..MAX_THUMBNAIL_SIDE) reject(DescriptorRejection.THUMBNAIL)
        return bytes
    }

    private fun waveform(value: Any): ByteArray {
        val text = value as? String ?: reject(DescriptorRejection.WAVEFORM)
        return Base64Url.decode(text)?.takeIf { it.size in 1..MAX_WAVEFORM_BYTES } ?: reject(DescriptorRejection.WAVEFORM)
    }

    private fun JSONObject.dimension(name: String): Int = integer(name)?.takeIf { it in 1..MAX_DIMENSION }?.toInt() ?: reject(DescriptorRejection.DIMENSIONS)

    private fun JSONObject.bytes(name: String, length: Int): ByteArray? = (optional(name) as? String)?.let { Base64Url.decode(it, length) }

    /** The member [name], with JSON `null` read as absent. */
    private fun JSONObject.optional(name: String): Any? = opt(name)?.takeUnless { it == JSONObject.NULL }

    /** The member [name] when it is a JSON integer that fits a `Long`. */
    private fun JSONObject.integer(name: String): Long? = when (val value = optional(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    private fun invalid(reason: DescriptorRejection) = DescriptorParseResult.Invalid(reason)

    private fun reject(reason: DescriptorRejection): Nothing = throw Rejected(reason)

    /** Carries a failed item rule out of [parseItem]; no stack trace, it is not an error. */
    private class Rejected(val reason: DescriptorRejection) : Exception(null, null, false, false)

    private val AttachmentKind.hasFrame get() = this == AttachmentKind.IMAGE || this == AttachmentKind.VIDEO

    companion object {
        /** What receivers accept. */
        const val RECEIVER_MAX_BODY_BYTES = 65_536

        /** What senders produce. */
        const val SENDER_MAX_BODY_BYTES = 24_576

        const val MAX_ITEMS = 10

        /** Every organisation image to a source has exactly this padded size. */
        const val ORGANISATION_IMAGE_PADDED_SIZE = 2_097_152L

        const val MAX_DIMENSION = 16_384L
        const val MAX_VOICE_DURATION_MS = 1_800_000L
        const val MAX_VIDEO_DURATION_MS = 10_800_000L
        const val MAX_THUMBNAIL_BYTES = 2_048
        const val MAX_THUMBNAIL_SIDE = 128
        const val MAX_WAVEFORM_BYTES = 100
        const val MAX_FILE_MEDIA_TYPE_LENGTH = 127

        private const val VERSION = 1L
        private const val NUL = '\u0000'

        /** 2 048 bytes in unpadded base64url. */
        private const val MAX_THUMBNAIL_CHARS = (MAX_THUMBNAIL_BYTES * 4 + 2) / 3

        private const val FIELD_V = "v"
        private const val FIELD_TEXT = "text"
        private const val FIELD_ITEMS = "items"
        private const val FIELD_VIEW_ONCE = "view_once"
        private const val FIELD_KIND = "kind"
        private const val FIELD_MEDIA_TYPE = "media_type"
        private const val FIELD_BLOB = "blob"
        private const val FIELD_ALG = "alg"
        private const val FIELD_KEY = "key"
        private const val FIELD_DIGEST = "digest"
        private const val FIELD_SIZE = "size"
        private const val FIELD_PADDED_SIZE = "padded_size"
        private const val FIELD_WIDTH = "width"
        private const val FIELD_HEIGHT = "height"
        private const val FIELD_DURATION_MS = "duration_ms"
        private const val FIELD_THUMB = "thumb"
        private const val FIELD_WAVEFORM = "waveform"
        private const val FIELD_FILENAME = "filename"

        private const val MEDIA_TYPE_JPEG = "image/jpeg"
        private const val MEDIA_TYPE_PNG = "image/png"
        private const val MEDIA_TYPE_VIDEO = "video/mp4"
        private const val MEDIA_TYPE_VOICE = "audio/mp4"

        /** Each kind's name on the wire. */
        internal val WIRE_KINDS = mapOf(
            AttachmentKind.IMAGE to "image",
            AttachmentKind.VIDEO to "video",
            AttachmentKind.VOICE to "voice",
            AttachmentKind.FILE to "file",
        )

        /** The kind each wire name stands for. */
        internal val KINDS: Map<String?, AttachmentKind> = WIRE_KINDS.entries.associate { (kind, wire) -> wire to kind }

        /** RFC 6838 restricted names, lowercase, no parameters. */
        private val FILE_MEDIA_TYPE = Regex("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*")

        /** Whether a `file` item may claim [mediaType]. */
        fun isFileMediaType(mediaType: String): Boolean = mediaType.length <= MAX_FILE_MEDIA_TYPE_LENGTH && FILE_MEDIA_TYPE.matches(mediaType)
    }
}
