package com.nyx.nyxchat.data.attachments.view

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.attachments.decode.ChildImageDecoder
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.DecodeLimits
import com.nyx.nyxchat.data.attachments.decode.DecodeRequest
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.attachments.decode.PictureDecode
import com.nyx.nyxchat.data.attachments.media.AnimatedImageSanitizer
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.model.AttachmentImageRef
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.LinkPreviewImageRef
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.awt.GraphicsEnvironment
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The pictures of the chat on this system: an attachment's, its preview's and a link preview's, decrypted in memory
 * and decoded in a child process by [ChildImageDecoder] under the limits of the phone's isolated decoder, a JPEG or a
 * PNG only; an animated item shows its first frame. Nothing is written to disk. The pictures kept for the next frame
 * live in memory, up to a byte budget, and are dropped by [clear] when the session closes.
 */
@Singleton
class DesktopPictures @Inject constructor(
    private val store: AttachmentViewStore,
    private val bytes: DecryptedBytes,
    private val messages: Lazy<MessageDao>,
    private val session: Lazy<SessionUsableCheck>,
    private val decoder: ChildImageDecoder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private val kept = LinkedHashMap<Any, ImageBitmap>(16, 0.75f, true)
    private var keptBytes = 0L
    private val viewBox = displayBox()

    /** The picture [model] names; an [AttachmentViewException] says why there is none. */
    suspend fun load(model: Any): ImageBitmap {
        synchronized(kept) { kept[model] }?.let { return it }
        val picture = withContext(ioDispatcher) {
            when (model) {
                is AttachmentImageRef -> when (model.part) {
                    AttachmentImageRef.Part.ITEM -> still(bytes.of(model.attachmentId, AttachmentKind.IMAGE, DecodeKind.IMAGE.maxInputBytes.toLong()), DecodeKind.IMAGE, animated = false)
                    AttachmentImageRef.Part.PREVIEW -> still(thumbnail(model.attachmentId), DecodeKind.THUMBNAIL, animated = false)
                    AttachmentImageRef.Part.ANIMATED, AttachmentImageRef.Part.FIRST_FRAME ->
                        still(bytes.of(model.attachmentId, AttachmentKind.IMAGE, AnimatedImageTypes.MAX_BYTES.toLong()), DecodeKind.IMAGE, animated = true)
                }
                is LinkPreviewImageRef -> still(linkThumbnail(model.messageId), DecodeKind.LINK_PREVIEW, animated = false)
                else -> throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
            }
        }
        keep(model, picture)
        return picture
    }

    /** Drops every picture held. */
    fun clear() = synchronized(kept) {
        kept.clear()
        keptBytes = 0
    }

    private fun keep(model: Any, picture: ImageBitmap) = synchronized(kept) {
        kept.put(model, picture)?.let { keptBytes -= bytesOf(it) }
        keptBytes += bytesOf(picture)
        val eldest = kept.entries.iterator()
        while (keptBytes > KEPT_BUDGET_BYTES && kept.size > 1) {
            keptBytes -= bytesOf(eldest.next().value)
            eldest.remove()
        }
    }

    private fun bytesOf(picture: ImageBitmap) = picture.width.toLong() * picture.height * DecodeLimits.BYTES_PER_PIXEL

    private suspend fun thumbnail(attachmentId: String): ByteArray = store.thumbnail(attachmentId) ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)

    private suspend fun linkThumbnail(messageId: String): ByteArray {
        if (!session.get().checkSessionUsable()) throw AttachmentViewException(AttachmentViewException.Reason.SESSION_CLOSED)
        val thumb = messages.get().thumbOf(messageId) ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
        if (MediaSniffer.sniff(thumb) != SniffedType.JPEG) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        return thumb
    }

    private suspend fun still(encoded: ByteArray, kind: DecodeKind, animated: Boolean): ImageBitmap {
        try {
            val sniffed = MediaSniffer.sniff(encoded)
            val frame = if (animated) animatedFrame(encoded, sniffed) else encoded
            try {
                val format = (if (animated) ImageFormat.firstFrameOf(MediaSniffer.sniff(frame)) else ImageFormat.of(sniffed))
                    ?: throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
                return decode(frame, DecodeRequest(kind, format, boxOf(kind), boxOf(kind)))
            } finally {
                if (frame !== encoded) frame.fill(0)
            }
        } finally {
            encoded.fill(0)
        }
    }

    private fun animatedFrame(encoded: ByteArray, sniffed: SniffedType): ByteArray {
        if (!AnimatedImageTypes.isAnimated(sniffed.mediaType)) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        val sanitized = AnimatedImageSanitizer.sanitize(encoded, claimedMediaType = sniffed.mediaType) ?: throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE)
        try {
            return if (sanitized.mediaType == AnimatedImageTypes.APNG) AnimatedImageSanitizer.defaultImageOf(sanitized.bytes) ?: throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE) else sanitized.bytes.copyOf()
        } finally {
            sanitized.wipe()
        }
    }

    private suspend fun decode(encoded: ByteArray, request: DecodeRequest): ImageBitmap = when (val picture = decoder.decode(encoded, request)) {
        is PictureDecode.Pixels -> Image.makeRaster(ImageInfo.makeN32Premul(picture.width, picture.height), picture.bytes, picture.width * DecodeLimits.BYTES_PER_PIXEL)
            .use { it.toComposeImageBitmap() }
        is PictureDecode.Failed -> throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE, decodeFailure = picture.failure)
    }

    private fun boxOf(kind: DecodeKind) = if (kind == DecodeKind.IMAGE) viewBox else kind.maxSide

    private companion object {
        /** The pictures kept for the next frame, in decoded bytes. */
        const val KEPT_BUDGET_BYTES = 256L * 1024 * 1024

        const val FALLBACK_BOX = 2_560
        const val MIN_BOX = 1_024
        const val MAX_BOX = 4_096

        /** The box a picture is decoded into: the longest side of the largest screen in device pixels, never enlarging. */
        fun displayBox(): Int {
            if (GraphicsEnvironment.isHeadless()) return FALLBACK_BOX
            return GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.maxOf { device ->
                val configuration = device.defaultConfiguration
                (maxOf(configuration.bounds.width, configuration.bounds.height) * configuration.defaultTransform.scaleX).toInt()
            }.coerceIn(MIN_BOX, MAX_BOX)
        }
    }
}
