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
import com.nyx.nyxchat.domain.attachment.model.VideoCodecRequests
import com.nyx.nyxchat.domain.attachment.model.VideoSupport
import com.nyx.nyxchat.domain.attachment.repository.PickedSourceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads a pick's first bytes to say what it is. The desktop re-encodes JPEG and PNG only, so every other picture goes as the
 * file it was picked as. A video is one only where this system can send it ([VideoSupport.canSend]) and the transcoder reads it:
 * every other video goes as a file.
 */
@Singleton
class DesktopPickedSources @Inject constructor(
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
        PickedSource(kindOf(uri), description?.size, description?.displayName)
    }

    override suspend fun isTooLongVideo(uri: String): Boolean = VideoSupport.state.value.canSend && transcoder.probe(uri).let { it is VideoProbeOutcome.Refused && it.reason == VideoRefusal.TOO_LONG }

    private suspend fun kindOf(uri: String): PickedSourceKind {
        val head = ByteArray(MediaSniffer.HEAD_SIZE)
        return try {
            val length = sources.open(uri).use { it.readNBytes(head, 0, head.size) }
            when (val format = MediaSniffer.sniff(head, length)) {
                SniffedType.JPEG -> PickedSourceKind.STILL_IMAGE
                SniffedType.PNG -> if (AnimatedImages.isAnimated(head, length, format)) PickedSourceKind.ANIMATED_IMAGE else PickedSourceKind.STILL_IMAGE
                SniffedType.MP4, SniffedType.QUICKTIME -> videoKind(uri)
                else -> PickedSourceKind.OTHER
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            PickedSourceKind.OTHER
        } catch (e: RuntimeException) {
            PickedSourceKind.OTHER
        } finally {
            head.fill(0)
        }
    }

    /** A video where this computer can prepare it; one it cannot read goes as a file only when the user says so, since the file keeps its metadata. */
    private suspend fun videoKind(uri: String): PickedSourceKind {
        val support = withTimeoutOrNull(SUPPORT_WAIT_MS) { VideoSupport.state.first { it.gap != VideoSupport.Gap.NOT_CHECKED } } ?: VideoSupport.state.value
        if (!support.canSend) {
            if (support.gap != VideoSupport.Gap.NOT_CHECKED) VideoCodecRequests.raiseForPick()
            return PickedSourceKind.OTHER
        }
        return when (val probed = transcoder.probe(uri)) {
            is VideoProbeOutcome.Probed -> PickedSourceKind.VIDEO
            is VideoProbeOutcome.Refused -> when (probed.reason) {
                VideoRefusal.TOO_LONG -> PickedSourceKind.VIDEO
                VideoRefusal.SOURCE_GONE -> PickedSourceKind.OTHER
                VideoRefusal.FAILED -> if (VideoCodecRequests.askSendAsFile()) PickedSourceKind.VIDEO_AS_FILE else PickedSourceKind.DECLINED
            }
        }
    }

    private companion object {
        /** How long a pick waits for the first look at the codecs, which on Windows starts a child. */
        const val SUPPORT_WAIT_MS = 40_000L
    }
}
