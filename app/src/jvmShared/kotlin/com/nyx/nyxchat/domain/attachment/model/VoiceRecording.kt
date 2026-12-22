package com.nyx.nyxchat.domain.attachment.model

/** What starting a voice note's recording came to (`docs/protocols/attachments.md`, "On the device"). */
enum class VoiceRecordingStart {
    STARTED,

    /** A recording is running already: there is never more than one. */
    BUSY,

    /** No `RECORD_AUDIO` grant, or the microphone did not open or start (another app may hold it). */
    NO_MICROPHONE,

    /** The encoder or the recording's file did not start. */
    NO_ENCODER,
}

/** Where the voice-note recording is. */
sealed interface VoiceRecordingState {
    /** Nothing is being recorded. */
    data object Idle : VoiceRecordingState

    /** Recording, [elapsedMs] so far; [level] is the loudness of the last moment, 0 to 1. */
    data class Recording(val elapsedMs: Long, val level: Float = 0f) : VoiceRecordingState

    /** Paused after [elapsedMs]: nothing is heard or kept until it resumes. */
    data class Paused(val elapsedMs: Long) : VoiceRecordingState

    /**
     * Stopped by itself after [elapsedMs], at the 30-minute limit or because the microphone failed;
     * stopping it hands the note over as usual.
     */
    data class Ended(val elapsedMs: Long) : VoiceRecordingState
}

/** What stopping a recording came to. */
sealed interface VoiceRecordingResult {
    /** The note is encrypted and held as [draft], to be sent or discarded. */
    class Recorded(val draft: VoiceNoteDraft) : VoiceRecordingResult {
        override fun toString(): String = "Recorded($draft)"
    }

    /** No draft: nothing was kept. */
    data class Failed(val reason: VoiceRecordingFailure) : VoiceRecordingResult
}

/** Why a recording left no draft. */
enum class VoiceRecordingFailure {
    /** No recording was running. */
    NOT_RECORDING,

    /** Shorter than [VoiceRecordingLimits.MIN_DURATION_MS]: a tap rather than a hold. */
    TOO_SHORT,

    /** The note could not be finalised, checked or encrypted: "Couldn't prepare this item". */
    NOT_PREPARED,

    /** The app locked meanwhile; the lock screen covers it. */
    LOCKED,
}

/** How long a voice note may be. */
object VoiceRecordingLimits {
    /** A shorter recording is taken for a tap on the mic and kept as nothing. */
    const val MIN_DURATION_MS = 1_000L

    /** 30 minutes; the recording stops by itself there. */
    const val MAX_DURATION_MS = 1_800_000L
}
