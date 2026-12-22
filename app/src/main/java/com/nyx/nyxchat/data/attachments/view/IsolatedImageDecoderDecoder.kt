@file:OptIn(ExperimentalCoilApi::class)

package com.nyx.nyxchat.data.attachments.view

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Dimension
import coil3.size.Size
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.DecodeLimits
import com.nyx.nyxchat.data.attachments.decode.IsolatedImageDecoder
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt
import com.nyx.nyxchat.data.attachments.decode.DecodeResult as PeerDecodeResult
import com.nyx.nyxchat.data.attachments.decode.ImageSource as PeerImageSource

/**
 * Coil's decoder factory for the sources [NyxAttachmentFetcher] makes (`docs/protocols/attachments.md`, "On the device",
 * the attachments protocol): it streams their bytes to [IsolatedImageDecoder], which decodes them in the isolated
 * process, and makes a drawable of the bitmap that comes back. No `BitmapFactory` or
 * `ImageDecoder` runs on a peer's bytes in this process.
 *
 * - **What it takes.** Every source marked with [AttachmentImageMetadata], and none other, so the
 *   app's other images go to Coil's own decoders. It is registered ahead of them, and it refuses
 *   no bytes itself: the header check, the format check and the caps are the isolated decoder's,
 *   whose refusal fails the request with [AttachmentViewException.Reason.UNDECODABLE].
 * - **The session.** The isolated decoder decodes one image at a time and opens the stream when
 *   its turn comes. The stream checks the session as it opens, so a request that waited its turn
 *   past the app lock sends nothing and fails with [AttachmentViewException.Reason.SESSION_CLOSED]
 *   (`docs/protocols/attachments.md`, "On the device").
 * - **The size.** The request's size is the box the image is decoded into, keeping its aspect
 *   ratio, never enlarged. An undefined side is the screen's longer side for an image and the
 *   thumbnail cap for a thumbnail; each side stays within the kind's cap and the box within 50 MP,
 *   the isolated decoder's limits.
 *
 * The isolated decoder and the session check are reached through [Lazy], so building this binds no
 * service.
 */
@Singleton
class IsolatedImageDecoderDecoder internal constructor(
    private val sessionUsable: () -> Boolean,
    private val isolatedDecode: suspend (PeerImageSource, DecodeKind, Int, Int) -> PeerDecodeResult,
) : Decoder.Factory {

    @Inject
    constructor(decoder: Lazy<IsolatedImageDecoder>, session: Lazy<SessionUsableCheck>) : this(
        sessionUsable = { session.get().checkSessionUsable() },
        isolatedDecode = { source, kind, width, height -> decoder.get().decode(source, kind, width, height) },
    )

    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
        val metadata = result.source.metadata as? AttachmentImageMetadata ?: return null
        return object : Decoder {
            override suspend fun decode(): DecodeResult = decodeIsolated(result.source, metadata, options)
        }
    }

    private suspend fun decodeIsolated(source: ImageSource, metadata: AttachmentImageMetadata, options: Options): DecodeResult = source.use {
        val metrics = options.context.resources.displayMetrics
        val (width, height) = targetSize(options.size, metadata.kind, maxOf(metrics.widthPixels, metrics.heightPixels))
        // The bytes stream from the fetcher's source into the decoder's pipe, never whole in memory
        val bytes = PeerImageSource.sniffed(metadata.format) {
            if (!sessionUsable()) throw AttachmentViewException(AttachmentViewException.Reason.SESSION_CLOSED)
            source.source().inputStream()
        }
        when (val decoded = isolatedDecode(bytes, metadata.kind, width, height)) {
            is PeerDecodeResult.Decoded -> DecodeResult(
                image = decoded.bitmap.asImage(),
                // The image itself comes back when it fits the box; one that reaches a side of it may be scaled down
                isSampled = decoded.bitmap.width >= width || decoded.bitmap.height >= height,
            )
            is PeerDecodeResult.Failed -> throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE, decodeFailure = decoded.failure)
        }
    }

    internal companion object {
        /** The box a request of [size] decodes [kind] into, as the isolated decoder takes it. */
        fun targetSize(size: Size, kind: DecodeKind, displayLongSide: Int): Pair<Int, Int> {
            val fallback = if (kind != DecodeKind.IMAGE) kind.maxSide else displayLongSide
            var width = ((size.width as? Dimension.Pixels)?.px ?: fallback).coerceIn(1, kind.maxSide)
            var height = ((size.height as? Dimension.Pixels)?.px ?: fallback).coerceIn(1, kind.maxSide)
            val pixels = width.toLong() * height
            if (pixels > DecodeLimits.MAX_PIXELS) {
                val scale = sqrt(DecodeLimits.MAX_PIXELS.toDouble() / pixels)
                width = (width * scale).toInt().coerceAtLeast(1)
                height = (height * scale).toInt().coerceAtLeast(1)
            }
            return width to height
        }
    }
}
