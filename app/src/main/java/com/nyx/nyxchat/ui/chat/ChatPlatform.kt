package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nyx.nyxchat.ui.camera.PhotoCaptureScreen
import com.nyx.nyxchat.ui.mediaeditor.MediaEditorScreen

internal const val canCapturePhotos = true

internal const val canEditPhotos = true

internal const val canPlayVideo = true

/** A video plays while it downloads: the player reads the file as it grows. */
internal const val canPlayVideoWhileDownloading = true

/** A tap on the viewer's progress bar moves a video there: the phone has its own player controls. */
internal const val canSeekVideo = false

internal const val canChangeVoiceSpeed = true

/** The screens that cover the chat while a photo is taken or edited. */
@Composable
internal fun ChatCoverScreens(uiState: ChatUiState, viewModel: ChatViewModel) {
    // The editor's result takes the original's place in the selection above the composer
    uiState.editingPhoto?.let { sourceUri ->
        MediaEditorScreen(
            sourceUri = sourceUri,
            onEdited = viewModel::onPhotoEdited,
            onClose = viewModel::onEditPhotoClosed,
            modifier = Modifier.fillMaxSize(),
        )
    }

    if (uiState.showCamera) {
        PhotoCaptureScreen(
            onCaptured = viewModel::onPhotoCaptured,
            onClose = viewModel::onCameraClosed,
            modifier = Modifier.fillMaxSize(),
            videoEnabled = uiState.offersVideo,
            newVideoTarget = viewModel::newCameraVideo,
            onVideoRecorded = viewModel::onCameraVideoRecorded,
            onVideoDiscarded = viewModel::onCameraVideoDiscarded,
        )
    }
}

/** Whether a long press on Send can pick a time: Android arms an alarm that sends the message, and the desktop has none. */
internal const val canScheduleSend = true

/** Whether a note to self can carry a reminder: Android arms an alarm that rings, and the desktop has none. */
internal const val canRemind = true
