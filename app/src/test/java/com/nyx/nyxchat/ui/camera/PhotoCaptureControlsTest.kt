package com.nyx.nyxchat.ui.camera

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.isDisabled
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The in-app camera's controls in video mode (`docs/protocols/attachments.md`, "On the device"): the
 * photo/video switch only where videos are offered, read as tabs; the record control that becomes
 * a stop control while recording, waiting while the recorder starts or finishes; the elapsed time
 * read as "Recording, m:ss" in whole seconds; and the line that says a video records without sound.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PhotoCaptureControlsTest {

    private fun host(
        mode: CameraMode = CameraMode.VIDEO,
        videoEnabled: Boolean = true,
        recordingState: VideoRecordingState = VideoRecordingState.Idle,
        showRecordFailed: Boolean = false,
        recordsWithoutSound: Boolean = false,
        onModeChange: (CameraMode) -> Unit = {},
        onRecordClick: () -> Unit = {},
        onAllowMicrophoneClick: () -> Unit = {},
    ) = ComposeSemanticsHost {
        MyApplicationTheme {
            PhotoCaptureControls(
                canFlip = true,
                isCapturing = false,
                showCaptureFailed = false,
                onShutterClick = {},
                onFlipClick = {},
                onCloseClick = {},
                mode = mode,
                videoEnabled = videoEnabled,
                recordingState = recordingState,
                showRecordFailed = showRecordFailed,
                recordsWithoutSound = recordsWithoutSound,
                onModeChange = onModeChange,
                onRecordClick = onRecordClick,
                onAllowMicrophoneClick = onAllowMicrophoneClick,
            )
        }
    }

    @Test
    fun `should offer no video mode where videos are not offered`() {
        host(mode = CameraMode.PHOTO, videoEnabled = false).use { host ->
            assertFalse(host.hasText("Video"))
            assertFalse(host.hasText("Photo"))
            host.nodeWithContentDescription("Take photo")
        }
    }

    @Test
    fun `should switch modes by tabs that say which is selected`() {
        val chosen = mutableListOf<CameraMode>()
        host(mode = CameraMode.PHOTO, onModeChange = { chosen += it }).use { host ->
            val photo = host.nodeWithText("Photo")
            val video = host.nodeWithText("Video")

            assertEquals(true, photo.config.getOrNull(SemanticsProperties.Selected))
            assertEquals(false, video.config.getOrNull(SemanticsProperties.Selected))
            host.click(video)
            assertEquals(listOf(CameraMode.VIDEO), chosen)
        }
    }

    @Test
    fun `should start recording from the record control`() {
        var clicks = 0
        host(onRecordClick = { clicks++ }).use { host ->
            val record = host.nodeWithContentDescription("Start recording")

            assertFalse(record.isDisabled)
            host.click(record)
            assertEquals(1, clicks)
            host.nodeWithContentDescription("Switch camera")
        }
    }

    @Test
    fun `should stop from the same control while recording, show the time in whole seconds and hide the switch and the flip`() {
        var clicks = 0
        host(recordingState = VideoRecordingState.Recording(127_900), onRecordClick = { clicks++ }).use { host ->
            host.nodeWithContentDescription("Recording, 2:07")
            assertFalse(host.hasText("Photo"))
            assertFalse(host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Switch camera") == true })

            host.click(host.nodeWithContentDescription("Stop recording"))
            assertEquals(1, clicks)
        }
    }

    @Test
    fun `should wait while the recorder starts or finishes`() {
        host(recordingState = VideoRecordingState.Starting).use { host ->
            assertTrue(host.nodeWithContentDescription("Start recording").isDisabled)
        }
        host(recordingState = VideoRecordingState.Stopping(899_000)).use { host ->
            assertTrue(host.nodeWithContentDescription("Stop recording").isDisabled)
            host.nodeWithContentDescription("Recording, 14:59")
        }
    }

    @Test
    fun `should say a video records without sound, with a way to allow the microphone`() {
        var asked = 0
        host(recordsWithoutSound = true, onAllowMicrophoneClick = { asked++ }).use { host ->
            assertTrue(host.hasText("Recording without sound"))
            host.click(host.nodeWithText("Allow microphone"))
            assertEquals(1, asked)
        }
    }

    @Test
    fun `should say a recording failed`() {
        host(showRecordFailed = true).use { host ->
            assertTrue(host.hasText("Couldn't record the video"))
        }
    }
}
