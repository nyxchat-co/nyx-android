package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.ui.chat.components.MessageItemDefaults
import com.nyx.nyxchat.ui.chat.components.textBubbleMaxWidth
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.components.GlassHaze
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.theme.ChatMessageBody
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxColors
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The measures of an open chat, and what is drawn differently from the phone's. The defaults are the phone's.
 *
 * @param gutter the room between a bubble and the edge of the list
 * @param textBubbleMax the widest a text bubble grows in a row of the given width
 * @param metaStyle the time and the marks of a message; null for the theme's small text
 * @param metaAlpha the strength of the time, the marks and the name over a bubble
 * @param surface the fill of the other person's bubbles, the lines about the chat and the composer; null for the phone's bubble fill and glass
 * @param linesInPills a line about the chat stands in a pill of its own width
 * @param headerStart the room kept free at the start of a header, for window buttons that lie over it
 * @param searchHeader holds the whole search, so the composer stays; without it the arrows take the place of the composer
 * @param listEndsAtComposer the messages end above the composer instead of scrolling behind it
 * @param selectionHeader holds the whole selection, its actions included; without it they stand in a panel where the composer is
 * @param checkedEdit the bar of a message being edited carries the quote's mark, and a check saves the edit
 * @param chatMenu the menu of the chat, in place of the phone's sheet
 * @param attachMenu the choice of what to attach, in place of the phone's sheet
 * @param attachButton goes on the composer's attach button, so [attachMenu] knows where to stand
 * @param messageFrame holds one message and gives it a menu of its own, which is null while it has none; [content] opens that
 *   menu with [onMenu] on a press of the secondary button
 * @param ground takes the wallpaper as the lowest layer of what glass among the messages blurs; null where none stands there
 * @param messageList goes on the list of messages, so a look can lead the keyboard into it
 * @param belowList goes on what stands under the messages
 * @param marksOnOwnSide the selection mark of our own message stands at the end of its row, on the side of its bubble
 * @param liveGroupStrip what stands under the header while a call of the group is on, in place of the strip that joins it
 * @param sendWindow holds what waits to be sent, with its caption, in place of the strip over the composer
 * @param dropHint is told the chat's name, to say where files dragged over the window would go
 * @param recording what a voice recording shows in the composer, in place of the phone's own row
 */
@Immutable
internal class ChatLook(
    val gutter: Dp = Dimensions.contentPaddingHorizontal,
    val textBubbleMax: (Dp) -> Dp = ::textBubbleMaxWidth,
    val bubblePadding: PaddingValues = PaddingValues(Dimensions.messageBubblePadding),
    val body: TextStyle = ChatMessageBody,
    val metaStyle: TextStyle? = null,
    val metaAlpha: Float = MessageItemDefaults.META_ALPHA,
    val surface: ((NyxColors) -> Color)? = null,
    val linesInPills: Boolean = false,
    val composerPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 15.dp),
    val headerStart: Dp = 0.dp,
    val listEndsAtComposer: Boolean = false,
    val header: (@Composable (ChatHeaderUi) -> Unit)? = null,
    val searchHeader: (@Composable (ChatSearchUi) -> Unit)? = null,
    val selectionHeader: (@Composable (ChatSelectionUi) -> Unit)? = null,
    val checkedEdit: Boolean = false,
    val chatMenu: (@Composable (ChatMenuUi) -> Unit)? = null,
    val attachMenu: (@Composable (AttachMenuUi) -> Unit)? = null,
    val attachButton: Modifier = Modifier,
    val messageFrame: (@Composable (menu: (() -> MessageMenuUi?)?, own: Boolean, content: @Composable (onMenu: (() -> Unit)?) -> Unit) -> Unit)? = null,
    val ground: GlassHaze? = null,
    val messageList: Modifier = Modifier,
    val belowList: Modifier = Modifier,
    val marksOnOwnSide: Boolean = false,
    val liveGroupStrip: (@Composable (Modifier) -> Unit)? = null,
    val sendWindow: (@Composable (SendUi) -> Unit)? = null,
    val dropHint: (@Composable (chat: String) -> Unit)? = null,
    val recording: (@Composable RowScope.(RecordingUi) -> Unit)? = null,
)

/**
 * A voice recording under way in the composer.
 *
 * @property levels how loud it has been so far, oldest first
 * @property locked it goes on by itself; until then the mic is held
 * @property slide how far the held mic has been slid towards cancelling, from 0 to 1
 */
internal class RecordingUi(val elapsedMs: Long, val levels: List<Int>, val locked: Boolean, val slide: Float, val onDiscard: () -> Unit)

internal val LocalChatLook = staticCompositionLocalOf { ChatLook() }

/** Goes on the bubble of a message, so [ChatLook.messageFrame] knows where it stands. */
internal val LocalBubbleModifier = compositionLocalOf<Modifier> { Modifier }

/** The solid fill of what stands over the wallpaper. */
@Composable
internal fun chatSurface(): Color = NyxTheme.colors.let { LocalChatLook.current.surface?.invoke(it) ?: MessageItemDefaults.otherBubbleFill(it) }

/** The composer and the bars around it: glass, or the look's solid surface with a hairline. */
@Composable
internal fun Modifier.composerFill(shape: Shape): Modifier = if (LocalChatLook.current.surface == null) glassFill(shape) else surfaceFill(shape)

/** The solid fill of a date between the messages, with a hairline where the look's surface may be close to the background. */
@Composable
internal fun Modifier.dateFill(shape: Shape): Modifier = if (LocalChatLook.current.surface == null) background(chatSurface(), shape) else surfaceFill(shape)

@Composable
private fun Modifier.surfaceFill(shape: Shape): Modifier = background(chatSurface(), shape)
    .border(Dimensions.borderWidthThin, NyxTheme.colors.content.copy(alpha = MessageItemDefaults.OTHER_BUBBLE_BORDER_ALPHA), shape)

/** What a header of a chat shows and does. [onCall] is null where the header offers no call. */
internal class ChatHeaderUi(
    val title: String,
    val subtitle: String?,
    val avatar: @Composable (size: Dp, corner: Dp) -> Unit,
    val isGroup: Boolean,
    val isMuted: Boolean,
    val isMailbox: Boolean,
    val onBack: () -> Unit,
    val onOpenMembers: () -> Unit,
    val onSearch: () -> Unit,
    val onMore: () -> Unit,
    val onCall: ((CallMedia) -> Unit)?,
)

/** Whether the header has the call buttons; where it has not, the chat's menu offers the calls. */
internal fun headerOffersCall(isGroup: Boolean, entry: ChatCallEntry): Boolean = !isGroup && entry.isCallable()

/** The search inside a chat: [position] of [total] matches; Older goes up the chat, Newer down. */
internal class ChatSearchUi(
    val query: String,
    val position: Int,
    val total: Int,
    val noResults: Boolean,
    val canGoOlder: Boolean,
    val canGoNewer: Boolean,
    val onQueryChange: (String) -> Unit,
    val onOlder: () -> Unit,
    val onNewer: () -> Unit,
    val onClose: () -> Unit,
)

/** What the menu of one message offers. [onReply] and [reactions] are null where the message takes none. */
internal class MessageMenuUi(
    val reactions: ReactionChoicesUi?,
    val onReply: (() -> Unit)?,
    val actions: List<MessageAction>,
    val onAction: (MessageAction) -> Unit,
    val onSelect: () -> Unit,
)

/** The quick reactions of a message: [held] is ours, and [onMore] opens every emoji. */
internal class ReactionChoicesUi(
    val slots: List<String>,
    val held: String?,
    val onPick: (String) -> Unit,
    val onMore: () -> Unit,
)

/** What a header shows and does while [count] messages are selected. */
internal class ChatSelectionUi(
    val count: Int,
    val actions: List<MessageAction>,
    val onAction: (MessageAction) -> Unit,
    val onExit: () -> Unit,
)

/**
 * The entries of the chat's menu; one with a null callback is left out. [onAction] takes Mute, Unmute and Delete, and [onUseHere]
 * asks for a chat that does not work on this linked device yet.
 *
 * @param headerCalls the header offers the calls itself
 */
internal class ChatMenuUi(
    val conversation: Conversation,
    val callEntry: ChatCallEntry,
    val headerCalls: Boolean,
    val timerSecs: Int,
    val onCall: (CallMedia) -> Unit,
    val onSearch: () -> Unit,
    val onMedia: () -> Unit,
    val onTimer: (() -> Unit)?,
    val onContactInfo: (() -> Unit)?,
    val onBlock: (() -> Unit)?,
    val onReport: (() -> Unit)?,
    val onCloseWhistle: (() -> Unit)?,
    val onLeaveGroup: (() -> Unit)?,
    val onUseHere: (() -> Unit)?,
    val onAction: (ChatMenuAction) -> Unit,
    val onDismiss: () -> Unit,
)

/** What a window shows of the items held to send, and does with them. The caption is the composer's [field]. */
internal class SendUi(
    val state: ChatUiState,
    val field: TextFieldState,
    val onRemove: (PendingAttachment) -> Unit,
    val onSendAsFile: (PendingAttachment, Boolean) -> Unit,
    val onViewOnce: (Boolean) -> Unit,
    val onPhotos: (List<String>) -> Unit,
    val onDocuments: (List<String>) -> Unit,
    val onMentionPicked: (did: String, name: String) -> Unit,
    val onSend: () -> Unit,
    /** Null where the draft cannot be sent later. */
    val onSchedule: (() -> Unit)?,
)

/** What can be attached; an entry with a null callback is left out. */
internal class AttachMenuUi(
    val onCamera: (() -> Unit)?,
    val onPhotos: (() -> Unit)?,
    val onFiles: (() -> Unit)?,
    val onDismiss: () -> Unit,
)
