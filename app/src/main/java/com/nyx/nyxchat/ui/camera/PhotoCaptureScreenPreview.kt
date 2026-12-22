package com.nyx.nyxchat.ui.camera

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

/** The photo mode over a dark stand-in for the preview, with both cameras available and a failed capture's reason. */
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO, heightDp = 640)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Composable
private fun PhotoCaptureControlsPreview() {
    MyApplicationTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            PhotoCaptureControls(
                canFlip = true,
                isCapturing = false,
                showCaptureFailed = true,
                onShutterClick = {},
                onFlipClick = {},
                onCloseClick = {},
            )
        }
    }
}

/** One camera only, mid-capture: no flip control, the shutter dimmed. */
@Preview(name = "Capturing", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Composable
private fun PhotoCaptureControlsCapturingPreview() {
    MyApplicationTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            PhotoCaptureControls(
                canFlip = false,
                isCapturing = true,
                showCaptureFailed = false,
                onShutterClick = {},
                onFlipClick = {},
                onCloseClick = {},
            )
        }
    }
}

/** The video mode before it records, the microphone refused: the switch, the record control and the without-sound line. */
@Preview(name = "Video Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO, heightDp = 640)
@Preview(name = "Video Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Preview(name = "Video RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Preview(name = "Video large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Composable
private fun PhotoCaptureControlsVideoPreview() {
    MyApplicationTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            PhotoCaptureControls(
                canFlip = true,
                isCapturing = false,
                showCaptureFailed = false,
                onShutterClick = {},
                onFlipClick = {},
                onCloseClick = {},
                mode = CameraMode.VIDEO,
                videoEnabled = true,
                recordsWithoutSound = true,
            )
        }
    }
}

/** A video recording, 2:07 in: the elapsed time in place of the switch, the stop square, no flip. */
@Preview(name = "Recording", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Preview(name = "Recording RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Preview(name = "Recording large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Composable
private fun PhotoCaptureControlsRecordingPreview() {
    MyApplicationTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            PhotoCaptureControls(
                canFlip = true,
                isCapturing = false,
                showCaptureFailed = false,
                onShutterClick = {},
                onFlipClick = {},
                onCloseClick = {},
                mode = CameraMode.VIDEO,
                videoEnabled = true,
                recordingState = VideoRecordingState.Recording(elapsedMs = 127_400),
            )
        }
    }
}

/** A recording that failed: the reason above the switch. */
@Preview(name = "Record failed", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES, heightDp = 640)
@Composable
private fun PhotoCaptureControlsRecordFailedPreview() {
    MyApplicationTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            PhotoCaptureControls(
                canFlip = false,
                isCapturing = false,
                showCaptureFailed = false,
                onShutterClick = {},
                onFlipClick = {},
                onCloseClick = {},
                mode = CameraMode.VIDEO,
                videoEnabled = true,
                showRecordFailed = true,
            )
        }
    }
}
