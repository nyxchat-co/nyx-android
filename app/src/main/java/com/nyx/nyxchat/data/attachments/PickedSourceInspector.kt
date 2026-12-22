package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.attachments.media.AnimatedImages
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.PickedSource
import com.nyx.nyxchat.domain.attachment.model.PickedSourceKind
import com.nyx.nyxchat.domain.attachment.repository.PickedSourceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [PickedSourceRepository] over the picked sources: the attach sheet's reading of a pick before
 * its row exists (`docs/protocols/attachments.md`, "On the device").
 *
 * The first [MediaSniffer.HEAD_SIZE] bytes say whether the pick is a still-image format at all; an
 * MP4 or QuickTime file, or a pick the provider types `video/…` (a WebM, a 3GP), is
 * [PickedSourceKind.VIDEO], and anything else is [PickedSourceKind.OTHER], with nothing more read. A GIF, WebP or PNG is read
 * further, up to [MAX_INSPECTED_BYTES], for the animation marks [AnimatedImages] looks for (a second
 * GIF frame, WebP's animation flag or `ANIM` chunk, an APNG's `acTL`); a JPEG, HEIF or AVIF is never
 * animated by those marks, so nothing more of it is read. An animated file whose second frame lies
 * past the cap passes as still here and is refused by the preparer instead ("Couldn't prepare this
 * item"), never sent with its own bytes; HEIF and AVIF sequences are left to the preparer the same
 * way, where `ImageDecoder` reports them.
 *
 * A source that cannot be opened or read is [PickedSourceKind.OTHER]: a photo picked that way is
 * still an `image`, so the preparer reads it again and fails it when it still cannot, and the sheet
 * does not have to say why. What is read is zeroed. The provider's name and size go to the
 * composer's chip; no URI or name reaches a log.
 *
 * A video's length is read by the transcoder's own probe ([isTooLongVideo]), which decodes no
 * frame, so the sheet refuses one over 15 minutes by the same rule the preparer applies.
 */
@Singleton
class PickedSourceInspector @Inject constructor(
    private val sources: AttachmentSources,
    private val transcoder: VideoTranscoder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : PickedSourceRepository {

    override suspend fun inspect(uri: String): PickedSource = withContext(ioDispatcher) {
        val description = try {
            sources.describe(uri)
        } catch (e: RuntimeException) {
            null
        }
        PickedSource(kindOf(uri, description?.mediaType), description?.size, description?.displayName)
    }

    override suspend fun isTooLongVideo(uri: String): Boolean {
        val probed = try {
            transcoder.probe(uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // The preparer probes it again, and refuses what does not read
            return false
        }
        return probed is VideoProbeOutcome.Refused && probed.reason == VideoRefusal.TOO_LONG
    }

    /** What the bytes say, or a video when they say nothing and the provider types it as one. */
    private fun kindOf(uri: String, mediaType: String?): PickedSourceKind {
        val kind = kindByBytes(uri)
        return if (kind == PickedSourceKind.OTHER && mediaType?.startsWith(VIDEO_TYPE_PREFIX) == true) PickedSourceKind.VIDEO else kind
    }

    private fun kindByBytes(uri: String): PickedSourceKind = try {
        sources.open(uri).use { input -> kindOf(input) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        PickedSourceKind.OTHER
    } catch (e: SecurityException) {
        PickedSourceKind.OTHER
    } catch (e: RuntimeException) {
        PickedSourceKind.OTHER
    }

    private fun kindOf(input: InputStream): PickedSourceKind {
        val head = ByteArray(MediaSniffer.HEAD_SIZE)
        val headLength = input.readUpTo(head, 0)
        val format = MediaSniffer.sniff(head, headLength)
        if (format in VIDEO_FORMATS) {
            head.fill(0)
            return PickedSourceKind.VIDEO
        }
        if (format !in STILL_FORMATS) {
            head.fill(0)
            return PickedSourceKind.OTHER
        }
        if (format !in ANIMATABLE_FORMATS) {
            head.fill(0)
            return PickedSourceKind.STILL_IMAGE
        }

        // The rest, up to the cap, for the animation marks
        var buffer = head.copyOf(maxOf(headLength, INITIAL_BUFFER_BYTES))
        head.fill(0)
        var length = headLength
        try {
            while (length < MAX_INSPECTED_BYTES) {
                if (length == buffer.size) buffer = buffer.grown(minOf(buffer.size * 2L, MAX_INSPECTED_BYTES.toLong()).toInt())
                val read = input.read(buffer, length, buffer.size - length)
                if (read < 0) break
                length += read
            }
            return if (AnimatedImages.isAnimated(buffer, length, format)) PickedSourceKind.ANIMATED_IMAGE else PickedSourceKind.STILL_IMAGE
        } finally {
            buffer.fill(0)
        }
    }

    /** A copy of this array, [size] long; this one is zeroed. */
    private fun ByteArray.grown(size: Int): ByteArray = copyOf(size).also { fill(0) }

    /** Fills [target] from [from] as far as the stream goes; how many bytes it read. */
    private fun InputStream.readUpTo(target: ByteArray, from: Int): Int {
        var filled = from
        while (filled < target.size) {
            val count = read(target, filled, target.size - filled)
            if (count < 0) break
            filled += count
        }
        return filled - from
    }

    private companion object {
        /** The most of a GIF, WebP or PNG read for its animation marks. */
        const val MAX_INSPECTED_BYTES = 16 * 1024 * 1024

        const val INITIAL_BUFFER_BYTES = 256 * 1024

        /** The still-image formats the preparer re-encodes ([com.nyx.nyxchat.data.attachments.media.ImageReencoder]). */
        val STILL_FORMATS = setOf(SniffedType.JPEG, SniffedType.PNG, SniffedType.GIF, SniffedType.WEBP, SniffedType.HEIF, SniffedType.AVIF)

        /** The video formats the bytes tell apart; the transcoder reads others the provider types as video too. */
        val VIDEO_FORMATS = setOf(SniffedType.MP4, SniffedType.QUICKTIME)

        /** A provider's media type for a video. */
        const val VIDEO_TYPE_PREFIX = "video/"

        /** The formats whose own bytes say whether they are animated ([AnimatedImages]). */
        val ANIMATABLE_FORMATS = setOf(SniffedType.PNG, SniffedType.GIF, SniffedType.WEBP)
    }
}
