package com.nyx.nyxchat.ui.camera

import com.nyx.nyxchat.domain.attachment.MediaLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The in-app camera's video recording (`docs/protocols/attachments.md`, "On the device"): the record control
 * starts and stops, the elapsed time follows the recorder, the recording stops itself short of
 * 15 minutes, and each end hands the screen what to do with the file: keep it, or delete it,
 * saying so only when the recorder failed.
 */
class VideoRecordingControllerTest {

    /** A controller already recording under [URI], [elapsedMs] in. */
    private fun recording(elapsedMs: Long = 0, limitMs: Long = VideoRecordingController.RECORDING_LIMIT_MS) = VideoRecordingController(limitMs).apply {
        onRecordClick()
        onTarget(URI)
        onStarted()
        if (elapsedMs > 0) onProgress(elapsedMs)
    }

    @Test
    fun `should start from idle, then record once the recorder starts`() {
        val controller = VideoRecordingController()
        assertFalse(controller.isActive)

        assertEquals(RecorderCommand.START, controller.onRecordClick())
        assertEquals(VideoRecordingState.Starting, controller.state)
        assertTrue(controller.isActive)

        assertTrue(controller.onTarget(URI))
        controller.onStarted()
        assertEquals(VideoRecordingState.Recording(0), controller.state)
    }

    @Test
    fun `should follow the recorder's progress`() {
        val controller = recording()

        assertFalse(controller.onProgress(1_500))
        assertEquals(VideoRecordingState.Recording(1_500), controller.state)
        assertFalse(controller.onProgress(127_000))
        assertEquals(VideoRecordingState.Recording(127_000), controller.state)
    }

    @Test
    fun `should stop on the control and keep the finished file`() {
        val controller = recording(elapsedMs = 4_000)

        assertEquals(RecorderCommand.STOP, controller.onRecordClick())
        assertEquals(VideoRecordingState.Stopping(4_000), controller.state)

        // The recorder's last progress while it finishes, then the file
        assertFalse(controller.onProgress(4_100))
        assertEquals(VideoRecordingState.Stopping(4_100), controller.state)
        assertEquals(RecordingEnd.Recorded(URI), controller.onFinalized(usable = true))
        assertEquals(VideoRecordingState.Idle, controller.state)
        assertFalse(controller.failed)
    }

    @Test
    fun `should ignore the control while starting or stopping`() {
        val controller = VideoRecordingController()
        controller.onRecordClick()
        assertEquals(RecorderCommand.NONE, controller.onRecordClick())

        controller.onTarget(URI)
        controller.onStarted()
        controller.onRecordClick()
        assertEquals(RecorderCommand.NONE, controller.onRecordClick())
        assertTrue(controller.state is VideoRecordingState.Stopping)
    }

    @Test
    fun `should stop itself at the limit, short of 15 minutes, and keep the file`() {
        assertEquals(MediaLimits.MAX_VIDEO_DURATION_MS - 1_000, VideoRecordingController.RECORDING_LIMIT_MS)
        assertEquals(899_000L, VideoRecordingController.RECORDING_LIMIT_MS)
        val controller = recording(elapsedMs = 898_999)
        assertEquals(VideoRecordingState.Recording(898_999), controller.state)

        // When - the recorder reaches the limit
        assertTrue(controller.onProgress(899_000))

        // Then - stopping at the limit, never shown past it
        assertEquals(VideoRecordingState.Stopping(899_000), controller.state)
        assertFalse(controller.onProgress(899_400))
        assertEquals(VideoRecordingState.Stopping(899_000), controller.state)
        assertEquals(RecordingEnd.Recorded(URI), controller.onFinalized(usable = true))
    }

    @Test
    fun `should stop at its own limit`() {
        val controller = recording(limitMs = 3_000)

        assertFalse(controller.onProgress(2_999))
        assertTrue(controller.onProgress(3_000))
    }

    @Test
    fun `should fail when no file could be made, start nothing, and clear the failure on the next try`() {
        val controller = VideoRecordingController()
        controller.onRecordClick()

        assertFalse(controller.onTarget(null))
        assertEquals(VideoRecordingState.Idle, controller.state)
        assertTrue(controller.failed)

        assertEquals(RecorderCommand.START, controller.onRecordClick())
        assertFalse(controller.failed)
    }

    @Test
    fun `should fail a recording the recorder could not finish, handing its file to be deleted`() {
        val controller = recording(elapsedMs = 2_000)

        assertEquals(RecordingEnd.Failed(URI), controller.onFinalized(usable = false))
        assertEquals(VideoRecordingState.Idle, controller.state)
        assertTrue(controller.failed)
    }

    @Test
    fun `should fail a recording the recorder refused to start`() {
        val controller = VideoRecordingController()
        controller.onRecordClick()
        controller.onTarget(URI)

        assertEquals(RecordingEnd.Failed(URI), controller.onStartFailed())
        assertTrue(controller.failed)
        assertEquals(VideoRecordingState.Idle, controller.state)
    }

    @Test
    fun `should stop a recording when the screen goes and abandon its file, saying nothing`() {
        val controller = recording(elapsedMs = 6_000)

        assertEquals(RecorderCommand.STOP, controller.onLeave())
        assertEquals(VideoRecordingState.Stopping(6_000), controller.state)

        assertEquals(RecordingEnd.Abandoned(URI), controller.onFinalized(usable = true))
        assertFalse(controller.failed)
        assertEquals(VideoRecordingState.Idle, controller.state)
    }

    @Test
    fun `should stop a recording when a configuration change recreates the screen and keep its file`() {
        val controller = recording(elapsedMs = 40_000)

        assertEquals(RecorderCommand.STOP, controller.onConfigurationChange())
        assertEquals(VideoRecordingState.Stopping(40_000), controller.state)

        assertEquals(RecordingEnd.Recorded(URI), controller.onFinalized(usable = true))
        assertFalse(controller.failed)
        assertEquals(VideoRecordingState.Idle, controller.state)
    }

    @Test
    fun `should abandon a recording that fails after a configuration change, saying nothing`() {
        val controller = recording(elapsedMs = 40_000)
        controller.onConfigurationChange()

        assertEquals(RecordingEnd.Abandoned(URI), controller.onFinalized(usable = false))
        assertFalse(controller.failed)
    }

    @Test
    fun `should start nothing after a configuration change, the file made meanwhile being the caller's to delete`() {
        val controller = VideoRecordingController()
        assertEquals(RecorderCommand.START, controller.onRecordClick())

        assertEquals(RecorderCommand.NONE, controller.onConfigurationChange())

        assertFalse(controller.onTarget(URI))
        assertEquals(VideoRecordingState.Idle, controller.state)
        assertEquals(RecorderCommand.NONE, controller.onRecordClick())
    }

    @Test
    fun `should abandon a recording that fails after the screen went`() {
        val controller = recording(elapsedMs = 6_000)
        controller.onLeave()

        assertEquals(RecordingEnd.Abandoned(URI), controller.onFinalized(usable = false))
        assertFalse(controller.failed)
    }

    @Test
    fun `should start nothing once the screen went, the file made meanwhile being the caller's to delete`() {
        val controller = VideoRecordingController()
        controller.onRecordClick()
        assertEquals(RecorderCommand.NONE, controller.onLeave())

        assertFalse(controller.onTarget(URI))
        assertEquals(VideoRecordingState.Idle, controller.state)
        assertFalse(controller.failed)
        assertEquals(RecorderCommand.NONE, controller.onRecordClick())
    }

    @Test
    fun `should hand on nothing for a recorder event while idle`() {
        val controller = VideoRecordingController()

        assertNull(controller.onFinalized(usable = true))
        assertFalse(controller.onProgress(5_000))
        assertEquals(VideoRecordingState.Idle, controller.state)
        assertEquals(RecorderCommand.NONE, controller.onLeave())
    }

    private companion object {
        const val URI = "file:///data/user/0/com.nyx.nyxchat/no_backup/tmp/1.mp4"
    }
}
