package com.nyx.nyxchat.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.ConversationActions
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.domain.model.SearchFilter
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.chats.components.NewChatChooserSheet
import com.nyx.nyxchat.ui.components.ARCHIVED_ROW_KEY
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.components.ChatMenuModal
import com.nyx.nyxchat.ui.components.ErrorState
import com.nyx.nyxchat.ui.components.FilterButton
import com.nyx.nyxchat.ui.components.FilterChipRow
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.ListEntryRow
import com.nyx.nyxchat.ui.components.MessageSearchResultItem
import com.nyx.nyxchat.ui.components.PeopleSearchResult
import com.nyx.nyxchat.ui.components.RecentContactsSection
import com.nyx.nyxchat.ui.components.ScrollbarOverlay
import com.nyx.nyxchat.ui.components.SearchEmptyState
import com.nyx.nyxchat.ui.components.SearchFilterButton
import com.nyx.nyxchat.ui.components.SearchHeader
import com.nyx.nyxchat.ui.components.TabHeader
import com.nyx.nyxchat.ui.components.TabHeaderExtras
import com.nyx.nyxchat.ui.components.TabHeaderState
import com.nyx.nyxchat.ui.components.TabScaffold
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.offsetFromTop
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.components.rememberTabHeaderState
import com.nyx.nyxchat.ui.components.stayAtTop
import com.nyx.nyxchat.ui.hidden.HiddenChatsRow
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.platform.EscapeHandler
import com.nyx.nyxchat.ui.platform.LocalChatListSearches
import com.nyx.nyxchat.ui.platform.LocalVisibleChats
import com.nyx.nyxchat.ui.platform.OpenableChat
import com.nyx.nyxchat.ui.platform.rememberScreenReaderOn
import com.nyx.nyxchat.ui.selection.ConversationActionBar
import com.nyx.nyxchat.ui.selection.ConversationSelectionDialogs
import com.nyx.nyxchat.ui.selection.SelectionTopBar
import com.nyx.nyxchat.ui.selection.hasDialog
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/** Key of the pinned note-to-self row in the chat list. */
private const val NOTE_TO_SELF_KEY = "note_to_self"

/** Key of the line a filter with no rows says. */
private const val EMPTY_TEXT_KEY = "empty_text"

/** Prefix of every other row's key, so a conversation id never equals [NOTE_TO_SELF_KEY]. */
private const val CONVERSATION_KEY_PREFIX = "conversation_"

@Composable
fun ChatsScreen(
    navigationHandler: NavigationHandler? = null,
    viewModel: ChatsViewModel = hiltViewModel(),
    moveBanner: ChatMoveBannerViewModel = hiltViewModel(),
    historyBanner: HistoryBannerViewModel = hiltViewModel(),
    modalHazeState: HazeState? = null,
    // Height of the translucent bottom bar this content draws behind, supplied by MainScreen
    bottomContentPadding: Dp = Dimensions.bottomNavHeight,
    onModalStateChanged: ((Boolean) -> Unit)? = null,
    // The way back from Standard, above the list; a phone only, since a linked device never took the offer
    returnRow: @Composable () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val moveProgress by moveBanner.progress.collectAsStateWithLifecycle()
    val selectionState by viewModel.selection.state.collectAsStateWithLifecycle()
    val selectedIds = selectionState.selectedIds
    val isSelecting = selectionState.isSelecting
    val effectiveModalHazeState = modalHazeState ?: remember { HazeState() } // Use provided or fallback

    // The filter row is pulled in by a drag. A chosen filter, a screen reader (the gesture cannot be found
    // by touch exploration) and a window without touch keep it open.
    val filterReveal = rememberSaveable(saver = FilterReveal.Saver) { FilterReveal() }
    val screenReader = rememberScreenReaderOn()
    val filtersLocked = !uiState.shouldShowFilters ||
        uiState.currentFilter != ChatFilter.ALL ||
        screenReader ||
        !viewModel.capabilities.canPullDownFilters
    // The search has a row of its own, hidden each time the search opens, and People is the filter it opens on
    val searchReveal = remember(uiState.isSearchActive) { FilterReveal() }
    val searchFiltersLocked = !uiState.shouldShowSearchFilters ||
        uiState.searchFilter != SearchFilter.PEOPLE ||
        screenReader ||
        !viewModel.capabilities.canPullDownFilters
    val motionReduced = rememberMotionReduced()
    SideEffect {
        filterReveal.locked = filtersLocked
        filterReveal.animated = !motionReduced
        searchReveal.locked = searchFiltersLocked
        searchReveal.animated = !motionReduced
    }
    LaunchedEffect(uiState.currentFilter) {
        if (uiState.currentFilter != ChatFilter.ALL) filterReveal.open()
    }
    LaunchedEffect(uiState.searchFilter, searchReveal) {
        if (uiState.searchFilter != SearchFilter.PEOPLE) searchReveal.open()
    }

    // Notify parent about modal state changes. MainScreen only registers the blur source while a
    // modal is up, so every sheet this screen can raise has to be counted here.
    val anyModalShowing = uiState.chatMenuState.shouldShowModal ||
        selectionState.hasDialog ||
        uiState.showNewChatChooser
    LaunchedEffect(anyModalShowing) {
        onModalStateChanged?.invoke(anyModalShowing)
    }

    // Back leaves selection mode before it leaves the screen
    BackHandler(enabled = isSelecting, onBack = viewModel.selection::exit)
    EscapeHandler(enabled = uiState.isSearchActive && !isSelecting, onEscape = viewModel::onSearchDeactivated)

    val searches = LocalChatListSearches.current
    LaunchedEffect(searches) {
        searches.collect {
            viewModel.onSearchActivated()
            viewModel.onSearchFilterSelected(SearchFilter.MESSAGES)
        }
    }
    LocalVisibleChats.current?.let { visibleChats ->
        LaunchedEffect(visibleChats, uiState.noteToSelf, uiState.filteredConversations) {
            visibleChats.show(
                listOfNotNull(uiState.noteToSelf?.let { OpenableChat(it.id, viewModel::onNoteToSelfClicked) }) +
                    uiState.filteredConversations.map { OpenableChat(it.id) { viewModel.onConversationClicked(it.id) } },
            )
        }
    }

    // Back on this list, or any return to it, closes the hidden list for good
    LifecycleResumeEffect(Unit) {
        viewModel.onChatListShown()
        onPauseOrDispose { }
    }

    GlassScene {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NyxTheme.colors.background)
                .then(
                    if (anyModalShowing) {
                        Modifier.hazeSource(effectiveModalHazeState)
                    } else {
                        Modifier
                    },
                ),
        ) {
            // The conversations outside the search, whose scrolling the header follows; the search has a bar of its own
            val chatList = if (uiState.isSearchActive) null else rememberLazyListState()
            val showsConversations = !uiState.isSearchActive && !uiState.showLoadFailedState && uiState.shouldShowConversations
            val header = rememberTabHeaderState(collapses = !uiState.isSearchActive) {
                if (showsConversations) chatList?.offsetFromTop() ?: 0 else 0
            }
            TabScaffold(
                state = header,
                modifier = Modifier.nestedScroll(if (uiState.isSearchActive) searchReveal else filterReveal),
                header = {
                    if (uiState.isSearchActive) {
                        if (isSelecting) {
                            SelectionTopBar(
                                count = selectionState.count,
                                onExit = viewModel.selection::exit,
                                onSelectAll = viewModel::onSelectAllClicked,
                            )
                        } else {
                            SearchHeader(
                                query = uiState.searchQuery,
                                onQueryChange = viewModel::onSearchQueryChanged,
                                onBack = viewModel::onSearchDeactivated,
                                onSubmit = viewModel::onSearchSubmitted,
                            )
                        }
                    } else {
                        TabHeader(
                            title = stringResource(R.string.chats_screen_title),
                            state = header,
                            selection = if (isSelecting) {
                                {
                                    SelectionTopBar(
                                        count = selectionState.count,
                                        onExit = viewModel.selection::exit,
                                        onSelectAll = viewModel::onSelectAllClicked,
                                    )
                                }
                            } else {
                                null
                            },
                            actions = { SearchButton(viewModel::onSearchActivated) },
                        )
                    }

                    // The right secret code is typed: the one row that opens the hidden list
                    if (uiState.isSearchActive && uiState.showHiddenChatsRow && !isSelecting) {
                        HiddenChatsRow(onClick = viewModel::onHiddenChatsRowClicked)
                    }

                    if (uiState.shouldShowSearchFilters) {
                        Box(Modifier.filterReveal(searchReveal, searchFiltersLocked)) {
                            SearchFiltersSection(
                                currentFilter = uiState.searchFilter,
                                availableFilters = uiState.availableSearchFilters,
                                onFilterSelected = viewModel::onSearchFilterSelected,
                            )
                        }
                    }

                    // The way back from Standard stays while rows are picked, so no row moves under the finger
                    if (!uiState.isSearchActive) {
                        TabHeaderExtras(header) { returnRow() }
                    }

                    if (showsConversations) {
                        TabHeaderExtras(header) {
                            HistoryBanner(
                                historyBanner,
                                waiting = R.string.linked_history_banner,
                                onTap = R.string.linked_history_on_tap,
                                asking = R.string.linked_history_waiting,
                                noSpace = R.string.backup_error_no_space,
                            )
                            moveProgress?.let { progress ->
                                val banner = when {
                                    progress.back && progress.onlyWaiting -> R.string.max_anonymity_list_banner_back_waiting
                                    progress.back -> R.string.max_anonymity_list_banner_back
                                    progress.onlyWaiting -> R.string.max_anonymity_list_banner_waiting
                                    else -> R.string.max_anonymity_list_banner
                                }
                                WhistleBanner(message = stringResource(banner, progress.moved, progress.total))
                            }
                            if (uiState.shouldShowFilters) {
                                Box(Modifier.filterReveal(filterReveal, filtersLocked)) {
                                    FiltersSection(
                                        currentFilter = uiState.currentFilter,
                                        onFilterSelected = viewModel::onFilterSelected,
                                    )
                                }
                            }
                        }
                    }
                },
            ) {
                when {
                    uiState.showSearchFailedState -> {
                        // The search itself failed: not "no results", and the same query can be asked again
                        LoadFailedSection(
                            title = stringResource(R.string.chats_search_failed_title),
                            message = stringResource(R.string.error_state_body_device),
                            onRetry = viewModel::onRetrySearch,
                        )
                    }
                    uiState.showSearchEmptyState -> {
                        SearchEmptyState(
                            query = uiState.searchQuery,
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                        )
                    }
                    uiState.shouldShowRecentContacts -> {
                        RecentContactsSection(
                            recentContacts = uiState.recentContacts,
                            onContactClick = viewModel::onContactClicked,
                            onContactLongClick = viewModel::onRecentContactLongPressed,
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 30.dp),
                        )
                    }
                    uiState.shouldShowPeopleResults -> {
                        PeopleSearchResultsSection(
                            searchResults = uiState.searchResults,
                            searchQuery = uiState.searchQuery,
                            onContactClick = viewModel::onContactClicked,
                        )
                    }
                    uiState.shouldShowMessageSearchResults -> {
                        MessageSearchResultsSection(
                            searchResults = uiState.messageSearchResults,
                            searchQuery = uiState.searchQuery,
                            onResultClick = viewModel::onMessageSearchResultClicked,
                        )
                    }
                    uiState.isSearchActive -> {
                        ConversationsSection(
                            conversations = uiState.filteredConversations,
                            leftGroupMemberNames = uiState.leftGroupMemberNames,
                            removedGroupIds = uiState.removedGroupIds,
                            isLoading = uiState.isLoadingConversations,
                            noteToSelf = uiState.noteToSelf,
                            onNoteToSelfClick = viewModel::onNoteToSelfClicked,
                            onNoteToSelfLongClick = viewModel::onConversationLongPressed.takeIf { uiState.noteToSelfExists },
                            onConversationClick = viewModel::onConversationClicked,
                            onConversationLongClick = viewModel::onConversationLongPressed,
                            selectedIds = selectedIds,
                            header = header,
                            searchQuery = uiState.searchQuery, // Pass search query for highlighting
                            bottomContentPadding = bottomContentPadding,
                        )
                    }
                    uiState.showLoadFailedState -> {
                        // The list could not be read and none was held: not "no chats"
                        LoadFailedSection(
                            title = stringResource(R.string.error_state_chats_title),
                            message = stringResource(R.string.error_state_body_device),
                            onRetry = viewModel::onRetryLoadConversations,
                            modifier = Modifier.padding(header.contentPadding()),
                        )
                    }
                    uiState.shouldShowFullEmptyState -> {
                        EmptyStateSection(
                            modifier = Modifier.padding(header.contentPadding()),
                        )
                    }
                    uiState.shouldShowConversations -> {
                        ConversationsSection(
                            conversations = uiState.filteredConversations,
                            leftGroupMemberNames = uiState.leftGroupMemberNames,
                            removedGroupIds = uiState.removedGroupIds,
                            isLoading = uiState.isLoadingConversations,
                            noteToSelf = uiState.noteToSelf,
                            onNoteToSelfClick = viewModel::onNoteToSelfClicked,
                            onNoteToSelfLongClick = viewModel::onConversationLongPressed.takeIf { uiState.noteToSelfExists },
                            onConversationClick = viewModel::onConversationClicked,
                            onConversationLongClick = viewModel::onConversationLongPressed,
                            selectedIds = selectedIds,
                            header = header,
                            listState = chatList ?: rememberLazyListState(),
                            searchQuery = uiState.searchQuery,
                            bottomContentPadding = bottomContentPadding,
                            emptyText = stringResource(R.string.filter_unread_empty).takeIf { uiState.currentFilter == ChatFilter.UNREAD },
                            archivedCount = uiState.archivedCount,
                            onArchivedClick = viewModel::onArchivedChatsRowClicked,
                        )
                    }
                    else -> {
                        if (uiState.isLoadingConversations) {
                            Box(
                                modifier = Modifier
                                    .padding(header.contentPadding())
                                    .fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    color = NyxTheme.colors.content.copy(alpha = 0.7f),
                                )
                            }
                        } else {
                            EmptyStateSection(
                                modifier = Modifier.padding(header.contentPadding()),
                            )
                        }
                    }
                }
            }

            // The actions of the selection, above the translucent nav bar
            if (isSelecting) {
                ConversationActionBar(
                    actions = selectionState.actions,
                    onAction = viewModel.selection::onAction,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomContentPadding),
                )
            }

            if (!isSelecting) {
                GlassButton(
                    text = "",
                    onClick = viewModel::onStartNewChat,
                    icon = NyxIcons.MessageCirclePlus,
                    iconSizeOverride = 32.dp,
                    contentDescription = stringResource(R.string.content_desc_new_conversation),
                    modifier = Modifier
                        .testTag(NyxTestTags.NEW_CONVERSATION_FAB)
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp, bottom = bottomContentPadding + Dimensions.bottomBarFabSpacing)
                        .then(
                            if (uiState.chatMenuState.shouldShowModal || selectionState.hasDialog) {
                                Modifier.glassBlur(effectiveModalHazeState)
                            } else {
                                Modifier
                            },
                        ),
                    isRound = true,
                    size = ButtonSize.Large,
                )
            }
        }
    }

    // The new-conversation chooser, the same sheet as on the Whistles tab - opened by the FAB
    if (uiState.showNewChatChooser) {
        NewChatChooserSheet(
            onDismiss = viewModel::onNewChatChooserDismissed,
            onNewChatClick = viewModel::onNewDirectChatSelected,
            onNewGroupClick = viewModel::onNewGroupSelected,
            onNewWhistleClick = viewModel::onNewWhistleSelected,
            onNoteToSelfClick = viewModel::onNewNoteToSelfSelected,
            capabilities = viewModel.capabilities,
            hazeState = effectiveModalHazeState,
        )
    }

    // The sheet of a recent contact's conversation: the same actions as the selection bar
    if (uiState.chatMenuState.shouldShowModal) {
        uiState.chatMenuState.selectedConversation?.let { conversation ->
            ChatMenuModal(
                conversation = conversation,
                onDismiss = viewModel::onChatMenuDismissed,
                actions = ConversationActions.available(listOf(conversation)),
                onConversationActionClick = viewModel::onChatMenuActionClicked,
                hazeState = effectiveModalHazeState, // Use modal HazeState for blur
            )
        }
    }

    // The PIN step-up, the one confirmation and the sheet for a new secret code
    ConversationSelectionDialogs(selection = viewModel.selection, hazeState = effectiveModalHazeState)
}

// Always there: the secret code is typed in this search, so the header must look the same whether or not a
// conversation is visible.
@Composable
private fun SearchButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        NyxIcon(
            glyph = NyxIcons.Search,
            contentDescription = stringResource(R.string.search_conversations),
            modifier = Modifier.size(24.dp),
            tint = NyxTheme.colors.content,
        )
    }
}

/**
 * Filter buttons section
 */
@Composable
private fun FiltersSection(
    currentFilter: ChatFilter,
    onFilterSelected: (ChatFilter) -> Unit,
) {
    FilterChipRow {
        ChatFilter.values().forEach { filter ->
            FilterButton(
                filter = filter,
                isSelected = currentFilter == filter,
                onClick = onFilterSelected,
            )
        }
    }
}

/**
 * Conversations list section with scrollable list
 */
@Composable
private fun ConversationsSection(
    conversations: List<com.nyx.nyxchat.domain.model.Conversation>,
    leftGroupMemberNames: Map<String, Map<String, String>>,
    removedGroupIds: Set<String>,
    isLoading: Boolean,
    noteToSelf: com.nyx.nyxchat.domain.model.Conversation?,
    onNoteToSelfClick: () -> Unit,
    onNoteToSelfLongClick: ((com.nyx.nyxchat.domain.model.Conversation) -> Unit)?,
    onConversationClick: (String) -> Unit,
    onConversationLongClick: (com.nyx.nyxchat.domain.model.Conversation) -> Unit,
    selectedIds: Set<String>,
    header: TabHeaderState,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    searchQuery: String = "", // Add search query for highlighting
    bottomContentPadding: Dp = Dimensions.bottomNavHeight,
    emptyText: String? = null,
    archivedCount: Int = 0,
    onArchivedClick: () -> Unit = {},
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.padding(header.contentPadding()).padding(40.dp),
                color = NyxTheme.colors.content.copy(alpha = 0.7f),
            )
        } else {
            listState.stayAtTop(header)
            GlassBackdrop(Modifier.fillMaxSize()) {
                ScrollbarOverlay(listState) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = listState,
                        contentPadding = header.contentPadding(
                            top = 10.dp,
                            // Clears the translucent nav bar the list scrolls behind
                            bottom = bottomContentPadding + Dimensions.bottomBarContentSpacing,
                        ),
                    ) {
                        // Pinned above every conversation. Keys are prefixed, so no conversation id, which
                        // a peer can choose for a group, can take the note's key or another row's.
                        noteToSelf?.let { note ->
                            item(key = NOTE_TO_SELF_KEY) {
                                ChatItem(
                                    conversation = note,
                                    onClick = { onNoteToSelfClick() },
                                    onLongClick = onNoteToSelfLongClick,
                                    isSelected = note.id in selectedIds,
                                )
                            }
                        }
                        if (conversations.isEmpty() && emptyText != null) {
                            item(key = EMPTY_TEXT_KEY) {
                                Text(
                                    text = emptyText,
                                    fontSize = 16.sp,
                                    color = NyxTheme.colors.contentSecondary,
                                    textAlign = TextAlign.Center,
                                    fontFamily = Inter,
                                    modifier = Modifier.fillMaxWidth().padding(Dimensions.emptyStatePadding),
                                )
                            }
                        }
                        items(
                            items = conversations,
                            key = { "$CONVERSATION_KEY_PREFIX${it.id}" },
                        ) { conversation ->
                            ChatItem(
                                conversation = conversation,
                                leftMemberNames = leftGroupMemberNames[conversation.id].orEmpty(),
                                wasRemovedFromGroup = conversation.id in removedGroupIds,
                                onClick = onConversationClick,
                                onLongClick = onConversationLongClick,
                                searchQuery = searchQuery,
                                isSelected = conversation.id in selectedIds,
                            )
                        }
                        if (archivedCount > 0) {
                            item(key = ARCHIVED_ROW_KEY) {
                                ListEntryRow(
                                    icon = NyxIcons.Archive,
                                    label = stringResource(R.string.archived_row_title, archivedCount),
                                    onClick = onArchivedClick,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A read that failed, with a retry, where the list or the search results would be. Not the empty
 * state: an error says the answer is unknown, and "no chats" would claim there are none.
 */
@Composable
private fun LoadFailedSection(
    title: String,
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ErrorState(title = title, message = message, onRetry = onRetry, modifier = modifier)
}

/**
 * Empty state section - shows when no conversations exist
 */
@Composable
private fun EmptyStateSection(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(40.dp),
        ) {
            NyxIcon(
                glyph = NyxIcons.MessagesOff,
                modifier = Modifier.size(40.dp),
                contentDescription = stringResource(R.string.content_desc_no_chats),
                tint = NyxTheme.colors.content,
            )

            Text(
                text = stringResource(R.string.chats_empty_title),
                fontSize = 24.sp,
                color = NyxTheme.colors.content,
                fontWeight = FontWeight.Normal,
                letterSpacing = tracked((-1.2).sp),
                textAlign = TextAlign.Center,
                fontFamily = BricolageGrotesque,
            )

            Text(
                text = stringResource(R.string.chats_empty_subtitle),
                fontSize = 16.sp,
                color = NyxTheme.colors.contentSecondary,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                fontFamily = Inter,
            )
        }
    }
}

/**
 * Search filter buttons section - shows only relevant filters based on available data
 * - Always shows PEOPLE for contact search
 * - Shows MESSAGES only if user has direct messages
 * - Shows GROUPS only if user has group conversations
 */
@Composable
private fun SearchFiltersSection(
    currentFilter: SearchFilter,
    availableFilters: List<SearchFilter>,
    onFilterSelected: (SearchFilter) -> Unit,
) {
    FilterChipRow {
        availableFilters.forEach { filter ->
            SearchFilterButton(
                searchFilter = filter,
                isSelected = currentFilter == filter,
                onClick = onFilterSelected,
            )
        }
    }
}

/**
 * People search results section - displays matching people with highlighting
 */
@Composable
private fun PeopleSearchResultsSection(
    searchResults: List<com.nyx.nyxchat.domain.model.RecentContact>,
    searchQuery: String,
    onContactClick: (com.nyx.nyxchat.domain.model.RecentContact) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 30.dp),
        verticalArrangement = Arrangement.spacedBy(30.dp),
    ) {
        items(
            items = searchResults,
            key = { contact -> contact.userId },
        ) { contact ->
            PeopleSearchResult(
                contact = contact,
                searchQuery = searchQuery,
                onContactClick = onContactClick,
            )
        }
    }
}

/**
 * Message search results section - displays messages matching the search query
 * Shows conversation context, sender name, and highlighted message snippet
 */
@Composable
private fun MessageSearchResultsSection(
    searchResults: List<MessageSearchResult>,
    searchQuery: String,
    onResultClick: (MessageSearchResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(vertical = 10.dp, horizontal = 0.dp),
    ) {
        items(
            items = searchResults,
            key = { it.messageId },
        ) { result ->
            MessageSearchResultItem(
                result = result,
                // The search ran on the trimmed query, so the snippet marks that
                searchQuery = searchQuery.trim(),
                onClick = onResultClick,
            )
        }
    }
}
