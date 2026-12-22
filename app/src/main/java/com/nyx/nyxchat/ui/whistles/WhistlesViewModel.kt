package com.nyx.nyxchat.ui.whistles

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.search.SearchText
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for WhistlesScreen - shows conversations with companies/organizations.
 *
 * This ViewModel loads whistles only; the header is the fixed tab title, which keeps any display
 * name out of a whistle screen (`docs/protocols/whistles.md`, "Handshake messages"). Its dependencies are the conversation list use
 * case, the list's multi-select, navigation and the routes of the new-conversation sheet, which the
 * Chats tab shares; `WhistlesViewModelTest` pins `GetUserProfileUseCase` outside the constructor.
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class WhistlesViewModel @Inject constructor(
    private val getConversationsUseCase: GetConversationsUseCase,
    private val navigationHandler: NavigationHandler,
    private val newConversationRoutes: NewConversationRoutes,
    selectionFactory: ConversationSelectionFactory,
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(WhistlesUiState(isLoadingWhistles = true))
    val uiState: StateFlow<WhistlesUiState> = _uiState.asStateFlow()

    /** The multi-select of the list; its state is its own flow. */
    val selection = selectionFactory.create(viewModelScope)

    private val searchQuery = MutableStateFlow("")
    private val isSearchActive = MutableStateFlow(false)

    /** Null until the first load answers, so "loading" and "no whistles" are never confused. */
    private val allWhistles = MutableStateFlow<List<Conversation>?>(null)

    companion object {
        private const val TAG = "WhistlesViewModel"
        private const val SEARCH_DEBOUNCE_DELAY = 300L
    }

    init {
        loadWhistles()
        setupFiltering()
    }

    private fun setupFiltering() {
        viewModelScope.launch {
            // An empty query passes at once: a fixed debounce held back the first list for 300ms
            // after loading ended, and the empty state flashed in between
            val debouncedSearchQuery = searchQuery
                .debounce { query -> if (query.isEmpty()) 0L else SEARCH_DEBOUNCE_DELAY }
                .distinctUntilChanged()

            combine(
                allWhistles,
                debouncedSearchQuery,
                isSearchActive,
            ) { loaded, searchQuery, isSearchActive ->
                val whistles = loaded.orEmpty()
                // A search finds an archived whistle, the list does not show it
                val filtered = if (isSearchActive && searchQuery.isNotBlank()) {
                    val matches = SearchText.matcherFor(searchQuery)
                    whistles.filter { conversation ->
                        matches(conversation.displayName) || conversation.lastMessage?.content?.let(matches) == true
                    }
                } else {
                    whistles.filter { !it.isArchived }
                }
                // Carries the query this list was actually built from. Reading the StateFlows
                // again at collection time could publish a list filtered by one query next to a
                // different query in the search box, if either changed in between.
                FilteredWhistles(filtered, whistles.count { it.isArchived }, searchQuery, isSearchActive, isLoading = loaded == null)
            }.collect { filtered ->
                _uiState.value = _uiState.value.copy(
                    filteredWhistles = filtered.whistles,
                    archivedCount = filtered.archivedCount,
                    // Set with the list it belongs to, never before it
                    isLoadingWhistles = filtered.isLoading,
                    searchQuery = filtered.searchQuery,
                    isSearchActive = filtered.isSearchActive,
                )
            }
        }
    }

    private fun loadWhistles() {
        viewModelScope.launch {
            getConversationsUseCase()
                .catch { throwable ->
                    Logger.w(TAG, "Failed to load whistles", throwable)
                    allWhistles.value = emptyList()
                }
                .collect { conversations ->
                    // Filter for WHISTLE type conversations only
                    val whistles = conversations.filter { it.type == ConversationType.WHISTLE }
                    allWhistles.value = whistles
                    selection.onRowsChanged(whistles)
                }
        }
    }

    fun onArchivedWhistlesRowClicked() {
        navigationHandler.navigate(Destinations.archivedChatsRoute(whistles = true)) { launchSingleTop = true }
    }

    fun onSearchActivated() {
        isSearchActive.value = true
        _uiState.value = _uiState.value.copy(isSearchActive = true)
    }

    fun onSearchDeactivated() {
        isSearchActive.value = false
        searchQuery.value = ""
        _uiState.value = _uiState.value.copy(
            isSearchActive = false,
            searchQuery = "",
        )
    }

    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
        _uiState.value = _uiState.value.copy(searchQuery = query)
    }

    /** Opens the whistle's chat, or toggles the row while the list is selecting. */
    fun onWhistleClicked(conversationId: String) {
        allWhistles.value?.firstOrNull { it.id == conversationId }?.let { if (selection.onRowTap(it)) return }
        navigationHandler.navigate(Destinations.chatRoute(conversationId))
    }

    /** A long press enters selection mode with the row selected, or toggles it when already in it. */
    fun onWhistleLongPressed(conversation: Conversation) {
        selection.onLongPress(conversation)
    }

    /** "Select all" in the selection bar. */
    fun onSelectAllClicked() {
        selection.selectAll(_uiState.value.filteredWhistles)
    }

    /**
     * The FAB opens the same sheet as the Chats tab's: a one-to-one chat, a group, a whistle or the
     * note to self.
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

    /** "New group": the app-wide create-group modal, which opens the member picker. */
    fun onNewGroupSelected() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = false)
        viewModelScope.launch { newConversationRoutes.newGroup() }
    }

    /**
     * A whistle starts by choosing an organisation from the signed directory, not by adding a
     * contact: the source never scans a code and never exchanges an out-of-band nonce with a
     * human. The sheet's "New whistle" and the empty-state call to action land here.
     */
    fun onNewWhistleSelected() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = false)
        newConversationRoutes.newWhistle()
    }

    /** "Note to self": opens it, creating its conversation the first time. */
    fun onNewNoteToSelfSelected() {
        _uiState.value = _uiState.value.copy(showNewChatChooser = false)
        launchWithErrorHandling { newConversationRoutes.openNoteToSelf(selection::askCode) }
    }

    fun onRefresh() {
        loadWhistles()
    }
}

/** One filter pass: the surviving conversations, and the query that produced them. */
private data class FilteredWhistles(
    val whistles: List<Conversation>,
    val archivedCount: Int,
    val searchQuery: String,
    val isSearchActive: Boolean,
    val isLoading: Boolean,
)

/**
 * UI State for WhistlesScreen
 */
data class WhistlesUiState(
    val filteredWhistles: List<Conversation> = emptyList(),
    // Count of archived whistles, which the "Archived" row opens
    val archivedCount: Int = 0,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val isLoadingWhistles: Boolean = false,
    // Bottom sheet offering "New chat" / "New group" / "New whistle" / "Note to self", opened by the FAB
    val showNewChatChooser: Boolean = false,
) {
    val hasSearchQuery: Boolean
        get() = searchQuery.isNotBlank()

    val showSearchEmptyState: Boolean
        get() = isSearchActive && hasSearchQuery && filteredWhistles.isEmpty()

    private val hasAnyWhistle: Boolean
        get() = filteredWhistles.isNotEmpty() || archivedCount > 0

    val shouldShowCompactHeader: Boolean
        get() = hasAnyWhistle && !isLoadingWhistles && !isSearchActive

    val shouldShowEmptyState: Boolean
        get() = !isSearchActive && !hasAnyWhistle && !isLoadingWhistles

    val shouldShowWhistles: Boolean
        get() = hasAnyWhistle && !isLoadingWhistles
}
