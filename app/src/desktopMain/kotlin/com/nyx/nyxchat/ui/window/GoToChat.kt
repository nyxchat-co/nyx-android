package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.components.ChatAvatar
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.UnreadMark
import com.nyx.nyxchat.ui.components.conversationTitle
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import kotlinx.coroutines.launch

private val PanelWidth = 520.dp
private val PanelTop = 140.dp
private const val GLYPH_ALPHA = 0.6f
private const val HAIRLINE_ALPHA = 0.1f

/** How far a pointer goes before it counts as moved, in pixels. */
private const val POINTER_STILL = 0.5f
private val QueryStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 24.sp)
private val MemberStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp)
private val SmallStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 18.sp)
private val NothingStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp)

/**
 * The chats Go to chat offers for [query]: what the list shows under no filter, in its order. With a query, those the
 * list's search finds by name, archived ones too.
 */
internal fun chatsToGoTo(conversations: List<Conversation>, query: String): List<Conversation> {
    val typed = query.trim()
    val listed = FilterConversationsUseCase()(conversations, ChatFilter.ALL, typed.ifEmpty { null })
    return if (typed.isEmpty()) listed else listed.namedLike(typed)
}

/**
 * A panel over the window that finds a chat by name and opens it. The focus stays in its field.
 *
 * @param loaded false while [conversations] is not the whole list, so an empty one says nothing
 */
@Composable
fun GoToChat(conversations: List<Conversation>, loaded: Boolean, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    val title = stringResource(R.string.desktop_menu_quick_switcher)
    var query by remember { mutableStateOf("") }
    var pointer by remember { mutableStateOf<Offset?>(null) }
    val chats = remember(conversations, query) { chatsToGoTo(conversations, query) }
    // By id, so the chosen chat stays chosen when a new message moves another above it
    var chosenId by remember(query) { mutableStateOf(chats.firstOrNull()?.id) }
    val chosen = chats.indexOfFirst { it.id == chosenId }.coerceAtLeast(0)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val field = remember { FocusRequester() }
    val open = { id: String ->
        onDismiss()
        onOpen(id)
    }
    fun step(by: Int) {
        if (chats.isEmpty()) return
        // Read anew: a second press can come before the next frame
        val to = (chats.indexOfFirst { it.id == chosenId }.coerceAtLeast(0) + by).coerceIn(chats.indices)
        chosenId = chats[to].id
        scope.launch { list.reveal(to) }
    }
    LaunchedEffect(query) { list.scrollToItem(0) }

    ModalFrame(onDismiss = onDismiss, scrolls = false, width = PanelWidth, top = PanelTop) {
        LaunchedEffect(Unit) { field.requestFocus() }
        val colors = NyxTheme.colors
        val hairline = colors.content.copy(alpha = HAIRLINE_ALPHA)
        Column(
            Modifier
                .fillMaxWidth()
                .semantics { paneTitle = title }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionUp -> step(-1)
                        Key.DirectionDown -> step(1)
                        Key.Enter, Key.NumPadEnter -> chats.getOrNull(chosen)?.let { open(it.id) }
                        Key.Escape -> onDismiss()
                        // The field is the only stop
                        Key.Tab -> Unit
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                },
        ) {
            QueryField(
                query = query,
                label = title,
                focus = field,
                onQueryChange = { query = it },
            )
            HorizontalDivider(color = hairline)
            if (chats.isEmpty()) {
                val nothing = when {
                    !loaded -> ""
                    query.isNotBlank() -> stringResource(R.string.group_members_picker_no_matches, query.trim())
                    // All archived: they are found by name
                    conversations.any { it.isArchived } -> ""
                    else -> stringResource(R.string.desktop_no_chats_title)
                }
                Text(
                    text = nothing,
                    style = NothingStyle,
                    color = colors.contentSecondary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                )
            } else {
                LazyColumn(
                    state = list,
                    // Takes what the field and the footer leave of a short window
                    modifier = Modifier.weight(1f, fill = false),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(chats, key = { _, chat -> chat.id }) { index, chat ->
                        ChatChoice(
                            chat = chat,
                            query = query.trim(),
                            chosen = index == chosen,
                            onClick = { open(chat.id) },
                            modifier = Modifier.onPointed { at ->
                                // The list scrolling under a resting pointer sends events too: only a pointer that moved chooses
                                val before = pointer
                                if (before != null && (at - before).getDistance() > POINTER_STILL) chosenId = chat.id
                                pointer = at
                            },
                        )
                    }
                }
            }
            HorizontalDivider(color = hairline)
            KeyHints()
        }
    }
}

@Composable
private fun QueryField(query: String, label: String, focus: FocusRequester, onQueryChange: (String) -> Unit) {
    val colors = NyxTheme.colors
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = QueryStyle.copy(color = colors.content),
        cursorBrush = SolidColor(colors.content),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label },
        decorationBox = { input ->
            Row(
                modifier = Modifier.height(60.dp).padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NyxIcon(glyph = NyxIcons.Search, contentDescription = null, tint = colors.content.copy(alpha = GLYPH_ALPHA), modifier = Modifier.size(20.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text(label, style = QueryStyle, color = colors.contentHint, maxLines = 1)
                    input()
                }
            }
        },
    )
}

@Composable
private fun ChatChoice(chat: Conversation, query: String, chosen: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = NyxTheme.colors
    ListRow(
        highlighted = chosen,
        onClick = onClick,
        modifier = modifier.focusProperties { canFocus = false },
        padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        ChatAvatar(chat, size = 36.dp, cornerRadius = 11.dp)
        Column(Modifier.weight(1f)) {
            RowTitle(conversationTitle(chat), searchQuery = query)
            // A group we left has a frozen member list, which says nothing
            val members = chat.participants.size
            if (chat.type == ConversationType.GROUP && chat.status == ConversationStatus.ACTIVE && members > 0) {
                Text(pluralStringResource(R.plurals.group_member_count, members, members), style = MemberStyle, color = colors.contentSecondary)
            }
        }
        UnreadMark(chat)
        if (chosen) Text(stringResource(R.string.desktop_key_enter), style = SmallStyle, color = colors.contentSecondary)
    }
}

/** Calls [action] with where in the window the pointer is, as it comes onto this and moves over it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Modifier.onPointed(action: (Offset) -> Unit): Modifier {
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val report: AwaitPointerEventScope.(PointerEvent) -> Unit = { event ->
        place?.takeIf { it.isAttached }?.let { action(it.localToWindow(event.changes.first().position)) }
    }
    return onGloballyPositioned { place = it }
        .onPointerEvent(PointerEventType.Enter, onEvent = report)
        .onPointerEvent(PointerEventType.Move, onEvent = report)
}

/** Scrolls as little as brings the row at [index] wholly into view. */
private suspend fun LazyListState.reveal(index: Int) {
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
    val row = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val past = row.offset + row.size - (layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding)
    scrollBy((if (row.offset < 0) row.offset else past.coerceAtLeast(0)).toFloat())
}

/** The keys the panel takes, along its bottom. */
@Composable
private fun KeyHints() {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        KeyHint(listOf(stringResource(R.string.desktop_key_up), stringResource(R.string.desktop_key_down)), stringResource(R.string.desktop_goto_choose))
        KeyHint(listOf(stringResource(R.string.desktop_key_enter)), stringResource(R.string.desktop_goto_open))
        KeyHint(listOf(stringResource(R.string.desktop_key_esc)), stringResource(R.string.desktop_goto_close))
    }
}

@Composable
private fun KeyHint(keys: List<String>, does: String) {
    val colors = NyxTheme.colors
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        keys.forEach { KeyCap(it, rimAlpha = if (colors.isDark) 0.3f else 0.18f) }
        Text(does, style = SmallStyle, color = colors.contentSecondary)
    }
}
