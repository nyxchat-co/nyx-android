package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.ui.call.LocalCallPlace
import com.nyx.nyxchat.ui.call.callClock
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.ChatAvatar
import com.nyx.nyxchat.ui.components.ConversationMarks
import com.nyx.nyxchat.ui.components.ConversationPreview
import com.nyx.nyxchat.ui.components.ConversationStatusChip
import com.nyx.nyxchat.ui.components.GlowCheckmark
import com.nyx.nyxchat.ui.components.HighlightedText
import com.nyx.nyxchat.ui.components.NoteToSelfAvatar
import com.nyx.nyxchat.ui.components.UnreadMark
import com.nyx.nyxchat.ui.components.conversationTitle
import com.nyx.nyxchat.ui.components.formatSearchResultTimestamp
import com.nyx.nyxchat.ui.components.shownTime
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.onMenuKey
import com.nyx.nyxchat.ui.platform.onSecondaryClickAt
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.SearchHighlight
import com.nyx.nyxchat.ui.theme.tracked

internal val RowCorner = 14.dp
private val RowShape = RoundedCornerShape(RowCorner)
private val AvatarSize = 42.dp
private val AvatarCorner = 13.dp
private const val OPEN_ROW_ALPHA = 0.1f
private val TimeStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 18.sp)
private val SnippetStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp)

/**
 * A chat in the list of the window.
 *
 * @param isOpen its chat is the one on the right
 * @param isSelected it is one of the chats picked for an action on all of them
 * @param onMenu a press of the secondary button at a point of the root, or the menu key with no point; null for a row that has no menu
 */
@Composable
internal fun ChatListRow(
    conversation: Conversation,
    isOpen: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leftMemberNames: Map<String, String> = emptyMap(),
    wasRemovedFromGroup: Boolean = false,
    searchQuery: String = "",
    isSelected: Boolean = false,
    onMenu: ((MenuAnchor, Offset?) -> Unit)? = null,
) {
    val colors = NyxTheme.colors
    ListRow(highlighted = isOpen || isSelected, onClick = onClick, modifier = modifier, onMenu = onMenu) {
        ChatAvatar(conversation, size = AvatarSize, cornerRadius = AvatarCorner)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                RowTitle(conversationTitle(conversation), Modifier.weight(1f), searchQuery)
                ConversationMarks(conversation)
                conversation.shownTime()?.let { Text(formatSearchResultTimestamp(it, currentLocale()), style = TimeStyle, color = colors.contentHint, maxLines = 1) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    val call = LocalCallPlace.current.row?.takeIf { it.conversationId == conversation.id }
                    if (call != null) {
                        Text(stringResource(R.string.desktop_call_row, callClock(call.connectedAtMs)), style = SnippetStyle, color = colors.content, maxLines = 1)
                    } else {
                        ProvideTextStyle(LocalTextStyle.current.copy(lineHeight = 20.sp)) {
                            ConversationPreview(
                                conversation = conversation,
                                color = if (conversation.hasUnreadMessages) colors.content else colors.contentSecondary,
                                leftMemberNames = leftMemberNames,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Normal,
                            )
                        }
                    }
                }
                ConversationStatusChip(conversation, wasRemovedFromGroup)
                UnreadMark(conversation)
            }
        }
        if (isSelected) GlowCheckmark()
    }
}

/** A message the search found, under the name of its chat. */
@Composable
internal fun FoundMessageRow(result: MessageSearchResult, searchQuery: String, onClick: () -> Unit) {
    val colors = NyxTheme.colors
    val isNote = result.conversationType == ConversationType.NOTE_TO_SELF
    ListRow(highlighted = false, onClick = onClick, alignment = Alignment.Top) {
        if (isNote) {
            NoteToSelfAvatar(size = AvatarSize, cornerRadius = AvatarCorner)
        } else {
            AvatarImage(
                name = result.conversationName,
                seed = result.conversationId,
                imageUrl = result.conversationAvatarUrl,
                avatar = result.conversationAvatar,
                size = AvatarSize,
                cornerRadius = AvatarCorner,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RowTitle(if (isNote) stringResource(R.string.note_to_self_title) else result.conversationName, Modifier.weight(1f))
                Text(formatSearchResultTimestamp(result.timestamp, currentLocale()), style = TimeStyle, color = colors.contentHint, maxLines = 1)
            }
            Text(foundText(result, searchQuery), style = SnippetStyle, color = colors.contentSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun foundText(result: MessageSearchResult, searchQuery: String): AnnotatedString {
    val sender = when {
        result.conversationType == ConversationType.NOTE_TO_SELF -> ""
        result.isFromCurrentUser -> stringResource(R.string.search_result_you_prefix)
        result.isGroupMessage -> "${result.senderName}: "
        else -> ""
    }
    val mark = SearchHighlight.style(NyxTheme.colors.content)
    val snippet = remember(result, searchQuery) { result.getMatchSnippet(searchQuery) }
    return buildAnnotatedString {
        append(sender)
        append(snippet.beforeMatch)
        withStyle(mark) { append(snippet.matchText) }
        append(snippet.afterMatch)
    }
}

@Composable
internal fun RowTitle(text: String, modifier: Modifier = Modifier, searchQuery: String = "") {
    ProvideTextStyle(LocalTextStyle.current.copy(lineHeight = 21.sp)) {
        HighlightedText(
            text = text,
            searchQuery = searchQuery,
            fontSize = 16.sp,
            fontFamily = BricolageGrotesque,
            color = NyxTheme.colors.content,
            letterSpacing = tracked((-0.5).sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
    }
}

@Composable
internal fun ListRow(
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(10.dp),
    alignment: Alignment.Vertical = Alignment.CenterVertically,
    onMenu: ((MenuAnchor, Offset?) -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { place = it }
            .clip(RowShape)
            .background(NyxTheme.colors.content.copy(alpha = if (highlighted) OPEN_ROW_ALPHA else 0f))
            .semantics { selected = highlighted }
            .then(
                if (onMenu == null) {
                    Modifier
                } else {
                    Modifier.onMenuKey { place?.takeIf { it.isAttached }?.let { onMenu(MenuAnchor(it.boundsInRoot(), RowCorner, ofRow = true), null) } }
                },
            )
            .clickable(role = Role.Button, onClick = onClick)
            .then(
                if (onMenu == null) {
                    Modifier
                } else {
                    Modifier.onSecondaryClickAt { point ->
                        place?.takeIf { it.isAttached }?.let { onMenu(MenuAnchor(it.boundsInRoot(), RowCorner, ofRow = true), it.localToRoot(point)) }
                    }
                },
            )
            .padding(padding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = alignment,
        content = content,
    )
}
