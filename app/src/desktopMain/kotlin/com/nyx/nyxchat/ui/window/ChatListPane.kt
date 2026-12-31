package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.domain.model.ConversationActions
import com.nyx.nyxchat.domain.model.SearchFilter
import com.nyx.nyxchat.domain.search.SearchText
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.chats.ChatMoveBannerViewModel
import com.nyx.nyxchat.ui.chats.ChatsUiState
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import com.nyx.nyxchat.ui.chats.HistoryBanner
import com.nyx.nyxchat.ui.chats.HistoryBannerViewModel
import com.nyx.nyxchat.ui.components.ARCHIVED_ROW_KEY
import com.nyx.nyxchat.ui.components.CenteredProgress
import com.nyx.nyxchat.ui.components.ErrorState
import com.nyx.nyxchat.ui.components.ListEntryRow
import com.nyx.nyxchat.ui.components.ScrollbarOverlay
import com.nyx.nyxchat.ui.components.glassRing
import com.nyx.nyxchat.ui.hidden.HiddenChatsRow
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.platform.LocalChatListSearches
import com.nyx.nyxchat.ui.platform.LocalVisibleChats
import com.nyx.nyxchat.ui.platform.OpenableChat
import com.nyx.nyxchat.ui.selection.ConversationActionBar
import com.nyx.nyxchat.ui.selection.ConversationSelection
import com.nyx.nyxchat.ui.selection.ConversationSelectionDialogs
import com.nyx.nyxchat.ui.selection.SelectionTopBar
import com.nyx.nyxchat.ui.selection.icon
import com.nyx.nyxchat.ui.selection.labelRes
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner

private const val NOTE_KEY = "note_to_self"
private const val CHAT_KEY = "chat_"
private const val MESSAGE_KEY = "message_"
private const val DISABLED_ALPHA = 0.3f
internal val ButtonCorner = 12.dp
private val PillShape = RoundedCornerShape(percent = 50)
internal val SectionText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp)
private val BodyText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp)
private val ChipText = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 20.sp)

/**
 * The list of the chats at the start of the window, with its search and its menus.
 *
 * @param openChatId the chat on the right, whose row is marked
 * @param onArchive the row of the archive is pressed
 * @param onHasChats told whether the account has any chat, each time that changes
 */
@Composable
fun ChatListPane(
    openChatId: String?,
    viewModel: ChatsViewModel,
    moveBanner: ChatMoveBannerViewModel,
    historyBanner: HistoryBannerViewModel,
    onArchive: () -> Unit,
    modifier: Modifier = Modifier,
    onHasChats: (Boolean) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()
    val selection by viewModel.selection.state.collectAsStateWithLifecycle()
    val menu = LocalWindowMenu.current
    val searchFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val hasChats = !state.hasNoConversationsAtAll
    val searching = state.isSearchActive && state.searchQuery.isNotBlank()
    val chats = remember(state.filteredConversations, state.searchQuery, searching) {
        if (searching) state.filteredConversations.namedLike(state.searchQuery) else state.filteredConversations
    }

    LaunchedEffect(hasChats) { onHasChats(hasChats) }
    LaunchedEffect(searching, chats.map { it.id }) { menu.closeRowMenu() }
    BackHandler(enabled = state.isSearchActive, onBack = viewModel::onSearchDeactivated)
    BackHandler(enabled = selection.isSelecting, onBack = viewModel.selection::exit)
    val searches = LocalChatListSearches.current
    LaunchedEffect(searches) { searches.collect { searchFocus.requestFocus() } }
    LocalVisibleChats.current?.let { visibleChats ->
        LaunchedEffect(visibleChats, state.noteToSelf, chats, searching) {
            visibleChats.show(
                listOfNotNull(state.noteToSelf?.takeIf { !searching }?.let { OpenableChat(it.id, viewModel::onNoteToSelfClicked) }) +
                    chats.map { OpenableChat(it.id) { viewModel.onConversationClicked(it.id) } },
            )
        }
    }
    // Back on this list, or any return to it, closes the hidden list for good
    LifecycleResumeEffect(Unit) {
        viewModel.onChatListShown()
        onPauseOrDispose { }
    }

    Column(modifier.fillMaxSize()) {
        if (selection.isSelecting) {
            SelectionTopBar(count = selection.count, onExit = viewModel.selection::exit, onSelectAll = viewModel::onSelectAllClicked)
        } else {
            Header(onNewGroup = viewModel::onNewGroupSelected, onNoteToSelf = viewModel::onNewNoteToSelfSelected)
        }
        // Always there: the secret code is typed in this search, so the window looks the same whether or not a chat is visible
        WindowSearchField(
            query = state.searchQuery,
            label = stringResource(R.string.desktop_search),
            focus = searchFocus,
            onQueryChange = { query ->
                if (query.isEmpty()) {
                    viewModel.onSearchDeactivated()
                } else {
                    if (!state.isSearchActive) {
                        viewModel.onSearchFilterSelected(SearchFilter.EVERYTHING)
                        viewModel.onSearchActivated()
                    }
                    viewModel.onSearchQueryChanged(query)
                }
            },
            onSubmit = { viewModel.onSearchSubmitted() },
            onEscape = {
                viewModel.onSearchDeactivated()
                focusManager.clearFocus()
            },
            modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 12.dp),
        )
        Box(Modifier.weight(1f)) {
            when {
                searching -> Found(state, chats, openChatId, viewModel)
                state.showLoadFailedState -> ErrorState(
                    title = stringResource(R.string.error_state_chats_title),
                    message = stringResource(R.string.error_state_body_device),
                    onRetry = viewModel::onRetryLoadConversations,
                    modifier = Modifier.fillMaxSize(),
                )
                state.isLoadingConversations -> CenteredProgress(color = NyxTheme.colors.content)
                state.hasNoConversationsAtAll -> Said(stringResource(R.string.desktop_no_chats_title), stringResource(R.string.desktop_no_chats))
                else -> Column {
                    HistoryBanner(
                        historyBanner,
                        waiting = R.string.desktop_history_banner,
                        onTap = R.string.desktop_history_on_tap,
                        asking = R.string.desktop_history_waiting,
                        noSpace = R.string.desktop_setup_no_space,
                    )
                    MoveBanner(moveBanner)
                    if (state.shouldShowFilters) Filters(state.currentFilter, viewModel::onFilterSelected)
                    Chats(state, selection.selectedIds, openChatId, viewModel, onArchive)
                }
            }
        }
        if (selection.isSelecting) ConversationActionBar(actions = selection.actions, onAction = viewModel.selection::onAction)
    }

    ConversationSelectionDialogs(selection = viewModel.selection, hazeState = menu.haze)
}

@Composable
private fun Header(onNewGroup: () -> Unit, onNoteToSelf: () -> Unit) {
    val menu = LocalWindowMenu.current
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val title = stringResource(R.string.new_chat_chooser_title)
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, top = 10.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.chats_screen_title),
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 26.sp,
            lineHeight = 44.sp,
            letterSpacing = tracked((-1.3).sp),
            color = NyxTheme.colors.content,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        WindowIconButton(
            icon = NyxIcons.MessageCirclePlus,
            label = stringResource(R.string.content_desc_new_conversation),
            onClick = {
                menu.show(title, MenuAnchor(bounds, ButtonCorner), width = 290.dp) {
                    WindowMenuItem(
                        icon = NyxIcons.Users,
                        text = stringResource(R.string.group_new_group),
                        detail = stringResource(R.string.new_chat_chooser_group_subtitle),
                        onClick = onNewGroup,
                    )
                    WindowMenuItem(
                        icon = NyxIcons.Bookmark,
                        text = stringResource(R.string.note_to_self_title),
                        detail = stringResource(R.string.desktop_note_subtitle),
                        onClick = onNoteToSelf,
                    )
                    WindowMenuDivider()
                    WindowMenuNote(stringResource(R.string.desktop_new_person))
                }
            },
            iconSize = 24.dp,
            modifier = Modifier.testTag(NyxTestTags.NEW_CONVERSATION_FAB).onGloballyPositioned { bounds = it.boundsInRoot() },
        )
    }
}

/** A button of the window that is only an icon. */
@Composable
internal fun WindowIconButton(
    icon: NyxGlyph,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 22.dp,
    size: Dp = 44.dp,
    corner: Dp = ButtonCorner,
    tint: Color = NyxTheme.colors.content,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier.size(size).clip(RoundedCornerShape(corner)).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        NyxIcon(glyph = icon, contentDescription = label, tint = if (enabled) tint else tint.copy(alpha = DISABLED_ALPHA), modifier = Modifier.size(iconSize))
    }
}

@Composable
private fun Filters(current: ChatFilter, onSelect: (ChatFilter) -> Unit) {
    val colors = NyxTheme.colors
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatFilter.entries.forEach { filter ->
            val picked = filter == current
            val name = stringResource(
                when (filter) {
                    ChatFilter.ALL -> R.string.filter_all
                    ChatFilter.MESSAGES -> R.string.filter_messages
                    ChatFilter.GROUPS -> R.string.filter_groups
                    ChatFilter.UNREAD -> R.string.filter_unread
                },
            )
            Box(
                Modifier
                    .clip(PillShape)
                    .selectable(selected = picked, role = Role.RadioButton) { onSelect(filter) }
                    .then(
                        if (picked) {
                            Modifier.glassRing(PillShape).padding(3.dp).background(colors.content, PillShape).padding(horizontal = 12.dp, vertical = 3.dp)
                        } else {
                            Modifier.background(colors.content.copy(alpha = FIELD_ALPHA)).padding(horizontal = 11.dp, vertical = 6.dp)
                        },
                    ),
            ) {
                Text(name, style = ChipText, color = if (picked) colors.onContent else colors.contentSecondary, maxLines = 1)
            }
        }
    }
}

@Composable
private fun MoveBanner(viewModel: ChatMoveBannerViewModel) {
    val progress = viewModel.progress.collectAsStateWithLifecycle().value ?: return
    val text = when {
        progress.back && progress.onlyWaiting -> R.string.max_anonymity_list_banner_back_waiting
        progress.back -> R.string.max_anonymity_list_banner_back
        progress.onlyWaiting -> R.string.max_anonymity_list_banner_waiting
        else -> R.string.max_anonymity_list_banner
    }
    WhistleBanner(message = stringResource(text, progress.moved, progress.total))
}

@Composable
private fun Chats(state: ChatsUiState, selectedIds: Set<String>, openChatId: String?, viewModel: ChatsViewModel, onArchive: () -> Unit) {
    val openMenu = rememberRowMenu(viewModel.selection, viewModel::onConversationLongPressed)
    val picks = rememberRowPicks()
    RowList {
        state.noteToSelf?.let { note ->
            item(key = NOTE_KEY) {
                val stored = state.noteToSelfExists
                ChatListRow(
                    conversation = note,
                    isOpen = stored && note.id == openChatId,
                    onClick = { if (stored && picks()) viewModel.onConversationLongPressed(note) else viewModel.onNoteToSelfClicked() },
                    isSelected = note.id in selectedIds,
                    onMenu = if (stored) { anchor, at -> openMenu(note, anchor, at) } else null,
                )
            }
        }
        if (state.filteredConversations.isEmpty() && state.currentFilter == ChatFilter.UNREAD) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.filter_unread_empty),
                    style = BodyText,
                    color = NyxTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                )
            }
        }
        items(state.filteredConversations, key = { CHAT_KEY + it.id }) { chat ->
            ChatListRow(
                conversation = chat,
                isOpen = chat.id == openChatId,
                onClick = { if (picks()) viewModel.onConversationLongPressed(chat) else viewModel.onConversationClicked(chat.id) },
                leftMemberNames = state.leftGroupMemberNames[chat.id].orEmpty(),
                wasRemovedFromGroup = chat.id in state.removedGroupIds,
                isSelected = chat.id in selectedIds,
                onMenu = { anchor, at -> openMenu(chat, anchor, at) },
            )
        }
        if (state.archivedCount > 0) {
            item(key = ARCHIVED_ROW_KEY) {
                ListEntryRow(
                    icon = NyxIcons.Archive,
                    label = stringResource(R.string.archived_row_title, state.archivedCount),
                    onClick = onArchive,
                )
            }
        }
    }
}

/** Whether the click being handled came with Cmd or Ctrl, which picks the row for an action on several chats. */
@Composable
internal fun rememberRowPicks(): () -> Boolean {
    val window = LocalWindowInfo.current
    val mac = remember { System.getProperty("os.name").startsWith("Mac") }
    return { window.keyboardModifiers.let { if (mac) it.isMetaPressed else it.isCtrlPressed } }
}

/** The menu of one row: the actions the selection offers for that row alone. While selecting, the row is [pick]ed instead. */
@Composable
internal fun rememberRowMenu(selection: ConversationSelection, pick: (Conversation) -> Unit): (Conversation, MenuAnchor, Offset?) -> Unit {
    val menu = LocalWindowMenu.current
    return remember(menu, selection) {
        { chat, anchor, at ->
            // Picking several chats has its own bar of actions
            if (selection.state.value.isSelecting) {
                pick(chat)
            } else {
                menu.show(chat.displayName, anchor, width = 208.dp, at = at) {
                    ConversationActions.available(listOf(chat)).forEach { action ->
                        if (action == ConversationAction.DELETE) WindowMenuDivider()
                        WindowMenuItem(
                            icon = action.icon(),
                            text = stringResource(action.labelRes()),
                            destructive = action.isDestructive,
                            onClick = { selection.actOn(chat, action) },
                        )
                    }
                }
            }
        }
    }
}

/** The chats whose own name, or the name of someone in them, has the [query]. */
internal fun List<Conversation>.namedLike(query: String): List<Conversation> {
    val matches = SearchText.matcherFor(query.trim())
    return filter { chat -> matches(chat.displayName) || chat.participants.any { !it.isCurrentUser && matches(it.displayName) } }
}

/** What the search found: the chats whose name has the query, then the messages. */
@Composable
private fun Found(state: ChatsUiState, chats: List<Conversation>, openChatId: String?, viewModel: ChatsViewModel) {
    val query = state.searchQuery.trim()
    val messages = state.messageSearchResults
    Column(Modifier.fillMaxSize()) {
        // The right secret code is typed: the one row that opens the hidden list
        if (state.showHiddenChatsRow) HiddenChatsRow(onClick = viewModel::onHiddenChatsRowClicked)
        when {
            state.showSearchFailedState -> ErrorState(
                title = stringResource(R.string.chats_search_failed_title),
                message = stringResource(R.string.error_state_body_device),
                onRetry = viewModel::onRetrySearch,
                modifier = Modifier.fillMaxSize(),
            )
            chats.isEmpty() && messages.isEmpty() -> Said(stringResource(R.string.search_no_results_title), stringResource(R.string.desktop_search_nothing, query))
            else -> RowList {
                if (chats.isNotEmpty()) {
                    section(R.string.chats_screen_title)
                    items(chats, key = { CHAT_KEY + it.id }) { chat ->
                        ChatListRow(
                            conversation = chat,
                            isOpen = chat.id == openChatId,
                            onClick = { viewModel.onConversationClicked(chat.id) },
                            leftMemberNames = state.leftGroupMemberNames[chat.id].orEmpty(),
                            wasRemovedFromGroup = chat.id in state.removedGroupIds,
                            searchQuery = query,
                        )
                    }
                }
                if (messages.isNotEmpty()) {
                    section(R.string.filter_messages)
                    items(messages, key = { MESSAGE_KEY + it.messageId }) { FoundMessageRow(it, query) { viewModel.onMessageSearchResultClicked(it) } }
                }
            }
        }
    }
}

private fun LazyListScope.section(title: Int) = item(key = title) { SectionHeading(stringResource(title)) }

/** The name of a group of rows in a list of the window. */
@Composable
internal fun SectionHeading(text: String) {
    Text(
        text = text,
        style = SectionText,
        color = NyxTheme.colors.contentHint,
        modifier = Modifier.padding(start = 10.dp, top = 10.dp, end = 10.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
internal fun RowList(content: LazyListScope.() -> Unit) {
    val list = rememberLazyListState()
    ScrollbarOverlay(list, Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = content,
        )
    }
}

/** A short text in the middle of the list, a little above its centre. */
@Composable
internal fun Said(title: String, text: String? = null) {
    Column(
        modifier = Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, bottom = 100.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text(
            text = title,
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            letterSpacing = tracked((-0.5).sp),
            color = NyxTheme.colors.content,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (text != null) Text(text = text, style = BodyText, color = NyxTheme.colors.contentSecondary, textAlign = TextAlign.Center)
    }
}
