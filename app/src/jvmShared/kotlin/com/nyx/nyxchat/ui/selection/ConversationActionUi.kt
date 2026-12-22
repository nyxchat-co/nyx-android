package com.nyx.nyxchat.ui.selection

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcons

/** The label of [this] in the selection bar and in the sheet of a single row. */
@StringRes
fun ConversationAction.labelRes(): Int = when (this) {
    ConversationAction.PIN -> R.string.conversation_action_pin
    ConversationAction.UNPIN -> R.string.conversation_action_unpin
    ConversationAction.MUTE -> R.string.chat_menu_action_mute
    ConversationAction.UNMUTE -> R.string.chat_menu_action_unmute
    ConversationAction.ARCHIVE -> R.string.conversation_action_archive
    ConversationAction.UNARCHIVE -> R.string.conversation_action_unarchive
    ConversationAction.MARK_READ -> R.string.conversation_action_mark_read
    ConversationAction.MARK_UNREAD -> R.string.conversation_action_mark_unread
    ConversationAction.HIDE -> R.string.chat_menu_action_hide
    ConversationAction.UNHIDE -> R.string.conversation_action_unhide
    ConversationAction.CLOSE_WHISTLE -> R.string.whistles_close_action
    ConversationAction.DELETE -> R.string.chat_menu_action_delete
}

/** The glyph of [this]. */
fun ConversationAction.icon(): NyxGlyph = when (this) {
    ConversationAction.PIN -> NyxIcons.Pin
    ConversationAction.UNPIN -> NyxIcons.PinnedOff
    ConversationAction.MUTE -> NyxIcons.VolumeOff
    ConversationAction.UNMUTE -> NyxIcons.Volume2
    ConversationAction.ARCHIVE -> NyxIcons.Archive
    ConversationAction.UNARCHIVE -> NyxIcons.ArchiveOff
    ConversationAction.MARK_READ -> NyxIcons.MessageCircleCheck
    ConversationAction.MARK_UNREAD -> NyxIcons.MessageCircleUnread
    ConversationAction.HIDE -> NyxIcons.EyeOff
    ConversationAction.UNHIDE -> NyxIcons.Eye
    ConversationAction.CLOSE_WHISTLE -> NyxIcons.CircleMinus
    ConversationAction.DELETE -> NyxIcons.Trash
}
