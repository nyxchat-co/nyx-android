package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.attachmentviewer.VideoSurface
import kotlinx.coroutines.CoroutineScope

/** The speeds a voice note steps through. */
object PlaybackSpeeds {
    private val steps = listOf(1f, 1.5f, 2f)

    /** The speed to start at: [stored], or 1x when none was chosen or it is none of ours. */
    fun startingAt(stored: Float?): Float = stored?.takeIf { it in steps } ?: steps.first()

    fun after(speed: Float): Float = steps[(steps.indexOf(speed) + 1) % steps.size]
}

/** What a chat does to the one voice note it has open; the phone drives media3 behind it, the desktop its own player. */
interface VoicePlayback {
    /** The video this has open, for the viewer to draw; null while none is, and always on a platform that plays no video. */
    val video: VideoSurface? get() = null

    /** Plays [attachmentId], or pauses it when it is the one playing, or resumes it when it is the one paused. */
    fun toggle(attachmentId: String, kind: AttachmentKind, durationMs: Long?)

    /** Moves [attachmentId] to [fraction] (0 to 1) of its length; any other item is opened and plays from there. */
    fun seekTo(attachmentId: String, kind: AttachmentKind, durationMs: Long?, fraction: Float)

    /** Silences the open video, or brings its sound back; a voice note and a platform without the control ignore it. */
    fun setMuted(muted: Boolean) = Unit

    /** Steps the speed 1x, 1.5x, 2x and back and reports it to be remembered. */
    fun cycleSpeed()

    /** Closes the open player when it is [attachmentId]'s. */
    fun stopIfOpen(attachmentId: String)

    /** Closes the open player, if any, and clears the published state. */
    fun stop()
}

/** Builds a chat's [VoicePlayback]; [onEnded] is told once a note has played to its end. */
interface VoicePlaybackFactory {
    fun create(
        scope: CoroutineScope,
        onPlayback: (PlaybackUi?) -> Unit,
        onFailure: () -> Unit,
        storedSpeed: Float?,
        onSpeedChosen: (Float) -> Unit,
        onEnded: (attachmentId: String) -> Unit,
    ): VoicePlayback
}
