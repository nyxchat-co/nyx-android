package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.MessageReaction
import com.nyx.nyxchat.ui.chat.components.ReactorLine
import com.nyx.nyxchat.ui.chat.components.ReactorsSheet
import com.nyx.nyxchat.ui.chat.reactions.MessageReactionsViewModel
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.NoteToSelfAvatar
import com.nyx.nyxchat.ui.components.sensitiveClipEntry
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.platform.systemConfirmsCopy
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.OrgLogo
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch

/** The image beside the title; the title names the conversation, so no image carries a spoken label. */
@Composable
internal fun ChatHeaderAvatar(
    uiState: ChatUiState,
    title: String,
    conversationId: String,
    size: Dp = Dimensions.avatarSizeChatHeader,
    cornerRadius: Dp = Dimensions.avatarCornerRadiusChatHeader,
) {
    if (uiState.isWhistle) {
        // OrgLogo rather than AvatarImage: it keeps the organisation's logo out of Coil's disk cache
        // and refuses anything but https.
        OrgLogo(
            name = title,
            logoUrl = uiState.headerLogoUrl,
            size = size,
            cornerRadius = cornerRadius,
            contentDescription = null,
        )
    } else if (uiState.isNoteToSelf) {
        NoteToSelfAvatar(
            size = size,
            cornerRadius = cornerRadius,
        )
    } else {
        AvatarImage(
            name = title,
            seed = conversationId,
            imageUrl = null,
            avatar = uiState.conversation?.avatarRef,
            size = size,
            cornerRadius = cornerRadius,
            contentDescription = null,
        )
    }
}

/** Puts text on the clipboard as sensitive, with a haptic tick and, where the system shows none, the [confirmation] notice. */
@Composable
internal fun rememberCopyToClipboard(): (text: String, confirmation: Int) -> Unit {
    val clipboard = LocalClipboard.current
    val haptics = LocalHapticFeedback.current
    val notifier = LocalInAppNotifier.current
    val scope = rememberCoroutineScope()
    return { text, confirmation ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            clipboard.setClipEntry(sensitiveClipEntry(text))
            if (!systemConfirmsCopy) {
                notifier.show(confirmation, NoticeTone.Success)
            }
        }
    }
}

/** Who reacted, in a group: named from the member table, and "You" for our own. */
@Composable
internal fun ReactorsSheetHost(
    uiState: ChatUiState,
    reactions: List<MessageReaction>,
    reactionsViewModel: MessageReactionsViewModel,
    hazeState: HazeState,
) {
    val messageId by reactionsViewModel.reactorsOf.collectAsStateWithLifecycle()
    if (messageId == null || !uiState.isGroup) return
    val youLabel = stringResource(R.string.chat_reply_to_you)
    val unknownLabel = stringResource(R.string.chat_unknown_user)
    val currentUserDid = uiState.currentUserDid
    val lines = remember(reactions, messageId, uiState.conversation, uiState.groupMembers, uiState.groupSenders, currentUserDid, youLabel, unknownLabel) {
        reactorsOf(reactions, messageId.orEmpty()).map { reaction ->
            val own = reaction.reactorDid == currentUserDid
            // Our own is taken back by a tap, where the chat takes it
            ReactorLine(if (own) youLabel else uiState.senderNameFor(reaction.reactorDid) ?: unknownLabel, reaction.emoji, own && uiState.takesActions)
        }
    }
    val tab by reactionsViewModel.reactorsTab.collectAsStateWithLifecycle()
    ReactorsSheet(
        lines = lines,
        initialTab = tab,
        onRemoveOwn = { emoji -> reactionsViewModel.react(messageId.orEmpty(), emoji) },
        onDismiss = reactionsViewModel::dismissReactors,
        hazeState = hazeState,
    )
}
