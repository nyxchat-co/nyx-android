package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.domain.attachment.model.VideoSupport

internal const val canCapturePhotos = false

internal const val canEditPhotos = false

/** A video plays where the system has an H.264 decoder; without one its bubble offers its poster and its export, and no player. */
internal val canPlayVideo: Boolean get() = VideoSupport.state.value.canPlay

/** A video plays from a whole file only: the desktop player reads the file through its cipher and needs its index. */
internal const val canPlayVideoWhileDownloading = false

/** A click on the viewer's progress bar moves a video there, and Space, the arrow keys and M drive it. */
internal const val canSeekVideo = true

/** A voice note plays at its own rate: the desktop player does not stretch time. */
internal const val canChangeVoiceSpeed = false

/** The desktop has no camera and no photo editor: nothing covers the chat. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun ChatCoverScreens(uiState: ChatUiState, viewModel: ChatViewModel) = Unit

/** Whether a long press on Send can pick a time: the app sends the message at it while it runs, and at the next unlock when it came due while the app was closed. */
internal const val canScheduleSend = true

/** Whether a note to self can carry a reminder: it rings while the app runs, and at the next start when it came due while the app was closed. */
internal const val canRemind = true
