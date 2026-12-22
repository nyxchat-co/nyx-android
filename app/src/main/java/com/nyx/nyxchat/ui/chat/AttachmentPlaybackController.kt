package com.nyx.nyxchat.ui.chat

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.attachmentviewer.Media3Video
import com.nyx.nyxchat.ui.attachmentviewer.VideoSurface
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Drives the one player a screen has open (`docs/protocols/attachments.md`, "On the device"): opens it on the first tap,
 * prepares and plays it, pauses and resumes it on the next taps, publishes its position while it
 * plays, and closes it when the screen leaves or another item is tapped. One item plays at a time:
 * tapping a second voice note closes the first. A note that plays to its end is reported through
 * [onEnded], once the control shows it back at the start.
 *
 * The app lock releases every player under the screen and
 * tells no listener, so the control reads the player's state as it ticks and, when it finds the
 * player idle again, treats it as gone: the published state clears, and the next tap opens a fresh
 * player rather than poking a released one. A player that errors is closed the same way, and the
 * screen is told once through [onFailure].
 *
 * Every call runs on the main thread, whose looper the player uses; [scope] is the screen's
 * `viewModelScope`.
 */
internal class AttachmentPlaybackController(
    private val scope: CoroutineScope,
    private val openPlayer: (attachmentId: String, kind: AttachmentKind) -> Player,
    private val closePlayer: (Player) -> Unit,
    private val onPlayback: (PlaybackUi?) -> Unit,
    private val onFailure: () -> Unit,
    private val progressIntervalMs: Long = PROGRESS_INTERVAL_MS,
    storedSpeed: Float? = null,
    private val onSpeedChosen: (Float) -> Unit = {},
    private val onEnded: (attachmentId: String) -> Unit = {},
) : VoicePlayback {

    /** The open player, for a video surface to attach to; null while nothing is open. */
    var player: Player? = null
        private set

    override val video: VideoSurface? get() = player?.let(::Media3Video)

    private var attachmentId: String? = null
    private var durationMs = 0L

    /**
     * A seek asked for before the player knew its length, as a fraction. It lands on the first
     * READY, against the length the player reports: the descriptor's is the sender's claim, and
     * a note that is not prepared yet cannot be moved.
     */
    private var pendingFraction: Float? = null

    /**
     * The rate voice notes play at, kept here rather than on a player: it outlives each player, so
     * the next note starts at the speed the last one was left at. It starts at [storedSpeed], the
     * one the user chose in an earlier session; a value this build has no step for (a stale or
     * damaged setting) falls back to the first.
     */
    private var speed = storedSpeed?.takeIf { it in PLAYBACK_SPEEDS } ?: PLAYBACK_SPEEDS.first()
    private var progressJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) startProgress() else stopProgress()
            publish()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val current = player ?: return
            when (playbackState) {
                Player.STATE_READY -> {
                    val known = current.duration
                    if (known != C.TIME_UNSET && known > 0L) durationMs = known
                    pendingFraction?.let { fraction ->
                        pendingFraction = null
                        if (durationMs > 0L) current.seekTo(positionAt(fraction, durationMs))
                    }
                }
                // Back to the start, paused, so the next tap plays it again from there
                Player.STATE_ENDED -> {
                    current.pause()
                    current.seekTo(0L)
                    publish()
                    attachmentId?.let(onEnded)
                    return
                }
                else -> Unit
            }
            publish()
        }

        override fun onPlayerError(error: PlaybackException) {
            // The code name only: the message can carry the data source's reason, never an id
            Logger.w(TAG, "Playback failed: ${error.errorCodeName}")
            stop()
            onFailure()
        }
    }

    /**
     * Plays [attachmentId], or pauses it when it is the one playing, or resumes it when it is the
     * one paused. Any other open player is closed first. [durationMs] is the descriptor's length,
     * shown until the player reports its own.
     */
    override fun toggle(attachmentId: String, kind: AttachmentKind, durationMs: Long?) {
        val current = player
        if (current != null && this.attachmentId == attachmentId && current.playbackState != Player.STATE_IDLE) {
            if (current.isPlaying) {
                current.pause()
            } else {
                if (current.playbackState == Player.STATE_ENDED) current.seekTo(0L)
                current.play()
            }
            return
        }
        open(attachmentId, kind, durationMs, startFraction = 0f)
    }

    /**
     * Moves [attachmentId] to [fraction] (0 to 1) of its length. The one that is open keeps playing
     * or staying paused as it was; any other is opened and plays from there, as the chat apps do.
     * [durationMs] is the descriptor's length, which a note that is not open yet is measured by.
     */
    override fun seekTo(attachmentId: String, kind: AttachmentKind, durationMs: Long?, fraction: Float) {
        val current = player
        if (current != null && this.attachmentId == attachmentId && current.playbackState != Player.STATE_IDLE) {
            val known = current.duration
            if (known != C.TIME_UNSET && known > 0L) {
                this.durationMs = known
                pendingFraction = null
                current.seekTo(positionAt(fraction, known))
            } else {
                // Not prepared yet: it lands when the player knows how long the note is
                pendingFraction = fraction.coerceIn(0f, 1f)
            }
            publish()
            return
        }
        open(attachmentId, kind, durationMs, startFraction = fraction)
    }

    /** Steps the speed 1x, 1.5x, 2x and back, on the open player and on every one opened after it, and reports it to be remembered. */
    override fun cycleSpeed() {
        speed = PLAYBACK_SPEEDS[(PLAYBACK_SPEEDS.indexOf(speed) + 1) % PLAYBACK_SPEEDS.size]
        player?.setPlaybackSpeed(speed)
        onSpeedChosen(speed)
        publish()
    }

    /** Short of the very end, so a release there plays out the last moment instead of ending and rewinding to the start. */
    private fun positionAt(fraction: Float, totalMs: Long): Long = (fraction.coerceIn(0f, 1f).toDouble() * totalMs).toLong().coerceAtMost((totalMs - 1L).coerceAtLeast(0L))

    private fun open(attachmentId: String, kind: AttachmentKind, durationMs: Long?, startFraction: Float) {
        stop()
        val opened = try {
            openPlayer(attachmentId, kind)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Player not opened: ${e.javaClass.simpleName}")
            onFailure()
            return
        }
        player = opened
        this.attachmentId = attachmentId
        this.durationMs = durationMs ?: 0L
        opened.addListener(listener)
        opened.setPlaybackSpeed(speed)
        pendingFraction = startFraction.takeIf { it > 0f }
        opened.prepare()
        opened.play()
        publish()
    }

    /** Closes the open player when it is [attachmentId]'s; one playing something else is left alone. */
    override fun stopIfOpen(attachmentId: String) {
        if (this.attachmentId == attachmentId) stop()
    }

    /** Closes the open player, if any, and clears the published state. */
    override fun stop() {
        stopProgress()
        pendingFraction = null
        val current = player ?: return
        player = null
        attachmentId = null
        current.removeListener(listener)
        closePlayer(current)
        onPlayback(null)
    }

    /**
     * Publishes the position every [progressIntervalMs] while the player plays. A player that
     * stopped playing on its own, the lock's release included, ends the loop with one last
     * publish, so the control shows it paused or gone.
     */
    private fun startProgress() {
        stopProgress()
        progressJob = scope.launch {
            while (isActive) {
                val current = player ?: break
                if (current.playbackState == Player.STATE_IDLE) {
                    // Released under us, or failed: nothing to drive any more
                    stop()
                    break
                }
                publish()
                if (!current.isPlaying) break
                delay(progressIntervalMs)
            }
        }
    }

    private fun stopProgress() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun publish() {
        val current = player ?: return
        val id = attachmentId ?: return
        onPlayback(
            PlaybackUi(
                attachmentId = id,
                isPlaying = current.isPlaying,
                positionMs = current.currentPosition.coerceAtLeast(0L),
                durationMs = durationMs,
                speed = speed,
            ),
        )
    }

    private companion object {
        const val TAG = "AttachmentPlayback"

        /** How often the position moves on screen while something plays. */
        const val PROGRESS_INTERVAL_MS = 250L

        val PLAYBACK_SPEEDS = listOf(1f, 1.5f, 2f)
    }
}
