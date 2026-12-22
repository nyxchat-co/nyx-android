package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingResult
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingStart
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingState
import kotlinx.coroutines.flow.Flow

/**
 * The composer's voice-note recording (`docs/protocols/attachments.md`, "On the device"): one recording at a time,
 * from the microphone into a file that has no clock time and no metadata, finalised and encrypted
 * into a draft as soon as it stops.
 *
 * [start], [stop] and [discard] take effect in the order they are called. The app lock ends a
 * recording under way and discards every draft without going through here.
 */
interface VoiceRecordingRepository {
    /** Idle, recording with the time so far, paused, or ended by itself and waiting for [stop]. */
    val state: Flow<VoiceRecordingState>

    /** Opens the microphone and starts recording. Needs the `RECORD_AUDIO` grant. */
    suspend fun start(): VoiceRecordingStart

    /**
     * Stops the recording, or takes the one that ended by itself, and turns it into a draft: the note
     * is finalised, checked and encrypted at once, and its plaintext deleted. A recording shorter
     * than `VoiceRecordingLimits.MIN_DURATION_MS` is deleted instead.
     */
    suspend fun stop(): VoiceRecordingResult

    /** Pauses the recording under way, or resumes a paused one into the same note; the time paused is not counted. */
    suspend fun setPaused(paused: Boolean)

    /**
     * Ends the recording under way, if any, and deletes it. Not suspending, so a holder that goes
     * away (a cleared screen) can call it; a [start] called after it waits for it.
     */
    fun discard()
}
