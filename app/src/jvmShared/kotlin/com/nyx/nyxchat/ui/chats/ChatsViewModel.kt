package com.nyx.nyxchat.ui.chats

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chats.usecase.FilterConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.chats.usecase.SearchConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.GetConversationForContactUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.GetLeftGroupMemberNamesUseCase
import com.nyx.nyxchat.domain.hidden.HiddenCodePolicy
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.ChatMenuUiState
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.domain.model.SearchFilter
import com.nyx.nyxchat.domain.search.usecase.GetRecentContactsUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchMessagesUseCase
import com.nyx.nyxchat.domain.search.usecase.SearchPeopleUseCase
import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for ChatsScreen following Clean Architecture + MVVM pattern
 *
 * Business Logic:
 * 1. Load user profile for greeting
 * 2. Load conversations list with filtering and search
 * 3. Handle filter changes (All, Messages, Groups)
 * 4. Handle search functionality
 * 5. Handle empty state when no conversations exist
 * 6. Handle start new chat action
 * 7. Pin the note to self above the list, and create it the first time it is opened
 * 8. Select conversations with a long press and act on them together ([selection])
 * 9. Offer the hidden chats' row when the search query is the secret code, which no other query can tell
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class ChatsViewModel @Inject constructor(
    private val getUserProfileUseCase: GetUserProfileUseCase,
    private val getConversationsUseCase: GetConversationsUseCase,
    private val filterConversationsUseCase: FilterConversationsUseCase,
    private val searchConversationsUseCase: SearchConversationsUseCase,
    private val getRecentContactsUseCase: GetRecentContactsUseCase,
    private val searchPeopleUseCase: SearchPeopleUseCase,
    private val searchMessagesUseCase: SearchMessagesUseCase,
    private val getConversationForContactUseCase: GetConversationForContactUseCase,
    private val getLeftGroupMemberNamesUseCase: GetLeftGroupMemberNamesUseCase,
    private val getGroupsWeWereRemovedFromUseCase: GetGroupsWeWereRemovedFromUseCase,
    private val navigationHandler: NavigationHandler,
    private val newConversationRoutes: NewConversationRoutes,
    private val matchHiddenCodeUseCase: MatchHiddenCodeUseCase,
    private val hiddenReveal: HiddenReveal,
    selectionFactory: ConversationSelectionFactory,
    val capabilities: PlatformCapabilities,
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(ChatsUiState())
    val uiState: StateFlow<ChatsUiState> = _uiState.asStateFlow()

    /** The multi-select of the list; its state is its own flow, so the list state carries nothing of it. */
    val selection = selectionFactory.create(viewModelScope)

    // Private state flows for filter and search
    private val currentFilter = MutableStateFlow(ChatFilter.ALL)
    private val searchQuery = MutableStateFlow("")

    /** The user submitted the search from the keyboard ([onSearchSubmitted]). */
    private val searchSubmits = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val isSearchActive = MutableStateFlow(false)
    private val allConversations = MutableStateFlow<List<Conversation>>(emptyList())

    /** Every conversation the list is made of, whatever its filter and search hold. No hidden chat is among them. */
    val conversations: StateFlow<List<Conversation>> = allConversations.asStateFlow()

    // Search-specific state
    private val searchFilter = MutableStateFlow(SearchFilter.PEOPLE)
    private val recentContacts = MutableStateFlow<List<RecentContact>>(emptyList())
    private val searchResults = MutableStateFlow<List<RecentContact>>(emptyList())
    private val messageSearchResults = MutableStateFlow<List<MessageSearchResult>>(emptyList())

    // Whether the last search of each kind failed, and a counter that runs the same query again
    private val peopleSearchFailed = MutableStateFlow(false)
    private val messageSearchFailed = MutableStateFlow(false)
    private val searchRetry = MutableStateFlow(0)

    /** The conversations the unread filter showed since it was chosen. Touched by the filtering collector only. */
    private val unreadStayIds = HashSet<String>()

    /** The collection of the conversation list, replaced when it is started again. */
    private var conversationsJob: Job? = null

    /** Whether a tap on a contact is still looking up its conversation ([onContactClicked]). Main thread only. */
    private var isOpeningContact = false

    companion object {
        private const val TAG = "ChatsViewModel"
        private const val SEARCH_DEBOUNCE_DELAY = 300L // 300ms debounce delay

        /** How long a 4 to 8 digit query must stay unchanged before it counts as a guess at the secret code. */
        private const val CODE_HOLD_DELAY = 800L
    }

    init {
        loadData()
        setupFiltering()
        loadRecentContacts()
        setupSearchFiltering()
        setupMessageSearchFiltering()
        setupHiddenCodeCheck()
    }

    private fun loadData() {
        loadUserProfile()
        loadConversations()
        loadLeftGroupMemberNames()
        loadGroupsWeWereRemovedFrom()
    }

    private fun setupFiltering() {
        viewModelScope.launch {
            // Debounced search query for performance
            val debouncedSearchQuery = searchQuery
                .debounce(SEARCH_DEBOUNCE_DELAY)
                .distinctUntilChanged()

            combine(
                allConversations,
                currentFilter,
                debouncedSearchQuery,
                isSearchActive,
                searchFilter,
            ) { conversations, filter, searchQuery, isSearchActive, searchFilter ->
                // Determine which filter to use based on context
                val effectiveFilter = if (isSearchActive) {
                    // When search is active, use the search filter type
                    when (searchFilter) {
                        SearchFilter.MESSAGES -> ChatFilter.MESSAGES
                        SearchFilter.GROUPS -> ChatFilter.GROUPS
                        SearchFilter.PEOPLE, SearchFilter.EVERYTHING -> ChatFilter.ALL // People search doesn't filter conversations
                    }
                } else {
                    filter
                }

                // Use search query only when search is active and query is not blank
                val effectiveSearchQuery = if (isSearchActive && searchQuery.isNotBlank()) {
                    searchQuery
                } else {
                    null
                }

                // The unread filter keeps a row that was read after the filter was chosen, so rows do not vanish under the finger
                if (filter == ChatFilter.UNREAD) unreadStayIds += conversations.filter { it.hasUnreadMessages }.map { it.id } else unreadStayIds.clear()
                val filtered = filterConversationsUseCase(conversations, effectiveFilter, effectiveSearchQuery, unreadStayIds)
                // Pinned above the list on the unfiltered one, not part of what the filters narrow:
                // the row that is stored when the note exists, a stand-in until its first open
                val pinned = if (!isSearchActive && filter == ChatFilter.ALL) {
                    conversations.firstOrNull { it.isNoteToSelf } ?: Conversation.noteToSelf()
                } else {
                    null
                }
                filtered to pinned
            }.collect { (filteredConversations, pinnedNote) ->
                _uiState.value = _uiState.value.copy(
                    filteredConversations = filteredConversations,
                    noteToSelf = pinnedNote,
                    currentFilter = currentFilter.value,
                    searchQuery = searchQuery.value,
                    isSearchActive = isSearchActive.value,
                )
            }
        }
    }

    private fun loadUserProfile() {
        viewModelScope.launch {
            try {
                when (val result = getUserProfileUseCase()) {
                    is GetUserProfileUseCase.Result.Success -> {
                        _uiState.value = _uiState.value.copy(
                            displayName = result.user.displayName,
                            isLoadingUser = false,
                        )
                    }
                    is GetUserProfileUseCase.Result.NoUser -> {
                        // No name on file: the screen shows none, and nothing invents one
                        _uiState.value = _uiState.value.copy(
                            displayName = "",
                            isLoadingUser = false,
                        )
                    }
                }
            } catch (e: Exception) {
                // Log error but don't show banner for expected initialization failures
                Logger.w(TAG, "Failed to load user profile during initialization: ${e.javaClass.simpleName}")
                _uiState.value = _uiState.value.copy(
                    displayName = "",
                    isLoadingUser = false,
                )
            }
        }
    }

    /**
     * Follows the conversation list. A stream that fails keeps the list the screen already shows
     * and raises [ChatsUiState.conversationsLoadFailed] with a banner whose retry starts the
     * collection again, so a failed read is never the "no chats" of an empty list.
     */
    private fun loadConversations() {
        conversationsJob?.cancel()
        conversationsJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingConversations = true)

            getConversationsUseCase()
                .catch { throwable ->
                    // The type only: the stream's error can quote what it failed on
                    Logger.w(TAG, "Failed to load conversations: ${throwable.javaClass.simpleName}")
                    _uiState.value = _uiState.value.copy(
                        isLoadingConversations = false,
                        conversationsLoadFailed = true,
                    )
                    showBanner(
                        AppError.ActionFailed(message = "Conversation list failed", messageResId = R.string.error_chats_load_failed, cause = throwable),
                        action = ::loadConversations,
                    )
                }
                .collect { conversations ->
                    selection.onRowsChanged(conversations)
                    // Count direct messages vs groups for smart filter display
                    val (archived, listed) = conversations
                        .filter { it.type == ConversationType.DIRECT || it.type == ConversationType.GROUP }
                        .partition { it.isArchived }
                    val directCount = listed.count { it.type == ConversationType.DIRECT }
                    val groupsCount = listed.count { it.type == ConversationType.GROUP }
                    val noteCount = conversations.count { it.type == ConversationType.NOTE_TO_SELF }

                    _uiState.value = _uiState.value.copy(
                        isLoadingConversations = false,
                        conversationsLoadFailed = false,
                        directMessageCount = directCount,
                        groupCount = groupsCount,
                        archivedCount = archived.size,
                        hasUnread = listed.any { it.hasUnreadMessages },
                        noteToSelfCount = noteCount,
                    )
                    allConversations.value = conversations
                }
        }
    }

    /**
     * Follows the names of the members who left each group: they are no longer participants, and a
     * group row's preview still names its last message's sender by them.
     */
    private fun loadLeftGroupMemberNames() {
        viewModelScope.launch {
            getLeftGroupMemberNamesUseCase()
                .catch { throwable ->
                    Logger.w(TAG, "Left group member stream failed: ${throwable.javaClass.simpleName}")
                    emit(emptyMap())
                }
                .collect { names ->
                    _uiState.value = _uiState.value.copy(leftGroupMemberNames = names)
                }
        }
    }

    /**
     * Follows the groups whose creator removed us (`docs/protocols/groups.md`, "Leaving and removal"): their row says
     * "Removed" where a group we left says "Left".
     */
    private fun loadGroupsWeWereRemovedFrom() {
        viewModelScope.launch {
            getGroupsWeWereRemovedFromUseCase()
                .catch { throwable ->
                    Logger.w(TAG, "Removed group stream failed: ${throwable.javaClass.simpleName}")
                    emit(emptySet())
                }
                .collect { groupIds ->
                    _uiState.value = _uiState.value.copy(removedGroupIds = groupIds)
                }
        }
    }

    private fun loadRecentContacts() {
        viewModelScope.launch {
            getRecentContactsUseCase()
                .catch { throwable ->
                    // Log error but don't show banner for expected initialization failures
                    Logger.w(TAG, "Failed to load recent contacts during initialization: ${throwable.javaClass.simpleName}")
                    recentContacts.value = emptyList()
                }
                .collect { contacts ->
                    recentContacts.value = contacts
                    updateUiState()
                }
        }
    }

    /**
     * Follows the People search: the stream of the latest query, replaced as the query, the filter
     * or the search mode changes. The stream is Room's live query over the conversations and never
     * ends, so it is switched away from ([flatMapLatest]) rather than collected to its end: waiting
     * for it would leave every query after the first unanswered.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun setupSearchFiltering() {
        viewModelScope.launch {
            val debouncedSearchQuery = searchQuery
                .debounce(SEARCH_DEBOUNCE_DELAY)
                .distinctUntilChanged()

            combine(
                searchFilter,
                debouncedSearchQuery,
                isSearchActive,
                searchRetry,
            ) { searchFilter, searchQuery, isSearchActive, _ ->
                Triple(searchFilter, searchQuery.trim(), isSearchActive)
            }
                .flatMapLatest { (searchFilter, searchQuery, isSearchActive) ->
                    peopleSearchFailed.value = false
                    if (isSearchActive && searchQuery.isNotBlank() && searchFilter == SearchFilter.PEOPLE) {
                        searchPeopleUseCase(SearchPeopleUseCase.Params(searchQuery)).catch { throwable ->
                            // The search says it failed: an empty answer here would read as "no results"
                            Logger.w(TAG, "Search people flow error: ${throwable.javaClass.simpleName}")
                            peopleSearchFailed.value = true
                            emit(emptyList())
                        }
                    } else {
                        flowOf(emptyList())
                    }
                }
                .collect { results ->
                    searchResults.value = results
                    updateUiState()
                }
        }
    }

    /**
     * Setup message search filtering for MESSAGES and GROUPS search filters.
     * Searches through all message content, not just last message. Like [setupSearchFiltering],
     * each new query or filter replaces the search before it, whether or not that one has ended.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun setupMessageSearchFiltering() {
        viewModelScope.launch {
            val debouncedSearchQuery = searchQuery
                .debounce(SEARCH_DEBOUNCE_DELAY)
                .distinctUntilChanged()

            combine(
                searchFilter,
                debouncedSearchQuery,
                isSearchActive,
                searchRetry,
            ) { searchFilter, searchQuery, isSearchActive, _ ->
                Triple(searchFilter, searchQuery.trim(), isSearchActive)
            }
                .flatMapLatest { (searchFilter, searchQuery, isSearchActive) ->
                    messageSearchFailed.value = false
                    // People are searched on their own stream
                    if (isSearchActive && searchQuery.isNotBlank() && searchFilter != SearchFilter.PEOPLE) {
                        val conversationType = when (searchFilter) {
                            SearchFilter.MESSAGES -> ConversationType.DIRECT
                            SearchFilter.GROUPS -> ConversationType.GROUP
                            else -> null
                        }
                        searchMessagesUseCase(SearchMessagesUseCase.Params(searchQuery, conversationType)).catch { throwable ->
                            Logger.w(TAG, "Message search flow error: ${throwable.javaClass.simpleName}")
                            messageSearchFailed.value = true
                            emit(emptyList())
                        }
                    } else {
                        flowOf(emptyList())
                    }
                }
                .collect { results ->
                    messageSearchResults.value = results
                    updateUiState()
                }
        }
    }

    /**
     * Asks whether the query is the secret code, for every non-blank query and whatever its shape,
     * on its own stream beside the three searches above. Those never see the answer, so a wrong
     * code behaves exactly like any other search; a right one only adds the "Hidden chats" row
     * ([ChatsUiState.showHiddenChatsRow]), which lasts as long as the query stays what was checked
     * and is dropped on any edit.
     *
     * A query shaped like a code (4 to 8 digits) is a guess that counts against the budget, so it
     * is asked only once the field has held that exact value for [CODE_HOLD_DELAY], or when the
     * user submits the search ([onSearchSubmitted]). The prefixes of a phone number typed into the
     * field pass through and cost nothing. Any other query is asked after the search debounce, as
     * before; it can never count.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun setupHiddenCodeCheck() {
        viewModelScope.launch {
            val settled = searchQuery.transformLatest { raw ->
                val query = raw.trim()
                delay(if (HiddenCodePolicy.isValid(query)) CODE_HOLD_DELAY else SEARCH_DEBOUNCE_DELAY)
                emit(query)
            }
            val submitted = searchSubmits.map { searchQuery.value.trim() }

            merge(settled, submitted)
                .mapLatest { query ->
                    val isCode = isSearchActive.value && query.isNotBlank() && matchHiddenCodeUseCase(query)
                    // Still the query on screen: an edit made while the answer was coming drops it
                    isCode && isSearchActive.value && searchQuery.value.trim() == query
                }
                .collect { isCode -> _uiState.update { it.copy(showHiddenChatsRow = isCode) } }
        }
    }

    private fun updateUiState() {
        _uiState.value = _uiState.value.copy(
            filteredConversations = _uiState.value.filteredConversations,
            currentFilter = currentFilter.value,
            searchQuery = searchQuery.value,
            isSearchActive = isSearchActive.value,
            searchFilter = searchFilter.value,
            recentContacts = recentContacts.value,
            searchResults = searchResults.value,
            messageSearchResults = messageSearchResults.value,
            searchFailed = when (searchFilter.value) {
                SearchFilter.PEOPLE -> peopleSearchFailed.value
                SearchFilter.MESSAGES, SearchFilter.GROUPS, SearchFilter.EVERYTHING -> messageSearchFailed.value
            },
        )
    }

    /** The retry of a failed search: the same query, asked again. */
    fun onRetrySearch() {
        searchRetry.update { it + 1 }
    }

    /**
     * Handle filter selection change
     */
    fun onFilterSelected(filter: ChatFilter) {
        currentFilter.value = filter
    }

    /**
     * Handle search filter selection change (Messages/Groups/People)
     */
    fun onSearchFilterSelected(searchFilter: SearchFilter) {
        this.searchFilter.value = searchFilter
        updateUiState()
    }

    /**
     * Activate search mode
     */
    fun onSearchActivated() {
        isSearchActive.value = true
        // IMMEDIATE UI update
        _uiState.value = _uiState.value.copy(
            isSearchActive = true,
        )
    }

    /**
     * Deactivate search mode and clear search
     */
    fun onSearchDeactivated() {
        isSearchActive.value = false
        searchQuery.value = ""
        // IMMEDIATE UI update
        _uiState.value = _uiState.value.copy(
            isSearchActive = false,
            searchQuery = "",
            showHiddenChatsRow = false,
        )
    }

    /**
     * Handle search query change with debouncing
     */
    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
        // IMMEDIATE UI update - don't wait for debounced flow!
        _uiState.value = _uiState.value.copy(
            searchQuery = query,
            showHiddenChatsRow = false,
        )
    }

    /** The user pressed search on the keyboard: a code-shaped query is asked now instead of after the hold. */
    fun onSearchSubmitted() {
        searchSubmits.tryEmit(Unit)
    }

    /**
     * Clear search query but keep search active
     */
    fun onClearSearch() {
        searchQuery.value = ""
        // IMMEDIATE UI update
        _uiState.value = _uiState.value.copy(
            searchQuery = "",
            showHiddenChatsRow = false,
        )
    }

    /** The "Archived" row was tapped: the archive opens, single-top like the other lists. */
    fun onArchivedChatsRowClicked() {
        navigationHandler.navigate(Destinations.archivedChatsRoute(whistles = false)) { launchSingleTop = true }
    }

    /**
     * The "Hidden chats" row was tapped: the hidden list is revealed, the search is closed and
     * cleared, and the list opens. Single-top, so a double tap opens it once.
     */
    fun onHiddenChatsRowClicked() {
        hiddenReveal.reveal()
        onSearchDeactivated()
        navigationHandler.navigate(Destinations.HIDDEN_CHATS) { launchSingleTop = true }
    }

    /** The chat list is on screen: whatever the hidden list was showing is concealed again. */
    fun onChatListShown() {
        hiddenReveal.conceal()
    }

    /**
     * Opens the tapped conversation row's chat. Single-top, so a double tap opens it once: the
     * second navigate finds the chat already on top and reuses it. While the list is selecting, a
     * tap toggles the row instead.
     */
    fun onConversationClicked(conversationId: String) {
        // In selection mode a tap toggles the row
        allConversations.value.firstOrNull { it.id == conversationId }?.let { if (selection.onRowTap(it)) return }
        navigationHandler.navigate(Destinations.chatRoute(conversationId)) {
            launchSingleTop = true
        }
    }

    /**
     * Opens the chat of a message search result, scrolled to that message. Single-top, as
     * [onConversationClicked], so a double tap opens it once.
     */
    fun onMessageSearchResultClicked(result: MessageSearchResult) {
        navigationHandler.navigate(Destinations.chatRouteWithMessage(result.conversationId, result.messageId)) {
            launchSingleTop = true
        }
    }

    /**
     * Opens the note to self, creating its conversation the first time. A tap while the first one
     * is still being answered is ignored ([NewConversationRoutes.openNoteToSelf]). A failure to
     * create it opens nothing.
     */
    fun onNoteToSelfClicked() {
        if (selection.state.value.isSelecting) {
            // The stand-in row, before the note exists, cannot be selected
            _uiState.value.noteToSelf?.takeIf { _uiState.value.noteToSelfExists }?.let { selection.onRowTap(it) }
            return
        }
        openNoteToSelf()
    }

    /**
     * A tap on the reminder of a note: opens the Note to self chat at that note, by the route of
     * [onNoteToSelfClicked], so a hidden note opens only after its secret code.
     */
    fun onNoteReminderTapped(messageId: String) {
        launchWithErrorHandling {
            newConversationRoutes.openNoteToSelf(selection::askCode) { id ->
                navigationHandler.navigate(Destinations.chatRouteWithMessage(id, messageId)) { launchSingleTop = true }
            }
        }
    }

    private fun openNoteToSelf() {
        launchWithErrorHandling { newConversationRoutes.openNoteToSelf(selection::askCode) }
    }

    /**
     * The "+" FAB no longer jumps straight into the new-contact flow: it offers the choice
     * between a one-to-one chat, a group, a whistle and the note to self.
     */
    fun onStartNewChat() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = true)
    }

    fun onNewChatChooserDismissed() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = false)
    }

    /** "New chat": the new-contact flow. */
    fun onNewDirectChatSelected() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = false)
        newConversationRoutes.newContact()
    }

    /** "Note to self" — the same row the list pins, opened from the chooser. */
    fun onNewNoteToSelfSelected() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = false)
        openNoteToSelf()
    }

    /** "New group" — the app-wide create-group modal. */
    fun onNewGroupSelected() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = false)
        viewModelScope.launch { newConversationRoutes.newGroup() }
    }

    /** "New whistle" — the organisation directory. */
    fun onNewWhistleSelected() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = false)
        newConversationRoutes.newWhistle()
    }

    fun onRefresh() {
        loadData()
        loadRecentContacts()
    }

    /** The retry of the list's load-failed state: the stream is collected again. */
    fun onRetryLoadConversations() {
        loadConversations()
    }

    /**
     * A long press on a row enters selection mode with it selected, or toggles it when the list is
     * already selecting. The sheet is only for a recent contact ([onRecentContactLongPressed]).
     */
    fun onConversationLongPressed(conversation: Conversation) {
        selection.onLongPress(conversation)
    }

    /** "Select all" in the selection bar: every row the list shows, the stored note to self included. */
    fun onSelectAllClicked() {
        val state = _uiState.value
        selection.selectAll(listOfNotNull(state.noteToSelf?.takeIf { state.noteToSelfExists }) + state.filteredConversations)
    }

    /**
     * Opens the chat behind a recent-contact chip or a people-search result.
     *
     * Both lists are built from existing direct conversations, so the lookup normally hits. A
     * miss means the conversation was deleted underneath the list; there is nothing to open, so
     * the tap is dropped rather than navigating to a dead route.
     *
     * A tap while an earlier tap's lookup runs is ignored, and the chat opens single-top, so a
     * double tap opens it once. The guard is set before the job starts and cleared when the
     * lookup ends in any way: found, not found, failed or cancelled.
     */
    fun onContactClicked(contact: RecentContact) {
        if (isOpeningContact) return
        isOpeningContact = true

        launchWithErrorHandling {
            try {
                val conversation = getConversationForContactUseCase(contact.userId)
                if (conversation == null) {
                    Logger.w(TAG, "Tapped contact has no conversation to open")
                    return@launchWithErrorHandling
                }
                navigationHandler.navigate(Destinations.chatRoute(conversation.id)) {
                    launchSingleTop = true
                }
            } finally {
                isOpeningContact = false
            }
        }
    }

    /**
     * Handle long press on recent contact to show menu modal.
     *
     * Resolves the stored conversation first, so the menu's mute state is real and its actions
     * address a row that exists.
     */
    fun onRecentContactLongPressed(contact: RecentContact) {
        launchWithErrorHandling {
            // Every action in this menu addresses a stored conversation by id. A stand-in built
            // from the contact alone carries an id nothing in the database matches, so Chat would
            // navigate to a dead route and Mute and Delete would silently do nothing. No
            // conversation, no menu — the same call onContactClicked makes for a miss.
            val conversation = getConversationForContactUseCase(contact.userId)
            if (conversation == null) {
                Logger.w(TAG, "Long-pressed contact has no conversation to act on")
                return@launchWithErrorHandling
            }
            _uiState.value = _uiState.value.copy(
                chatMenuState = ChatMenuUiState(
                    shouldShowModal = true,
                    selectedConversation = conversation,
                ),
            )
        }
    }

    /**
     * Handle dismissing the chat menu modal
     */
    fun onChatMenuDismissed() {
        _uiState.value = _uiState.value.copy(
            chatMenuState = ChatMenuUiState(
                shouldShowModal = false,
                selectedConversation = null,
            ),
        )
    }

    /**
     * An entry of the recent contact's sheet: the same actions, rules and confirmations as the
     * selection bar ([ConversationSelection.actOn]), applied to the one row the sheet is for. The
     * sheet closes in the same call, so a second tap finds no conversation selected.
     */
    fun onChatMenuActionClicked(action: ConversationAction) {
        val conversation = _uiState.value.chatMenuState.selectedConversation
        onChatMenuDismissed()
        conversation?.let { selection.actOn(it, action) }
    }
}
