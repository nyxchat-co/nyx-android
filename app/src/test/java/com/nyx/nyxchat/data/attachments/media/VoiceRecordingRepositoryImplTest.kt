package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingFailure
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingResult
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingStart
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The recording port over the recorder and the drafts (`docs/protocols/attachments.md`, "On the device"): the
 * recorder's starts and states come through as the domain's, a stopped recording is finalised into
 * a draft, one too short is deleted unencrypted, a finalise that fails or meets the lock keeps
 * nothing, and a discard called before a start is done before that start.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceRecordingRepositoryImplTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val recorderState = MutableStateFlow<VoiceRecorderState>(VoiceRecorderState.Idle)
    private var startResult = RecordingStart.STARTED
    private var stopResult: VoiceRecording? = null
    private var finaliseResult: (VoiceRecording) -> VoiceDraftResult = { error("not finalised") }
    private val calls = mutableListOf<String>()
    private val finalised = mutableListOf<VoiceRecording>()

    /** Completed to let a discard of the recorder finish; complete already unless a test holds it. */
    private var discardGate = CompletableDeferred(Unit)

    private fun TestScope.repository() = VoiceRecordingRepositoryImpl(
        recorderState = recorderState,
        startRecorder = {
            calls += "start"
            startResult
        },
        stopRecorder = {
            calls += "stop"
            stopResult
        },
        discardRecorder = {
            discardGate.await()
            calls += "discard"
        },
        pauseRecorder = { calls += "pause" },
        resumeRecorder = { calls += "resume" },
        finalise = { recording ->
            finalised += recording
            finaliseResult(recording)
        },
        ioDispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun recording(durationMs: Long): VoiceRecording = VoiceRecording(File(folder.root, "note.m4a").apply { writeBytes(ByteArray(64)) }, durationMs, byteArrayOf(4, 80))

    private fun draft(durationMs: Long) = VoiceDraft("a.nyxb", File(folder.root, "a.nyxb"), ByteArray(32), 64, 64, ByteArray(32), durationMs, byteArrayOf(4, 80))

    @Test
    fun `should report the recorder's start and state in the domain's terms`() = runTest {
        val repository = repository()

        assertEquals(VoiceRecordingStart.STARTED, repository.start())
        startResult = RecordingStart.BUSY
        assertEquals(VoiceRecordingStart.BUSY, repository.start())
        startResult = RecordingStart.NO_MICROPHONE
        assertEquals(VoiceRecordingStart.NO_MICROPHONE, repository.start())
        startResult = RecordingStart.NO_ENCODER
        assertEquals(VoiceRecordingStart.NO_ENCODER, repository.start())

        recorderState.value = VoiceRecorderState.Recording(1_250)
        assertEquals(VoiceRecordingState.Recording(1_250), repository.state.first())
        recorderState.value = VoiceRecorderState.Recording(1_300, level = 0.4f)
        assertEquals(VoiceRecordingState.Recording(1_300, level = 0.4f), repository.state.first())
        recorderState.value = VoiceRecorderState.Paused(1_300)
        assertEquals(VoiceRecordingState.Paused(1_300), repository.state.first())
        recorderState.value = VoiceRecorderState.Ended(1_800_000)
        assertEquals(VoiceRecordingState.Ended(1_800_000), repository.state.first())
        recorderState.value = VoiceRecorderState.Idle
        assertEquals(VoiceRecordingState.Idle, repository.state.first())
    }

    @Test
    fun `should finalise a stopped recording into the draft it hands over`() = runTest {
        // Given
        val note = recording(durationMs = 4_200)
        val ready = draft(4_200)
        recorderState.value = VoiceRecorderState.Recording(4_200)
        stopResult = note
        finaliseResult = { VoiceDraftResult.Ready(ready) }

        // When
        val result = repository().stop()

        // Then
        assertTrue("$result", result is VoiceRecordingResult.Recorded)
        assertSame(ready, (result as VoiceRecordingResult.Recorded).draft)
        assertEquals(listOf(note), finalised)
    }

    @Test
    fun `should pause and resume the recorder, and finalise a note stopped while paused`() = runTest {
        val note = recording(durationMs = 4_200)
        val ready = draft(4_200)
        recorderState.value = VoiceRecorderState.Paused(4_200)
        stopResult = note
        finaliseResult = { VoiceDraftResult.Ready(ready) }
        val repository = repository()

        repository.setPaused(true)
        repository.setPaused(false)
        val result = repository.stop()

        assertEquals(listOf("pause", "resume", "stop"), calls)
        assertSame(ready, (result as VoiceRecordingResult.Recorded).draft)
    }

    @Test
    fun `should delete a recording under a second without encrypting it`() = runTest {
        val note = recording(durationMs = 640)
        recorderState.value = VoiceRecorderState.Recording(640)
        stopResult = note

        val result = repository().stop()

        assertEquals(VoiceRecordingResult.Failed(VoiceRecordingFailure.TOO_SHORT), result)
        assertFalse(note.file.exists())
        assertTrue(finalised.isEmpty())
    }

    @Test
    fun `should call a recording that left no file too short when it was short, and not prepared when it was not`() = runTest {
        val repository = repository()
        stopResult = null

        recorderState.value = VoiceRecorderState.Recording(0)
        assertEquals(VoiceRecordingResult.Failed(VoiceRecordingFailure.TOO_SHORT), repository.stop())

        recorderState.value = VoiceRecorderState.Ended(12_000)
        assertEquals(VoiceRecordingResult.Failed(VoiceRecordingFailure.NOT_PREPARED), repository.stop())
    }

    @Test
    fun `should stop nothing while the recorder is idle`() = runTest {
        assertEquals(VoiceRecordingResult.Failed(VoiceRecordingFailure.NOT_RECORDING), repository().stop())
        assertFalse("stop" in calls)
    }

    @Test
    fun `should keep nothing when the finalise fails or meets the lock`() = runTest {
        val repository = repository()
        recorderState.value = VoiceRecorderState.Recording(5_000)

        stopResult = recording(5_000)
        finaliseResult = { VoiceDraftResult.Failed(VoiceDraftFailure.GUARD) }
        assertEquals(VoiceRecordingResult.Failed(VoiceRecordingFailure.NOT_PREPARED), repository.stop())

        stopResult = recording(5_000)
        finaliseResult = { VoiceDraftResult.Failed(VoiceDraftFailure.STORAGE) }
        assertEquals(VoiceRecordingResult.Failed(VoiceRecordingFailure.NOT_PREPARED), repository.stop())

        stopResult = recording(5_000)
        finaliseResult = { VoiceDraftResult.Failed(VoiceDraftFailure.LOCKED) }
        assertEquals(VoiceRecordingResult.Failed(VoiceRecordingFailure.LOCKED), repository.stop())
    }

    @Test
    fun `should finish a discard before a start called after it`() = runTest {
        // Given - a discard that takes its time
        val repository = repository()
        discardGate = CompletableDeferred()

        // When - discarded, then pressed again at once
        repository.discard()
        val started = launch { repository.start() }
        advanceUntilIdle()

        // Then - the start waits for the discard
        assertEquals(emptyList<String>(), calls)
        discardGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("discard", "start"), calls)
        assertTrue(started.isCompleted)
    }
}
