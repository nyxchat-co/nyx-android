package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.video.Mp4VideoReader
import com.nyx.nyxchat.data.attachments.media.video.VideoPlayer
import com.nyx.nyxchat.data.attachments.view.AttachmentViewException
import com.nyx.nyxchat.data.attachments.view.DecryptedBytes
import com.nyx.nyxchat.data.attachments.view.DecryptedVideo
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.attachmentviewer.VideoSurface
import com.nyx.nyxchat.ui.chat.PlaybackSpeeds
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.chat.VoicePlayback
import com.nyx.nyxchat.ui.chat.VoicePlaybackFactory
import com.nyx.nyxchat.ui.platform.DesktopVideoSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plays the voice notes and videos of a chat on the desktop: a note is decrypted in memory, decoded by the OS codec in a child process and
 * written to the sound line; a video is read through its cipher a chunk at a time, its access units go to the decode child and the frames and
 * sound come back. Nothing is written to disk. One item plays at a time, a note at the speed picked for the notes of the chat.
 */
@Singleton
class DesktopVoicePlayback @Inject constructor(
    private val voice: DesktopVoice,
    private val decrypted: DecryptedBytes,
    private val decryptedVideo: DecryptedVideo,
    private val desktopVideo: DesktopVideo,
) : VoicePlaybackFactory {
    private val sounding = ConcurrentHashMap.newKeySet<Playback>()

    /** Whether a note is playing or a video is playing and moving: the app lock waits for it. */
    val isPlaying: Boolean get() = sounding.any { it.isAdvancing() }

    override fun create(
        scope: CoroutineScope,
        onPlayback: (PlaybackUi?) -> Unit,
        onFailure: () -> Unit,
        storedSpeed: Float?,
        onSpeedChosen: (Float) -> Unit,
        onEnded: (attachmentId: String) -> Unit,
    ): VoicePlayback = Playback(scope, onPlayback, onFailure, storedSpeed, onSpeedChosen, onEnded)

    private inner class Playback(
        private val scope: CoroutineScope,
        private val onPlayback: (PlaybackUi?) -> Unit,
        private val onFailure: () -> Unit,
        storedSpeed: Float?,
        private val onSpeedChosen: (Float) -> Unit,
        private val onEnded: (attachmentId: String) -> Unit,
    ) : VoicePlayback {
        private var attachmentId: String? = null
        private var track: Track? = null
        private var surface: DesktopVideoSurface? = null
        private var muted = false
        private var speed = PlaybackSpeeds.startingAt(storedSpeed)
        private var playing = false
            set(value) {
                field = value
                if (value) sounding += this else sounding -= this
            }
        private var durationMs = 0L
        private var opening: Job? = null
        private var progress: Job? = null

        override val video: VideoSurface? get() = surface

        fun isAdvancing(): Boolean = track?.isAdvancing ?: false

        override fun toggle(attachmentId: String, kind: AttachmentKind, durationMs: Long?) {
            val current = track
            if (current != null && this.attachmentId == attachmentId) {
                if (playing) pause(current) else play(current)
                return
            }
            open(attachmentId, kind, startFraction = 0f)
        }

        override fun seekTo(attachmentId: String, kind: AttachmentKind, durationMs: Long?, fraction: Float) {
            val current = track
            if (current != null && this.attachmentId == attachmentId) {
                current.seekTo(positionAt(fraction, current.durationMs))
                publish()
                return
            }
            open(attachmentId, kind, startFraction = fraction)
        }

        override fun cycleSpeed() {
            speed = PlaybackSpeeds.after(speed)
            track?.setSpeed(speed)
            onSpeedChosen(speed)
            publish()
        }

        override fun setMuted(muted: Boolean) {
            this.muted = muted
            track?.mute(muted)
        }

        override fun stopIfOpen(attachmentId: String) {
            if (this.attachmentId == attachmentId) stop()
        }

        override fun stop() {
            opening?.cancel()
            opening = null
            progress?.cancel()
            progress = null
            val current = track ?: return
            track = null
            surface = null
            attachmentId = null
            playing = false
            current.close()
            onPlayback(null)
        }

        private fun open(id: String, kind: AttachmentKind, startFraction: Float) {
            stop()
            attachmentId = id
            opening = scope.launch {
                val loaded = try {
                    withContext(NonCancellable + Dispatchers.Default) { if (kind == AttachmentKind.VIDEO) openVideo(id) else openNote(id, kind) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed()
                    return@launch
                } catch (e: OutOfMemoryError) {
                    failed()
                    return@launch
                }
                if (!isActive) {
                    loaded.close()
                    return@launch
                }
                track = loaded
                if (loaded is VideoTrack) {
                    surface = loaded.surface
                    if (loaded.failed) {
                        failed()
                        return@launch
                    }
                }
                durationMs = loaded.durationMs
                loaded.mute(muted)
                loaded.setSpeed(speed)
                if (startFraction > 0f) loaded.seekTo(positionAt(startFraction, loaded.durationMs))
                play(loaded)
            }
        }

        private suspend fun openNote(id: String, kind: AttachmentKind): Track {
            val bytes = decrypted.of(id, kind, MAX_NOTE_BYTES)
            try {
                lateinit var created: NoteTrack
                created = NoteTrack(voice.newPlayer().also { it.load(bytes) }) { scope.launch { finished(created) } }
                return created
            } finally {
                bytes.fill(0)
            }
        }

        private suspend fun openVideo(id: String): Track {
            val source = decryptedVideo.open(id)
            var player: VideoPlayer? = null
            try {
                val movie = Mp4VideoReader.read(source)
                val surface = DesktopVideoSurface()
                lateinit var created: VideoTrack
                player = VideoPlayer(
                    source = source,
                    movie = movie,
                    session = desktopVideo.newSession(),
                    sink = surface::show,
                    onEnded = { scope.launch { finished(created) } },
                    onFailed = {
                        created.failed = true
                        scope.launch { if (track === created) failed() }
                    },
                )
                created = VideoTrack(player, surface)
                player.start()
                return created
            } catch (e: Throwable) {
                player?.close() ?: source.close()
                throw e
            }
        }

        private fun failed() {
            stop()
            onFailure()
        }

        private fun play(current: Track) {
            current.play()
            playing = true
            progress?.cancel()
            progress = scope.launch {
                while (isActive) {
                    publish()
                    delay(PROGRESS_INTERVAL_MS)
                }
            }
            publish()
        }

        private fun pause(current: Track) {
            current.pause()
            playing = false
            progress?.cancel()
            progress = null
            publish()
        }

        private fun finished(ended: Track) {
            if (track !== ended) return
            val id = attachmentId ?: return
            progress?.cancel()
            progress = null
            playing = false
            ended.seekTo(0)
            publish()
            onEnded(id)
        }

        private fun publish() {
            val current = track ?: return
            val id = attachmentId ?: return
            onPlayback(PlaybackUi(id, isPlaying = playing, positionMs = current.positionMs, durationMs = durationMs, speed = speed))
        }

        private fun positionAt(fraction: Float, totalMs: Long): Long =
            (fraction.coerceIn(0f, 1f).toDouble() * totalMs).toLong().coerceAtMost((totalMs - 1L).coerceAtLeast(0L))
    }

    /** What plays: a voice note on the sound line, or a video. */
    private interface Track : Closeable {
        val positionMs: Long
        val durationMs: Long

        fun play()

        fun pause()

        fun seekTo(positionMs: Long)

        fun mute(muted: Boolean) = Unit

        /** A video has no speed control and ignores it. */
        fun setSpeed(speed: Float) = Unit

        /** Whether it is playing and moving, for the app lock. */
        val isAdvancing: Boolean
    }

    private class NoteTrack(private val player: VoiceNotePlayer, private val onEnded: () -> Unit) : Track {
        override val positionMs: Long get() = player.positionMs
        override val durationMs: Long get() = player.durationMs
        override val isAdvancing: Boolean get() = true

        override fun play() = player.play(onEnded)

        override fun pause() = player.pause()

        override fun seekTo(positionMs: Long) = player.seekTo(positionMs)

        override fun setSpeed(speed: Float) {
            player.speed = speed
        }

        override fun close() = player.close()
    }

    private class VideoTrack(private val player: VideoPlayer, val surface: DesktopVideoSurface) : Track {
        override val positionMs: Long get() = player.positionMs
        override val durationMs: Long get() = player.durationMs
        override val isAdvancing: Boolean get() = player.isAdvancing

        /** Set when the player failed, which may be before this track is the one playing. */
        @Volatile var failed = false

        override fun play() = player.play()

        override fun pause() = player.pause()

        override fun seekTo(positionMs: Long) = player.seekTo(positionMs)

        override fun mute(muted: Boolean) {
            player.muted = muted
        }

        override fun close() = player.close()
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 250L
        const val MAX_NOTE_BYTES = 32L * 1024 * 1024
    }
}
