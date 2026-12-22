@file:OptIn(ExperimentalCoilApi::class)

package com.nyx.nyxchat.data.attachments.view

import android.os.Build
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.CachePolicy
import coil3.request.Options
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.attachments.media.AnimatedImageSanitizer
import com.nyx.nyxchat.data.attachments.media.SanitizedAnimation
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.model.AttachmentImageRef
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSource
import okio.FileSystem
import okio.buffer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coil's fetcher factory for [AttachmentImageRef] (`docs/protocols/attachments.md`, "On the device"): it hands the
 * isolated decoder an image's bytes, and never a byte that is not a JPEG or a PNG.
 *
 * - **An item** is read from its file, whose whole object is on this device: a received image once
 *   `AVAILABLE`, or one this device encrypted and sent. The file is decrypted through
 *   [BlobCipher]'s chunk reader into an Okio source, each chunk authenticated as it is read, ending
 *   at the item's `size`. Nothing is decrypted into a file.
 * - **A preview** is the thumbnail stored with the descriptor, read from the database.
 * - **The sniff.** The first bytes are sniffed before the source is handed on: an item only as the
 *   JPEG or PNG it claims to be, of the `image` kind; a preview as a JPEG or a PNG. Anything else
 *   fails with [AttachmentViewException.Reason.TYPE_MISMATCH], before any decoder sees it.
 * - **The result** is marked with [AttachmentImageMetadata], which only [IsolatedImageDecoderDecoder]
 *   decodes, so no platform decoder runs on a peer's bytes in this process.
 * - **The disk cache.** A request that would allow Coil's disk cache gets no fetcher here;
 *   the app's ImageLoader turns it off for every attachment request before this sees it.
 *
 * Every read goes through [AttachmentViewStore], which checks the session first, and an item's
 * source checks it again before each chunk it decrypts, so a request that outlives the app lock,
 * queued behind other decodes, decrypts nothing past it.
 */
@Singleton
class NyxAttachmentFetcher @Inject constructor(
    private val store: AttachmentViewStore,
    private val cipher: BlobCipher,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : Fetcher.Factory<AttachmentImageRef> {

    override fun create(data: AttachmentImageRef, options: Options, imageLoader: ImageLoader): Fetcher? {
        if (options.diskCachePolicy != CachePolicy.DISABLED) return null
        return object : Fetcher {
            override suspend fun fetch(): FetchResult = withContext(ioDispatcher) {
                when (data.part) {
                    AttachmentImageRef.Part.ITEM -> item(data.attachmentId, options.fileSystem)
                    AttachmentImageRef.Part.PREVIEW -> preview(data.attachmentId, options.fileSystem)
                    AttachmentImageRef.Part.ANIMATED -> animated(data.attachmentId, options.fileSystem, playing = true)
                    AttachmentImageRef.Part.FIRST_FRAME -> animated(data.attachmentId, options.fileSystem, playing = false)
                }
            }
        }
    }

    private suspend fun item(attachmentId: String, fileSystem: FileSystem): SourceFetchResult {
        val item = store.item(attachmentId) ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
        if (item.kind != AttachmentKind.IMAGE.name) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        if (item.readability() != Readability.WHOLE) throw AttachmentViewException(AttachmentViewException.Reason.NOT_AVAILABLE)

        val source = BlobPlaintextSource.open(item, store, cipher).buffer()
        try {
            val head = source.peek().readByteArray(minOf(item.size, MediaSniffer.HEAD_SIZE.toLong()))
            val sniffed = MediaSniffer.sniff(head)
            head.fill(0)
            val format = ImageFormat.of(sniffed)?.takeIf { MediaSniffer.fitsKind(AttachmentKind.IMAGE, item.mediaType, sniffed) }
                ?: throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
            return result(source, fileSystem, DecodeKind.IMAGE, format)
        } catch (e: Throwable) {
            source.close()
            throw e
        }
    }

    /**
     * An animated item, read whole (at most [AnimatedImageTypes.MAX_BYTES]) and rewritten by
     * [AnimatedImageSanitizer] before any decoder sees it: bytes that are not the GIF, WebP or PNG
     * the item claims, or whose structure breaks off, fail the request. It is marked with
     * [AnimatedImageMetadata], which [AnimatedImageDecoder] decodes.
     */
    private suspend fun animated(attachmentId: String, fileSystem: FileSystem, playing: Boolean): SourceFetchResult {
        val item = store.item(attachmentId) ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
        if (item.kind != AttachmentKind.IMAGE.name || !AnimatedImageTypes.isAnimated(item.mediaType) || item.size > AnimatedImageTypes.MAX_BYTES) {
            throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        }
        if (item.readability() != Readability.WHOLE) throw AttachmentViewException(AttachmentViewException.Reason.NOT_AVAILABLE)

        val bytes = BlobPlaintextSource.open(item, store, cipher).buffer().use { it.readByteArray(item.size) }
        val sanitized = try {
            if (!MediaSniffer.fitsKind(AttachmentKind.IMAGE, item.mediaType, MediaSniffer.sniff(bytes))) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
            AnimatedImageSanitizer.sanitize(bytes, claimedMediaType = item.mediaType) ?: throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE)
        } finally {
            bytes.fill(0)
        }
        try {
            if (playing && plays(item.mediaType, sanitized)) {
                return SourceFetchResult(
                    source = ImageSource(Buffer().write(sanitized.bytes), fileSystem, AnimatedImageMetadata),
                    mimeType = item.mediaType,
                    dataSource = DataSource.DISK,
                )
            }
            // The first frame goes through the isolated decoder like any still; an APNG is a PNG once
            // its animation chunks are left out
            val still = (if (item.mediaType == AnimatedImageTypes.APNG) AnimatedImageSanitizer.defaultImageOf(sanitized.bytes) else sanitized.bytes)
                ?: throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE)
            try {
                val format = ImageFormat.firstFrameOf(MediaSniffer.sniff(still)) ?: throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE)
                return result(Buffer().write(still), fileSystem, DecodeKind.IMAGE, format)
            } finally {
                still.fill(0)
            }
        } finally {
            sanitized.wipe()
        }
    }

    /**
     * Whether [animation] of [mediaType] plays: a GIF on any API level, the other formats from API 30,
     * and only a canvas of at most [MAX_PLAYED_PIXELS], as on iOS; a larger one shows its first frame.
     */
    private fun plays(mediaType: String, animation: SanitizedAnimation) = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || mediaType == AnimatedImageTypes.GIF) &&
        animation.width.toLong() * animation.height <= MAX_PLAYED_PIXELS

    private suspend fun preview(attachmentId: String, fileSystem: FileSystem): SourceFetchResult {
        val thumbnail = store.thumbnail(attachmentId) ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
        val format = ImageFormat.of(MediaSniffer.sniff(thumbnail)) ?: throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        return result(Buffer().write(thumbnail), fileSystem, DecodeKind.THUMBNAIL, format)
    }

    private fun result(source: BufferedSource, fileSystem: FileSystem, kind: DecodeKind, format: ImageFormat) = SourceFetchResult(
        source = ImageSource(source, fileSystem, AttachmentImageMetadata(kind, format)),
        mimeType = format.mediaType,
        dataSource = DataSource.DISK,
    )
}

/** The most pixels of canvas an animation plays at: 4 MP, as on iOS. */
private const val MAX_PLAYED_PIXELS = 4_000_000L

/**
 * Marks a source [NyxAttachmentFetcher] made, with what it holds: the kind it is decoded as and the
 * format its bytes sniffed as. [IsolatedImageDecoderDecoder] decodes every source that carries it,
 * and no other.
 */
internal class AttachmentImageMetadata(val kind: DecodeKind, val format: ImageFormat) : ImageSource.Metadata()

/** Marks a source of an animated item that plays: [IsolatedImageDecoderDecoder] leaves it alone and [AnimatedImageDecoder] decodes it. */
internal object AnimatedImageMetadata : ImageSource.Metadata()
