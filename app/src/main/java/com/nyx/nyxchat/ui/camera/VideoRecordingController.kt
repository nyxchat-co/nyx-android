package com.nyx.nyxchat.ui.camera

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nyx.nyxchat.domain.attachment.MediaLimits

/** What the in-app camera captures: a photo, or a video when the conversation takes one. */
enum class CameraMode {
    PHOTO,
    VIDEO,
}

/** Where the in-app camera's video recording is (`docs/protocols/attachments.md`, "On the device"). */
@Immutable
sealed interface VideoRecordingState {
    /** Nothing records: the record control starts a recording. */
    data object Idle : VideoRecordingState

    /** The file is being made and the recorder started; the record control waits. */
    data object Starting : VideoRecordingState

    /** Recording, [elapsedMs] in; the record control stops it. */
    data class Recording(val elapsedMs: Long) : VideoRecordingState

    /** A stop was asked, by the control or the length limit, and the recorder is finishing the file. */
    data class Stopping(val elapsedMs: Long) : VideoRecordingState
}

/** What the screen does with the recorder after an event. */
enum class RecorderCommand {
    START,
    STOP,
    NONE,
}

/** How one recording ended, for the screen to hand on. */
sealed interface RecordingEnd {
    /** A usable recording under [sourceUri]: it joins the selection. */
    data class Recorded(val sourceUri: String) : RecordingEnd

    /** The recorder failed: what it left under [sourceUri], if anything, is deleted, and the screen says so. */
    data class Failed(val sourceUri: String?) : RecordingEnd

    /** The screen went while it recorded: what it left under [sourceUri] is deleted, and nothing is said. */
    data class Abandoned(val sourceUri: String) : RecordingEnd
}

/**
 * The in-app camera's video recording as a state machine (`docs/protocols/attachments.md`, "On the device";
 * the attachments protocol, the video row), apart from CameraX so that it is tested on its own:
 * [Idle][VideoRecordingState.Idle] → [Starting][VideoRecordingState.Starting] (the record
 * control; a file is made for it) → [Recording][VideoRecordingState.Recording] (the recorder
 * started; its progress moves the elapsed time) → [Stopping][VideoRecordingState.Stopping] (the
 * control again, or [limitMs] reached) → [Idle][VideoRecordingState.Idle] once the recorder has
 * finished the file, with the [RecordingEnd] the screen hands on.
 *
 * The recording stops at [limitMs], [RECORDING_LIMIT_MS] by default, so a clip the camera made is
 * never one the preparer refuses as too long. A recording that is running when the screen goes
 * ([onLeave]) is stopped and, once finished, [abandoned][RecordingEnd.Abandoned], so its file is
 * deleted. One running when the screen goes only because the activity is recreated for a
 * configuration change, a rotation, a fold or a resize ([onConfigurationChange]), is stopped and,
 * once finished, [recorded][RecordingEnd.Recorded], so it joins the selection as a stop would
 * have it. The state is Compose state, so the controls follow it.
 */
@Stable
class VideoRecordingController(
    val limitMs: Long = RECORDING_LIMIT_MS,
) {
    var state: VideoRecordingState by mutableStateOf(VideoRecordingState.Idle)
        private set

    /** The last recording failed; cleared when the next one starts. */
    var failed: Boolean by mutableStateOf(false)
        private set

    private var sourceUri: String? = null
    private var leaving = false
    private var keepOnLeave = false

    /** Whether a recording is under way: the mode switch, the flip and the close-as-cancel follow it. */
    val isActive: Boolean
        get() = state != VideoRecordingState.Idle

    /** The record control: from [Idle][VideoRecordingState.Idle] it starts, while recording it stops, and otherwise it waits. */
    fun onRecordClick(): RecorderCommand = when (val current = state) {
        VideoRecordingState.Idle -> {
            if (leaving) {
                RecorderCommand.NONE
            } else {
                failed = false
                state = VideoRecordingState.Starting
                RecorderCommand.START
            }
        }
        is VideoRecordingState.Recording -> {
            state = VideoRecordingState.Stopping(current.elapsedMs)
            RecorderCommand.STOP
        }
        VideoRecordingState.Starting, is VideoRecordingState.Stopping -> RecorderCommand.NONE
    }

    /**
     * The file for the recording that is [Starting][VideoRecordingState.Starting], by its source
     * URI, or null when none could be made (then it failed). Whether the recorder should start:
     * false too when the screen went meanwhile, and the file is the caller's to delete then.
     */
    fun onTarget(sourceUri: String?): Boolean {
        if (state != VideoRecordingState.Starting) return false
        if (sourceUri == null) {
            fail()
            return false
        }
        if (leaving) {
            state = VideoRecordingState.Idle
            return false
        }
        this.sourceUri = sourceUri
        return true
    }

    /** The recorder started writing. */
    fun onStarted() {
        if (state == VideoRecordingState.Starting) state = VideoRecordingState.Recording(0)
    }

    /**
     * The recorder has [recordedMs] of video. Returns whether it must stop now, because the
     * recording reached [limitMs]: the state is [Stopping][VideoRecordingState.Stopping] then.
     */
    fun onProgress(recordedMs: Long): Boolean {
        val current = state
        val elapsed = recordedMs.coerceIn(0, limitMs)
        return when (current) {
            VideoRecordingState.Starting, is VideoRecordingState.Recording -> {
                if (recordedMs >= limitMs) {
                    state = VideoRecordingState.Stopping(elapsed)
                    true
                } else {
                    state = VideoRecordingState.Recording(elapsed)
                    false
                }
            }
            is VideoRecordingState.Stopping -> {
                state = VideoRecordingState.Stopping(maxOf(current.elapsedMs, elapsed))
                false
            }
            VideoRecordingState.Idle -> false
        }
    }

    /**
     * The recorder finished the file, [usable] or not (a stop, the limit, the camera going away in
     * the background are usable; an encoder or a storage failure is not). Null when nothing was
     * recording.
     */
    fun onFinalized(usable: Boolean): RecordingEnd? {
        if (state == VideoRecordingState.Idle) return null
        val uri = sourceUri
        sourceUri = null
        return when {
            leaving && !keepOnLeave && uri != null -> {
                state = VideoRecordingState.Idle
                RecordingEnd.Abandoned(uri)
            }
            usable && uri != null -> {
                state = VideoRecordingState.Idle
                RecordingEnd.Recorded(uri)
            }
            else -> fail(uri)
        }
    }

    /**
     * The recorder refused to start: what it left is deleted and the screen says so, unless the
     * screen went meanwhile.
     */
    fun onStartFailed(): RecordingEnd? = onFinalized(usable = false)

    /** The screen goes: a recording under way is stopped, and abandoned once finished. */
    fun onLeave(): RecorderCommand {
        leaving = true
        return when (val current = state) {
            is VideoRecordingState.Recording -> {
                state = VideoRecordingState.Stopping(current.elapsedMs)
                RecorderCommand.STOP
            }
            else -> RecorderCommand.NONE
        }
    }

    /**
     * The screen goes because the activity is recreated for a configuration change: a recording
     * under way is stopped, and kept once finished when the file is usable, rather than abandoned.
     */
    fun onConfigurationChange(): RecorderCommand {
        keepOnLeave = true
        return onLeave()
    }

    private fun fail(uri: String? = null): RecordingEnd {
        state = VideoRecordingState.Idle
        failed = !leaving
        return if (leaving && uri != null) RecordingEnd.Abandoned(uri) else RecordingEnd.Failed(uri)
    }

    companion object {
        /**
         * The camera stops this far short of [MediaLimits.MAX_VIDEO_DURATION_MS]: the file's length
         * as a player reads it runs a frame or an audio packet past what the recorder counted, and
         * the preparer refuses anything over the limit.
         */
        const val STOP_MARGIN_MS = 1_000L

        /** Where the camera stops a recording: 14:59. */
        const val RECORDING_LIMIT_MS = MediaLimits.MAX_VIDEO_DURATION_MS - STOP_MARGIN_MS
    }
}
