package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.ui.attachmentviewer.ViewerMenuUi
import com.nyx.nyxchat.ui.chat.AttachMenuUi
import com.nyx.nyxchat.ui.chat.ChatCallEntry
import com.nyx.nyxchat.ui.chat.ChatMenuUi
import com.nyx.nyxchat.ui.chat.SystemLineText
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.currentLocale
import kotlinx.coroutines.flow.first

private val ChatMenuWidth = 284.dp
private val AttachMenuWidth = 200.dp

/** The chat's menu under its More button at [place]. The search is in it where the header has none ([alone]). */
@Composable
internal fun WindowChatMenu(ui: ChatMenuUi, alone: Boolean, place: LayoutCoordinates?) {
    AnchoredMenu(stringResource(R.string.chat_more_options), place, ChatMenuWidth, fromStart = false, onDismiss = ui.onDismiss) {
        @Composable
        fun item(icon: NyxGlyph, text: Int, onClick: (() -> Unit)?) {
            if (onClick != null) WindowMenuItem(icon, stringResource(text), onClick)
        }

        if (ui.callEntry != ChatCallEntry.Hidden && !ui.headerCalls) {
            item(NyxIcons.Phone, R.string.call_voice_call) { ui.onCall(CallMedia.AUDIO) }
            item(NyxIcons.Video, R.string.call_video_call) { ui.onCall(CallMedia.VIDEO) }
        }
        item(NyxIcons.DeviceLaptop, R.string.linked_chat_use_here, ui.onUseHere)
        if (alone) item(NyxIcons.Search, R.string.chat_menu_action_search, ui.onSearch)
        item(NyxIcons.Photo, R.string.chat_menu_action_media, ui.onMedia)
        ui.onTimer?.let { onTimer ->
            WindowMenuItem(
                icon = NyxIcons.Clock,
                text = stringResource(R.string.chat_menu_action_disappearing),
                onClick = onTimer,
                value = if (ui.timerSecs == 0) stringResource(R.string.chat_timer_option_off) else SystemLineText.duration(currentLocale(), ui.timerSecs),
            )
        }
        item(NyxIcons.InfoCircle, R.string.chat_menu_action_contact_info, ui.onContactInfo)
        // Nothing arrives in a note, so there is nothing to silence
        if (!ui.conversation.isNoteToSelf) {
            val muted = ui.conversation.isMuted
            item(if (muted) NyxIcons.Volume2 else NyxIcons.VolumeOff, if (muted) R.string.chat_menu_action_unmute else R.string.chat_menu_action_mute) {
                ui.onAction(if (muted) ChatMenuAction.UNMUTE else ChatMenuAction.MUTE)
            }
        }
        WindowMenuDivider()
        val blocked = ui.conversation.blocked
        item(if (blocked) NyxIcons.UserCheck else NyxIcons.UserMinus, if (blocked) R.string.chat_menu_unblock else R.string.chat_menu_block, ui.onBlock)
        item(NyxIcons.AlertTriangle, R.string.chat_menu_report, ui.onReport)
        item(NyxIcons.CircleMinus, R.string.whistles_close_action, ui.onCloseWhistle)
        item(NyxIcons.Logout, R.string.group_leave_action, ui.onLeaveGroup)
        WindowMenuItem(NyxIcons.Trash, stringResource(R.string.chat_menu_action_delete), { ui.onAction(ChatMenuAction.DELETE) }, destructive = true)
    }
}

/** The menu of the viewer's More button at [place]; Save and Forward stand in the header itself. */
@Composable
internal fun WindowViewerMenu(menu: ViewerMenuUi, place: LayoutCoordinates?) {
    AnchoredMenu(stringResource(R.string.chat_more_options), place, AttachMenuWidth, fromStart = false, onDismiss = menu.onDismiss) {
        @Composable
        fun item(icon: NyxGlyph, text: Int, onClick: (() -> Unit)?) {
            if (onClick != null) WindowMenuItem(icon, stringResource(text), onClick)
        }

        val actions = menu.actions
        item(NyxIcons.ArrowBackUp, R.string.chat_reply_action, actions.onReply.takeIf { menu.message.canReply })
        item(NyxIcons.MessageCircle, R.string.attachment_viewer_show_in_chat, actions.onShowInChat)
        item(NyxIcons.Photo, R.string.chat_menu_action_media, actions.onAllMedia)
        item(NyxIcons.InfoCircle, R.string.attachment_viewer_info, actions.onInfo)
        if (menu.message.canDelete) {
            WindowMenuDivider()
            WindowMenuItem(NyxIcons.Trash, stringResource(R.string.chat_menu_action_delete), actions.onDelete, destructive = true)
        }
    }
}

/** What to attach, over the composer's button at [place]. */
@Composable
internal fun WindowAttachMenu(ui: AttachMenuUi, place: LayoutCoordinates?) {
    AnchoredMenu(stringResource(R.string.attachment_sheet_title), place, AttachMenuWidth, fromStart = true, onDismiss = ui.onDismiss) {
        @Composable
        fun item(icon: NyxGlyph, text: Int, onClick: (() -> Unit)?) {
            if (onClick != null) WindowMenuItem(icon, stringResource(text), onClick)
        }

        item(NyxIcons.Camera, R.string.attachment_sheet_camera, ui.onCamera)
        item(NyxIcons.Photo, R.string.attachment_sheet_photos, ui.onPhotos)
        item(NyxIcons.Paperclip, R.string.attachment_sheet_files, ui.onFiles)
    }
}

/**
 * A menu that is up while this is composed, at the button at [place]. [onDismiss] is called once it closes, and at once
 * when the button is not there.
 */
@Composable
private fun AnchoredMenu(
    label: String,
    place: LayoutCoordinates?,
    width: Dp,
    fromStart: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val window = LocalWindowMenu.current
    val dismiss by rememberUpdatedState(onDismiss)
    val entries by rememberUpdatedState(content)
    LaunchedEffect(window) {
        val bounds = place?.takeIf { it.isAttached }?.boundsInRoot()
        if (bounds != null) {
            window.show(label, MenuAnchor(bounds, ButtonCorner), width, at = bounds.topLeft.takeIf { fromStart }) { entries() }
            snapshotFlow { window.open }.first { it == null }
        }
        dismiss()
    }
    DisposableEffect(window) { onDispose { window.close() } }
}
