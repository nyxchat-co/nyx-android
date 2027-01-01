package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.chat.ChatCallEntry
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.selection.icon
import com.nyx.nyxchat.ui.selection.labelRes
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.whistles.components.OrgLogo
import dev.chrisbanes.haze.HazeState

/**
 * Chat menu modal: the chat screen's own menu, and the sheet of a single row on the lists.
 *
 * A list caller passes [actions], the same [ConversationAction] list the selection bar offers for
 * that row, and gets [onConversationActionClick]; the chat screen passes neither and uses
 * [onActionClick] with its own entries.
 */
@Composable
fun ChatMenuModal(
    conversation: Conversation,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onActionClick: (ChatMenuAction) -> Unit = {},
    actions: List<ConversationAction>? = null,
    onConversationActionClick: (ConversationAction) -> Unit = {},
    // Optional HazeState for blur effects
    hazeState: HazeState? = null,
    /**
     * Closing a whistle, when the caller can do it. Null everywhere else, which is what keeps the
     * entry off the Chats tab and off a whistle that is already closed.
     */
    onCloseWhistleClick: (() -> Unit)? = null,
    /**
     * Leaving a group, when the caller can do it. Null everywhere else, which is what keeps the
     * entry off the Chats tab, off direct chats and whistles, and off a group we already left.
     */
    onLeaveGroupClick: (() -> Unit)? = null,
    /**
     * Searching this conversation, when the caller is the conversation itself. Null on the list
     * screens, which is what keeps the entry off a long-press menu.
     */
    onSearchClick: (() -> Unit)? = null,
    /**
     * Opening this conversation's media screen (media, links and files), when the caller is the
     * conversation itself. Null on the list screens, which is what keeps the entry off a
     * long-press menu.
     */
    onMediaClick: (() -> Unit)? = null,
    /**
     * Choosing this conversation's disappearing-messages timer, when the caller is the conversation
     * itself and the conversation can have one. Null on the list screens, on a whistle and on the
     * note to self.
     */
    onTimerClick: (() -> Unit)? = null,
    /**
     * Opening the contact sheet, when the caller is a direct chat with someone. Null on the list
     * screens, in a group, in a whistle and in the note to self.
     */
    onContactInfoClick: (() -> Unit)? = null,
    blocked: Boolean = false,
    onBlockClick: (() -> Unit)? = null,
    onReportClick: (() -> Unit)? = null,
    callEntry: ChatCallEntry = ChatCallEntry.Hidden,
    onCallClick: (CallMedia) -> Unit = {},
    /** Asking for a chat that does not work on this linked device yet. Null everywhere else. */
    onUseHereClick: (() -> Unit)? = null,
) {
    val modalHaze = rememberModalHaze(hazeState)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
        ),
    ) {
        SecureDialogWindow()
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            // Backdrop overlay - with blur effect applied to all background content
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .let { mod ->
                        if (modalHaze != null) {
                            mod.glassBlur(modalHaze)
                        } else {
                            mod
                        }
                    }
                    .background(NyxTheme.colors.scrim.copy(alpha = 0.25f))
                    .clickable { onDismiss() },
            )

            // Modal content container - positioned at bottom
            Column(
                modifier = modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = Dimensions.contentMaxWidth)
                    .fillMaxWidth()
                    .background(
                        NyxTheme.colors.sheetGlass,
                        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                // User info section
                UserInfoSection(
                    conversation = conversation,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                )

                Spacer(modifier = Modifier.height(12.dp))

                if (actions != null) {
                    // The list's actions for this row
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                        actions.forEach { action ->
                            ChatMenuItem(
                                label = stringResource(action.labelRes()),
                                icon = action.icon(),
                                onClick = { onConversationActionClick(action) },
                            )
                        }
                    }
                } else {
                    // Menu items (Mute or Unmute, Close whistle, Leave group, Delete)
                    MenuItemsList(
                        onActionClick = onActionClick,
                        isMuted = conversation.isMuted,
                        // Nothing arrives in a note, so there is nothing to silence
                        showMute = !conversation.isNoteToSelf,
                        onCloseWhistleClick = onCloseWhistleClick,
                        onLeaveGroupClick = onLeaveGroupClick,
                        onSearchClick = onSearchClick,
                        onMediaClick = onMediaClick,
                        onTimerClick = onTimerClick,
                        onContactInfoClick = onContactInfoClick,
                        blocked = blocked,
                        onBlockClick = onBlockClick,
                        onReportClick = onReportClick,
                        callEntry = callEntry,
                        onCallClick = onCallClick,
                        onUseHereClick = onUseHereClick,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

/**
 * User info section with avatar, name, and status line.
 * The avatar is smaller than the chat list's.
 * Handles both direct chats and group conversations.
 */
@Composable
private fun UserInfoSection(
    conversation: Conversation,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Avatar (smaller than the chat list's 48dp)
        // Handle both direct chats and groups like ChatItem does
        when (conversation.type) {
            ConversationType.DIRECT -> {
                val participant = conversation.getOtherParticipant()
                if (participant != null) {
                    AvatarImage(
                        name = conversation.displayName,
                        seed = conversation.id,
                        imageUrl = participant.avatarUrl,
                        avatar = conversation.avatarRef,
                        size = 36.dp,
                        cornerRadius = 12.dp, // Proportional to size
                        contentDescription = stringResource(R.string.content_desc_user_avatar, conversation.displayName),
                    )
                }
            }
            ConversationType.GROUP -> {
                AvatarImage(
                    name = conversation.displayName,
                    seed = conversation.id,
                    imageUrl = conversation.avatarUrl, // Groups can have custom images
                    avatar = conversation.avatarRef,
                    size = 36.dp,
                    cornerRadius = 12.dp, // Proportional to size
                    contentDescription = stringResource(R.string.content_desc_group_avatar),
                )
            }
            ConversationType.WHISTLE -> {
                // OrgLogo rather than AvatarImage, as in the chat list: it keeps the organisation's
                // logo out of Coil's disk cache and fetches it with the logo fetcher's limits.
                OrgLogo(
                    name = conversation.displayName,
                    logoUrl = conversation.avatarUrl,
                    size = 36.dp,
                    cornerRadius = 12.dp,
                )
            }
            ConversationType.NOTE_TO_SELF -> NoteToSelfAvatar(size = 36.dp, cornerRadius = 12.dp)
        }

        // Name and status
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = if (conversation.isNoteToSelf) stringResource(R.string.note_to_self_title) else conversation.displayName,
                fontFamily = BricolageGrotesque,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.content,
                letterSpacing = tracked((-0.8).sp),
            )

            // Status line. The design shows presence here. There is no presence signal yet, and the placeholder
            // read "Online" for everyone including people who have never been online, so the
            // slot carries the one piece of status this row actually knows: whether the
            // conversation is muted. Nothing is drawn when it is not.
            if (conversation.isMuted) {
                Text(
                    text = stringResource(R.string.chat_muted_label),
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.contentSecondary,
                )
            }
        }
    }
}

/**
 * Menu items list.
 *
 * The voice and video call entries come first when the chat can call, disabled with the reason under them while calls are refused. Search follows when given, then the media screen, the disappearing-messages timer and the contact sheet when given, then Mute or Unmute, named for what a tap will do, unless
 * [showMute] is off (the note to self). The menu opens from a conversation or
 * its row, so there is no Chat entry: tapping the row already opens it. Close whistle
 * and Leave group show only when their callback is given.
 *
 * Internal rather than private so a test can render the entries without the dialog window.
 */
@Composable
internal fun MenuItemsList(
    onActionClick: (ChatMenuAction) -> Unit,
    modifier: Modifier = Modifier,
    isMuted: Boolean = false,
    showMute: Boolean = true,
    onCloseWhistleClick: (() -> Unit)? = null,
    onLeaveGroupClick: (() -> Unit)? = null,
    onSearchClick: (() -> Unit)? = null,
    onMediaClick: (() -> Unit)? = null,
    onTimerClick: (() -> Unit)? = null,
    onContactInfoClick: (() -> Unit)? = null,
    blocked: Boolean = false,
    onBlockClick: (() -> Unit)? = null,
    onReportClick: (() -> Unit)? = null,
    callEntry: ChatCallEntry = ChatCallEntry.Hidden,
    onCallClick: (CallMedia) -> Unit = {},
    onUseHereClick: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        if (callEntry != ChatCallEntry.Hidden) {
            ChatMenuItem(
                label = stringResource(R.string.call_voice_call),
                icon = NyxIcons.Phone,
                onClick = { onCallClick(CallMedia.AUDIO) },
            )
            ChatMenuItem(
                label = stringResource(R.string.call_video_call),
                icon = NyxIcons.Video,
                onClick = { onCallClick(CallMedia.VIDEO) },
            )
        }

        // First on a chat this linked device cannot write in: it is what stands between the person and the rest
        onUseHereClick?.let { onUseHere ->
            ChatMenuItem(
                label = stringResource(R.string.linked_chat_use_here),
                icon = NyxIcons.DeviceLaptop,
                onClick = onUseHere,
            )
        }

        // Next: finding a message is the most common reason to open this menu from a chat
        onSearchClick?.let { onSearch ->
            ChatMenuItem(
                action = ChatMenuAction.SEARCH,
                icon = NyxIcons.Search,
                onClick = onSearch,
            )
        }

        onMediaClick?.let { onMedia ->
            ChatMenuItem(
                label = stringResource(R.string.chat_menu_action_media),
                icon = NyxIcons.Photo,
                onClick = onMedia,
            )
        }

        onTimerClick?.let { onTimer ->
            ChatMenuItem(
                label = stringResource(R.string.chat_menu_action_disappearing),
                icon = NyxIcons.Clock,
                onClick = onTimer,
            )
        }

        onContactInfoClick?.let { onContactInfo ->
            ChatMenuItem(
                label = stringResource(R.string.chat_menu_action_contact_info),
                icon = NyxIcons.InfoCircle,
                onClick = onContactInfo,
            )
        }

        onBlockClick?.let { onBlock ->
            ChatMenuItem(
                label = stringResource(if (blocked) R.string.chat_menu_unblock else R.string.chat_menu_block),
                icon = if (blocked) NyxIcons.UserCheck else NyxIcons.UserMinus,
                onClick = onBlock,
            )
        }

        onReportClick?.let { onReport ->
            ChatMenuItem(
                label = stringResource(R.string.chat_menu_report),
                icon = NyxIcons.AlertTriangle,
                onClick = onReport,
            )
        }

        if (showMute) {
            val muteAction = if (isMuted) ChatMenuAction.UNMUTE else ChatMenuAction.MUTE
            ChatMenuItem(
                action = muteAction,
                icon = if (isMuted) NyxIcons.Volume2 else NyxIcons.VolumeOff,
                onClick = { onActionClick(muteAction) },
            )
        }

        // Above Delete: closing ends the whistle but keeps the conversation readable, which is
        // the milder of the two and the one a source reaches for first.
        onCloseWhistleClick?.let { onClose ->
            ChatMenuItem(
                label = stringResource(R.string.whistles_close_action),
                icon = NyxIcons.CircleMinus,
                onClick = onClose,
            )
        }

        // Above Delete for the same reason: leaving keeps the group's history on the device.
        onLeaveGroupClick?.let { onLeave ->
            ChatMenuItem(
                label = stringResource(R.string.group_leave_action),
                icon = NyxIcons.Logout,
                onClick = onLeave,
            )
        }

        val menuActions = listOf(
            ChatMenuAction.DELETE to NyxIcons.Trash,
        )

        menuActions.forEach { (action, icon) ->
            ChatMenuItem(
                action = action,
                icon = icon,
                onClick = { onActionClick(action) },
            )
        }
    }
}
