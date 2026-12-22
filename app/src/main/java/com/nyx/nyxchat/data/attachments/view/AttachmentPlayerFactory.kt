package com.nyx.nyxchat.data.attachments.view

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds the ExoPlayer of one video or voice note (`docs/protocols/attachments.md`, "On the device"):
 * - it reads the item through [BlobDataSource], decrypting as it plays, and through nothing else:
 *   no cache, no network. The data source goes by the item's row, not by the kind given here: it
 *   opens only a video or a voice note whose first bytes sniff as the MP4 the row claims, and a
 *   voice note only once it is whole;
 * - it parses MP4 only, the one container Nyx sends video and voice in, with no subtitle parser,
 *   and has video and audio renderers only, so no subtitle, metadata or image renderer runs on a
 *   peer's file;
 * - its audio is for media (`USAGE_MEDIA`), speech for a voice note and a movie's for a video, and
 *   only the system may capture it, as the manifest's `allowAudioPlaybackCapture` says for the app;
 * - it takes audio focus, pauses when the audio output becomes noisy (headphones unplugged), and
 *   reports nothing to the platform's media metrics;
 * - its media item is the item's URI and nothing more: no `MediaMetadata`, and no `MediaSession`
 *   anywhere, so nothing appears on the lock screen or reaches a car or headset over AVRCP.
 *
 * Every player it builds is held by [AttachmentPlayers] until it is released, which the app lock
 * does for those still held. Call [create] on the thread whose looper the player is to use, the
 * main thread for a screen.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Singleton
class AttachmentPlayerFactory internal constructor(
    private val context: Context,
    private val dataSources: (String) -> DataSource.Factory,
    private val players: AttachmentPlayers,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        store: AttachmentViewStore,
        cipher: BlobCipher,
        players: AttachmentPlayers,
    ) : this(
        context = context,
        dataSources = { attachmentId -> BlobDataSource.Factory(attachmentId, store, cipher) },
        players = players,
    )

    /**
     * A player of [attachmentId], an item of [kind] `VIDEO` or `VOICE`, with its media item set
     * and not prepared yet. [kind] chooses the audio attributes.
     *
     * @throws IllegalArgumentException for any other kind.
     */
    fun create(attachmentId: String, kind: AttachmentKind): ExoPlayer {
        require(kind == AttachmentKind.VIDEO || kind == AttachmentKind.VOICE) { "Only a video or a voice note plays" }
        val player = ExoPlayer.Builder(context)
            .setRenderersFactory(AudioVideoRenderersFactory(context))
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(dataSources(attachmentId), MP4_ONLY))
            // Takes audio focus, and gives it back when it pauses
            .setAudioAttributes(audioAttributesFor(kind), true)
            .setHandleAudioBecomingNoisy(true)
            .setUsePlatformDiagnostics(false)
            .build()
        player.setMediaItem(MediaItem.fromUri(BlobDataSource.uriFor(attachmentId)))
        players.register(player)
        return player
    }

    private companion object {
        /** The MP4 extractor alone, parsing no subtitle track. */
        val MP4_ONLY = Mp4Extractor.newFactory(SubtitleParser.Factory.UNSUPPORTED)

        fun audioAttributesFor(kind: AttachmentKind): AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(if (kind == AttachmentKind.VOICE) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MOVIE)
            .setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_SYSTEM)
            .build()
    }
}

/**
 * ExoPlayer's default renderers less those an attachment has no use for: text, metadata, camera
 * motion, image and any other. Video and audio decode through `MediaCodec`, in the platform's
 * sandboxed codec processes; an image renderer would decode with the platform image decoder in
 * this one.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private class AudioVideoRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) = Unit

    override fun buildMetadataRenderers(context: Context, output: MetadataOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) = Unit

    override fun buildCameraMotionRenderers(context: Context, extensionRendererMode: Int, out: ArrayList<Renderer>) = Unit

    override fun buildImageRenderers(context: Context, out: ArrayList<Renderer>) = Unit

    override fun buildMiscellaneousRenderers(context: Context, eventHandler: Handler, extensionRendererMode: Int, out: ArrayList<Renderer>) = Unit
}
