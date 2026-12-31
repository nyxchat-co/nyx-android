package com.nyx.nyxchat.ui.attachmentviewer

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.PlaybackUi

/**
 * What a window draws around the pictures of the viewer in place of the phone's; null on the phone.
 *
 * @param sides the room kept beside the pictures, for [arrows]
 * @param barWidth the widest the row of reactions gets
 * @param corner how round a picture is
 * @param refused the notice over a view-once item that stays closed here
 */
internal class ViewerLook(
    val sides: Dp,
    val barWidth: Dp,
    val corner: Dp,
    val header: @Composable (ViewerHeaderUi) -> Unit,
    val arrows: @Composable BoxScope.(page: Int, count: Int, onPage: (Int) -> Unit) -> Unit,
    val strip: @Composable (items: List<AttachmentUi>, page: Int, onPage: (Int) -> Unit) -> Unit,
    val videoControls: @Composable (ViewerVideoUi, Modifier) -> Unit,
    val refused: @Composable (onDismiss: () -> Unit) -> Unit,
)

internal val LocalViewerLook = staticCompositionLocalOf<ViewerLook?> { null }

/** What a window's header shows and does; an action that is null is not offered. */
internal class ViewerHeaderUi(
    val title: String,
    val subtitle: String?,
    val subtitleDescription: String?,
    val onClose: () -> Unit,
    val onSave: (() -> Unit)?,
    val onForward: (() -> Unit)?,
    val onMore: (() -> Unit)?,
    /** The menu under More while it is up. */
    val menu: ViewerMenuUi?,
)

internal class ViewerMenuUi(val message: ViewerMessage, val actions: ViewerActions, val onDismiss: () -> Unit)

/** What the controls of the video on screen show and do. */
internal class ViewerVideoUi(
    val playback: PlaybackUi?,
    val durationMs: Long,
    val muted: Boolean,
    val onTogglePlayback: () -> Unit,
    val onSeek: (Float) -> Unit,
    val onToggleMute: () -> Unit,
)
