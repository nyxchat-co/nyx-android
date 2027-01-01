package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.ui.attachmentviewer.LocalViewerLook
import com.nyx.nyxchat.ui.chat.ChatHeaderUi
import com.nyx.nyxchat.ui.chat.ChatLook
import com.nyx.nyxchat.ui.chat.ChatSearchUi
import com.nyx.nyxchat.ui.chat.ChatSelectionUi
import com.nyx.nyxchat.ui.chat.LocalChatLook
import com.nyx.nyxchat.ui.chat.components.MessageItemDefaults
import com.nyx.nyxchat.ui.chat.components.icon
import com.nyx.nyxchat.ui.chat.components.labelRes
import com.nyx.nyxchat.ui.chat.components.searchStatusText
import com.nyx.nyxchat.ui.components.MutedMark
import com.nyx.nyxchat.ui.components.rememberGlassHaze
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.media.LocalMediaWindow
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ChatMessageBody
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/** The height of the header of a chat, which the other headers of the window keep to. */
val HeaderHeight = 64.dp

private val BubbleMax = 460.dp
private const val BUBBLE_SHARE = 0.78f
private const val META_ALPHA = 0.65f
private val NameShape = RoundedCornerShape(10.dp)
private val NameStyle = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 22.sp)
private val MembersStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp)
private val StatusStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp)
private val DoneStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
private const val DONE_ALPHA = 0.08f
private const val STRIP_ALPHA = 0.05f
private val MetaStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 11.sp, lineHeight = 16.sp)

/**
 * Gives the chats in [content] the look of the window.
 *
 * @param alone the chat fills a narrow window: it has a way back to the list and tighter sides
 * @param windowButtons the width of window buttons that lie over the start of the header
 */
@Composable
fun WindowChatLook(alone: Boolean, windowButtons: Dp = 0.dp, content: @Composable () -> Unit) {
    // Where the two buttons that open a menu stand
    val more = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val attach = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val stop = remember { MessageStop() }
    val ground = rememberGlassHaze()
    val look = remember(alone, windowButtons, ground) {
        ChatLook(
            gutter = if (alone) 16.dp else 24.dp,
            textBubbleMax = { row -> min(BubbleMax, row * BUBBLE_SHARE) },
            bubblePadding = PaddingValues(start = 13.dp, top = 9.dp, end = 13.dp, bottom = 7.dp),
            body = ChatMessageBody.copy(fontSize = 15.sp, lineHeight = 21.sp),
            metaStyle = MetaStyle,
            metaAlpha = META_ALPHA,
            surface = { colors -> if (colors.isDark) MessageItemDefaults.otherBubbleFill(colors) else colors.paper },
            linesInPills = true,
            composerPadding = if (alone) PaddingValues(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 14.dp) else PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 18.dp),
            headerStart = windowButtons,
            listEndsAtComposer = true,
            header = { header -> AboveList(stop) { WindowChatHeader(header, alone, windowButtons, onMorePlaced = { more.value = it }) } },
            searchHeader = { search -> AboveList(stop) { WindowSearchHeader(search, alone, windowButtons) } },
            selectionHeader = { selection -> AboveList(stop) { WindowSelectionHeader(selection, alone, windowButtons) } },
            checkedEdit = true,
            chatMenu = { WindowChatMenu(it, alone, more.value) },
            attachMenu = { WindowAttachMenu(it, attach.value) },
            attachButton = Modifier.onGloballyPositioned { attach.value = it },
            messageFrame = { menu, own, content -> WindowMessage(menu, own, stop, ground, content) },
            ground = ground,
            messageList = stop.list,
            belowList = stop.below,
            marksOnOwnSide = true,
            liveGroupStrip = { WindowGroupStrip(it) },
            sendWindow = { WindowSendPanel(it) },
            dropHint = { WindowDropHint(it) },
            recordingDot = { Box(Modifier.size(10.dp).background(NyxTheme.colors.errorText, CircleShape)) },
        )
    }
    CompositionLocalProvider(
        LocalChatLook provides look,
        LocalMediaWindow provides { page -> WindowMediaPage(page, alone) },
        LocalViewerLook provides remember(windowButtons) { windowViewerLook(windowButtons) },
        content = content,
    )
}

@Composable
private fun AboveList(stop: MessageStop, header: @Composable () -> Unit) {
    Box(stop.above) { header() }
}

/** A call of the group is on. A linked device joins none, so the strip says where it can be joined. */
@Composable
internal fun WindowGroupStrip(modifier: Modifier) {
    val colors = NyxTheme.colors
    Column(modifier.fillMaxWidth().background(colors.solid(colors.content, STRIP_ALPHA))) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NyxIcon(glyph = NyxIcons.Phone, contentDescription = null, tint = colors.content, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.gcall_strip_title), style = DoneStyle.copy(fontWeight = FontWeight.Normal), color = colors.content, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.desktop_call_join_on_phone), style = DoneStyle.copy(fontWeight = FontWeight.Normal), color = colors.contentSecondary)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.content.copy(alpha = LINE_ALPHA)))
    }
}

@Composable
internal fun HeaderBar(alone: Boolean, windowButtons: Dp, spacing: Dp, content: @Composable RowScope.() -> Unit) {
    val colors = NyxTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.background)) {
        Row(
            modifier = Modifier
                .height(HeaderHeight - 1.dp)
                .padding(start = if (alone) windowButtons + 8.dp else 20.dp, end = if (alone) 6.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.content.copy(alpha = LINE_ALPHA)))
    }
}

@Composable
internal fun WindowChatHeader(header: ChatHeaderUi, alone: Boolean, windowButtons: Dp, onMorePlaced: (LayoutCoordinates) -> Unit = {}) {
    HeaderBar(alone, windowButtons, spacing = 12.dp) {
        if (alone) WindowIconButton(NyxIcons.ChevronLeft, stringResource(R.string.chat_back), header.onBack)
        header.avatar(36.dp, 11.dp)
        Box(Modifier.weight(1f)) { ChatName(header) }
        Row {
            header.onCall?.let { call ->
                WindowIconButton(NyxIcons.Phone, stringResource(R.string.call_voice_call), { call(CallMedia.AUDIO) })
                WindowIconButton(NyxIcons.Video, stringResource(R.string.call_video_call), { call(CallMedia.VIDEO) })
            }
            if (!alone) WindowIconButton(NyxIcons.Search, stringResource(R.string.chat_search_field_description), header.onSearch)
            WindowIconButton(NyxIcons.DotsVertical, stringResource(R.string.chat_more_options), header.onMore, Modifier.onGloballyPositioned(onMorePlaced))
        }
    }
}

/** The header while messages are selected: how many, and what can be done with them. */
@Composable
internal fun WindowSelectionHeader(selection: ChatSelectionUi, alone: Boolean, windowButtons: Dp) {
    // The composer that had the focus is gone, and without any focus the window's Escape would not get here
    val exit = remember { FocusRequester() }
    LaunchedEffect(Unit) { exit.requestFocus() }
    HeaderBar(alone, windowButtons, spacing = 6.dp) {
        WindowIconButton(NyxIcons.X, stringResource(R.string.selection_exit), selection.onExit, Modifier.focusRequester(exit))
        Text(
            text = pluralStringResource(R.plurals.desktop_messages_selected_count, selection.count, selection.count),
            style = NameStyle.copy(letterSpacing = tracked((-0.5).sp)),
            color = NyxTheme.colors.content,
            maxLines = 1,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.End) {
            selection.actions.forEach { action ->
                WindowIconButton(action.icon(), stringResource(action.labelRes()), { selection.onAction(action) })
            }
        }
    }
}

/** The search inside a chat. Enter goes to the older match, Shift and Enter to the newer one, Escape ends the search. */
@Composable
internal fun WindowSearchHeader(search: ChatSearchUi, alone: Boolean, windowButtons: Dp) {
    val colors = NyxTheme.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    HeaderBar(alone, windowButtons, spacing = 6.dp) {
        WindowSearchField(
            query = search.query,
            label = stringResource(R.string.chat_search_field_description),
            focus = focus,
            onQueryChange = search.onQueryChange,
            onSubmit = { back -> if (back) search.onNewer() else search.onOlder() },
            onEscape = search.onClose,
            modifier = Modifier.weight(1f),
            height = 42.dp,
        )
        Text(
            text = searchStatusText(search.position, search.total, search.noResults),
            style = StatusStyle,
            color = colors.contentSecondary,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier
                .widthIn(min = 52.dp)
                .padding(horizontal = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        WindowIconButton(NyxIcons.ChevronUp, stringResource(R.string.chat_search_previous), search.onOlder, size = 40.dp, enabled = search.canGoOlder)
        WindowIconButton(NyxIcons.ChevronDown, stringResource(R.string.chat_search_next), search.onNewer, size = 40.dp, enabled = search.canGoNewer)
        if (alone) {
            WindowIconButton(NyxIcons.X, stringResource(R.string.chat_search_close), search.onClose, size = 40.dp)
        } else {
            Text(
                text = stringResource(R.string.editor_done),
                style = DoneStyle,
                color = colors.content,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .clip(CircleShape)
                    .background(colors.content.copy(alpha = DONE_ALPHA))
                    .clickable(role = Role.Button, onClick = search.onClose)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            )
        }
    }
}

/** The name with its marks; in a group it opens the members. */
@Composable
private fun ChatName(header: ChatHeaderUi) {
    val colors = NyxTheme.colors
    val muted = stringResource(R.string.chat_muted_label)
    Column(
        if (header.isGroup) {
            Modifier
                .clip(NameShape)
                .clickable(onClickLabel = stringResource(R.string.content_desc_group_open_members), role = Role.Button, onClick = header.onOpenMembers)
                .padding(vertical = 4.dp)
        } else {
            Modifier
        },
    ) {
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) {
                heading()
                if (header.isMuted) stateDescription = muted
            },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = header.title,
                style = NameStyle.copy(letterSpacing = tracked((-0.5).sp)),
                color = colors.content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (header.isMuted) MutedMark(contentDescription = null)
            if (header.isMailbox) {
                NyxIcon(
                    glyph = NyxIcons.Mask,
                    contentDescription = stringResource(R.string.max_anonymity_chat_label),
                    tint = colors.contentSecondary,
                    modifier = Modifier.size(Dimensions.statusIconSize),
                )
            }
        }
        header.subtitle?.let { Text(it, style = MembersStyle, color = colors.contentHint, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
