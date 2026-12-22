package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingFailure
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingLimits
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingResult
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingStart
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingState
import com.nyx.nyxchat.domain.attachment.repository.VoiceRecordingRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The recording port over [VoiceRecorder] and [VoiceDrafts] (`docs/protocols/attachments.md`, "On the device"): a
 * stopped recording is finalised into a draft at once, and its plaintext deleted whatever becomes
 * of it.
 *
 * - **Too short.** A recording under [VoiceRecordingLimits.MIN_DURATION_MS], or one with no sample
 *   at all, is a tap on the mic: its file is deleted without being encrypted.
 * - **Order.** [start], [stop] and [discard] hold one lock, taken in the order they are called;
 *   [discard] takes it before it returns when nothing holds it, so a press right after a cancel
 *   finds the old recording gone instead of the recorder busy.
 * - **The app lock** ends the recording through [VoiceRecorder.discard] and discards the drafts
 *   through [VoiceDrafts.discardAll] directly (`TransferLockCleanup`); a [stop] it overlaps comes to
 *   [VoiceRecordingFailure.LOCKED].
 *
 * Nothing about a recording but the failure's kind reaches a log.
 */
@Singleton
class VoiceRecordingRepositoryImpl internal constructor(
    private val recorderState: StateFlow<VoiceRecorderState>,
    private val startRecorder: suspend () -> RecordingStart,
    private val stopRecorder: suspend () -> VoiceRecording?,
    private val discardRecorder: suspend () -> Unit,
    private val pauseRecorder: suspend () -> Unit,
    private val resumeRecorder: suspend () -> Unit,
    private val finalise: suspend (VoiceRecording) -> VoiceDraftResult,
    private val ioDispatcher: CoroutineDispatcher,
) : VoiceRecordingRepository {

    @Inject
    constructor(
        recorder: VoiceRecorder,
        drafts: VoiceDrafts,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        recorderState = recorder.state,
        startRecorder = recorder::start,
        stopRecorder = recorder::stop,
        discardRecorder = recorder::discard,
        pauseRecorder = recorder::pause,
        resumeRecorder = recorder::resume,
        finalise = drafts::finalise,
        ioDispatcher = ioDispatcher,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val mutex = Mutex()

    override val state: Flow<VoiceRecordingState> = recorderState.map { state ->
        when (state) {
            VoiceRecorderState.Idle -> VoiceRecordingState.Idle
            is VoiceRecorderState.Recording -> VoiceRecordingState.Recording(state.elapsedMs, state.level)
            is VoiceRecorderState.Paused -> VoiceRecordingState.Paused(state.elapsedMs)
            is VoiceRecorderState.Ended -> VoiceRecordingState.Ended(state.elapsedMs)
        }
    }

    override suspend fun start(): VoiceRecordingStart = mutex.withLock {
        when (startRecorder()) {
            RecordingStart.STARTED -> VoiceRecordingStart.STARTED
            RecordingStart.BUSY -> VoiceRecordingStart.BUSY
            RecordingStart.NO_MICROPHONE -> VoiceRecordingStart.NO_MICROPHONE
            RecordingStart.NO_ENCODER -> VoiceRecordingStart.NO_ENCODER
        }
    }

    override suspend fun stop(): VoiceRecordingResult = mutex.withLock {
        val elapsedMs = when (val state = recorderState.value) {
            VoiceRecorderState.Idle -> return@withLock VoiceRecordingResult.Failed(VoiceRecordingFailure.NOT_RECORDING)
            is VoiceRecorderState.Recording -> state.elapsedMs
            is VoiceRecorderState.Paused -> state.elapsedMs
            is VoiceRecorderState.Ended -> state.elapsedMs
        }
        val recording = stopRecorder()
            ?: return@withLock VoiceRecordingResult.Failed(if (elapsedMs < VoiceRecordingLimits.MIN_DURATION_MS) VoiceRecordingFailure.TOO_SHORT else VoiceRecordingFailure.NOT_PREPARED)
        if (recording.durationMs < VoiceRecordingLimits.MIN_DURATION_MS) {
            withContext(NonCancellable + ioDispatcher) { recording.file.delete() }
            return@withLock VoiceRecordingResult.Failed(VoiceRecordingFailure.TOO_SHORT)
        }
        when (val finalised = finalise(recording)) {
            is VoiceDraftResult.Ready -> VoiceRecordingResult.Recorded(finalised.draft)
            is VoiceDraftResult.Failed -> {
                // The kind only
                Logger.w(TAG, "Voice note not kept: ${finalised.reason}")
                VoiceRecordingResult.Failed(if (finalised.reason == VoiceDraftFailure.LOCKED) VoiceRecordingFailure.LOCKED else VoiceRecordingFailure.NOT_PREPARED)
            }
        }
    }

    override suspend fun setPaused(paused: Boolean) = mutex.withLock { if (paused) pauseRecorder() else resumeRecorder() }

    override fun discard() {
        // Undispatched, so the lock is taken here when it is free, ahead of any later start
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            mutex.withLock { discardRecorder() }
        }
    }

    private companion object {
        const val TAG = "VoiceRecordings"
    }
}
