package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * The attach sheet (`docs/protocols/attachments.md`, "On the device"): the in-app camera, the Photo Picker and the document
 * picker, as three rows of the same sheet the chat menu uses.
 *
 * The sheet decides nothing about kinds itself: what each picker returns is read when it comes
 * back, and the camera hands its frame over in memory. An entry whose callback is null is
 * left out: a whistle thread offers the camera and the photos only while its organisation receives
 * images, and the files only while it receives files.
 */
@Composable
fun AttachSheet(
    onDismiss: () -> Unit,
    onCameraClick: (() -> Unit)?,
    onPhotosClick: (() -> Unit)?,
    onFilesClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.attachment_sheet_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        AttachSheetContent(
            onCameraClick = onCameraClick,
            onPhotosClick = onPhotosClick,
            onFilesClick = onFilesClick,
        )
    }
}

/**
 * The entries, without the sheet chrome — the previewable half; one with a null callback is left
 * out. The inset matches the chat menu's item list, so the two sheets line up.
 */
@Composable
fun AttachSheetContent(
    onCameraClick: (() -> Unit)?,
    onPhotosClick: (() -> Unit)?,
    onFilesClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.paddingSmall),
    ) {
        if (onCameraClick != null) {
            ChatMenuItem(
                label = stringResource(R.string.attachment_sheet_camera),
                icon = NyxIcons.Camera,
                onClick = onCameraClick,
            )
        }
        if (onPhotosClick != null) {
            ChatMenuItem(
                label = stringResource(R.string.attachment_sheet_photos),
                icon = NyxIcons.Photo,
                onClick = onPhotosClick,
            )
        }
        if (onFilesClick != null) {
            ChatMenuItem(
                label = stringResource(R.string.attachment_sheet_files),
                icon = NyxIcons.Paperclip,
                onClick = onFilesClick,
            )
        }
    }
}
