@file:OptIn(ExperimentalCoilApi::class)

package com.nyx.nyxchat.data.attachments.view

import android.graphics.Bitmap
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.IsolatedImageDecoder
import com.nyx.nyxchat.data.attachments.media.AnimationFrame
import com.nyx.nyxchat.data.attachments.media.AnimationFrames
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.ByteArrayInputStream
import javax.inject.Inject
import javax.inject.Singleton
import com.nyx.nyxchat.data.attachments.decode.DecodeResult as PeerDecodeResult
import com.nyx.nyxchat.data.attachments.decode.ImageSource as PeerImageSource

/**
 * Coil's decoder factory for the animated sources [NyxAttachmentFetcher] makes (`docs/protocols/attachments.md`,
 * "On the device"). Their bytes were rewritten by `AnimatedImageSanitizer` first. No platform
 * decoder runs on them in this process: [AnimationFrames] cuts them into one-frame stills, and
 * each still is decoded by [IsolatedImageDecoder] as a [DecodeKind.ANIMATION_FRAME] while a
 * [FrameAnimationDrawable] composites the pixels.
 *
 * The first frame is decoded before the drawable is returned, so bytes that cannot be played
 * fail the request like a still that cannot be decoded, with
 * [AttachmentViewException.Reason.UNDECODABLE]. The session is checked as each frame's bytes are
 * opened ([AttachmentViewException.Reason.SESSION_CLOSED]).
 *
 * It takes sources marked with [AnimatedImageMetadata] and no other. The isolated decoder and the
 * session check are reached through [Lazy], so building this binds no service.
 */
@Singleton
class AnimatedImageDecoder internal constructor(
    private val sessionUsable: () -> Boolean,
    private val isolatedDecode: suspend (PeerImageSource, DecodeKind, Int, Int) -> PeerDecodeResult,
    private val playDispatcher: CoroutineDispatcher,
) : Decoder.Factory {

    @Inject
    constructor(decoder: Lazy<IsolatedImageDecoder>, session: Lazy<SessionUsableCheck>) : this(
        sessionUsable = { session.get().checkSessionUsable() },
        isolatedDecode = { source, kind, width, height -> decoder.get().decode(source, kind, width, height) },
        playDispatcher = Dispatchers.Default,
    )

    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
        if (result.source.metadata !is AnimatedImageMetadata) return null
        return object : Decoder {
            override suspend fun decode(): DecodeResult = play(result)
        }
    }

    private suspend fun play(result: SourceFetchResult): DecodeResult {
        val bytes = result.source.use { it.source().readByteArray() }
        val split = try {
            AnimationFrames.split(bytes)
        } finally {
            bytes.fill(0)
        }
        val animation = split ?: throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE)
        val first = decodeFrame(animation.frames[0]) ?: run {
            animation.wipe()
            throw AttachmentViewException(AttachmentViewException.Reason.UNDECODABLE)
        }
        return DecodeResult(
            image = FrameAnimationDrawable(animation, first, ::decodeFrame, playDispatcher, sessionUsable).asImage(),
            isSampled = false,
        )
    }

    /** The pixels of [frame], or null when the isolated decoder refused them or the frame is not the size it names. */
    private suspend fun decodeFrame(frame: AnimationFrame): Bitmap? {
        val source = PeerImageSource.sniffed(frame.format) {
            if (!sessionUsable()) throw AttachmentViewException(AttachmentViewException.Reason.SESSION_CLOSED)
            ByteArrayInputStream(frame.still)
        }
        val decoded = isolatedDecode(source, DecodeKind.ANIMATION_FRAME, frame.width, frame.height) as? PeerDecodeResult.Decoded ?: return null
        val bitmap = decoded.bitmap
        if (bitmap.width == frame.width && bitmap.height == frame.height) return bitmap
        bitmap.recycle()
        return null
    }
}
