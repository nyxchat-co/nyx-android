package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingResult
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingStart
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingState
import com.nyx.nyxchat.domain.attachment.repository.VoiceRecordingRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** Follows the voice-note recording: idle, recording with the time so far, or ended by itself (`docs/protocols/attachments.md`, "On the device"). */
class ObserveVoiceRecordingUseCase @Inject constructor(
    private val recordings: VoiceRecordingRepository,
) : NoParamsSyncUseCase<Flow<VoiceRecordingState>> {
    override operator fun invoke(): Flow<VoiceRecordingState> = recordings.state
}

/** The mic was pressed: the recording starts, if the microphone opens and none is running. */
class StartVoiceRecordingUseCase @Inject constructor(
    private val recordings: VoiceRecordingRepository,
) : NoParamsUseCase<VoiceRecordingStart> {
    override suspend operator fun invoke(): VoiceRecordingStart = recordings.start()
}

/** The pause or the resume of a locked recording: the same note goes on, and the time paused is not in it. */
class SetVoiceRecordingPausedUseCase @Inject constructor(
    private val recordings: VoiceRecordingRepository,
) : UseCase<Boolean, Unit> {
    override suspend operator fun invoke(params: Boolean) = recordings.setPaused(params)
}

/**
 * The mic was let go, or the recording has to stop (the screen left the foreground, the note
 * reached its limit): the note becomes a draft the composer holds, or nothing when it was too
 * short or could not be prepared.
 */
class StopVoiceRecordingUseCase @Inject constructor(
    private val recordings: VoiceRecordingRepository,
) : NoParamsUseCase<VoiceRecordingResult> {
    override suspend operator fun invoke(): VoiceRecordingResult = recordings.stop()
}

/** The recording was slid away, or its screen is gone: it ends and nothing is kept. */
class DiscardVoiceRecordingUseCase @Inject constructor(
    private val recordings: VoiceRecordingRepository,
) : NoParamsSyncUseCase<Unit> {
    override operator fun invoke() = recordings.discard()
}
