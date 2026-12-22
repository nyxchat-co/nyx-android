package com.nyx.nyxchat.ui.archive

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the archive shows. */
data class ArchivedChatsUiState(
    val conversations: List<Conversation> = emptyList(),
    val isLoading: Boolean = true,
)

/**
 * The archived chats, or the archived whistles when opened from the Whistles tab: a whistle never
 * shows among the chats, in the archive either. It offers the same selection as the chat list, with
 * "Unarchive" in place of archive.
 */
@HiltViewModel
class ArchivedChatsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val getConversations: GetConversationsUseCase,
    private val navigationHandler: NavigationHandler,
    selectionFactory: ConversationSelectionFactory,
) : BaseViewModel() {

    private val whistles: Boolean = savedStateHandle.get<Boolean>(ARG_WHISTLES) == true

    private val _uiState = MutableStateFlow(ArchivedChatsUiState())
    val uiState: StateFlow<ArchivedChatsUiState> = _uiState.asStateFlow()

    val selection = selectionFactory.create(viewModelScope)

    init {
        viewModelScope.launch {
            getConversations()
                .catch { e ->
                    Logger.w(TAG, "The archive failed to load: ${e.javaClass.simpleName}")
                    emit(emptyList())
                }
                .collect { conversations ->
                    val rows = conversations
                        .filter { it.isArchived && (it.type == ConversationType.WHISTLE) == whistles }
                        .sortedWith(compareByDescending<Conversation> { it.isPinned }.thenByDescending { it.lastActivityAt })
                    selection.onRowsChanged(rows)
                    _uiState.update { it.copy(conversations = rows, isLoading = false) }
                }
        }
    }

    /** A tap opens the chat, or toggles the row while the list is selecting. */
    fun onConversationClicked(conversationId: String) {
        _uiState.value.conversations.firstOrNull { it.id == conversationId }?.let { if (selection.onRowTap(it)) return }
        navigationHandler.navigate(Destinations.chatRoute(conversationId)) { launchSingleTop = true }
    }

    fun onConversationLongPressed(conversation: Conversation) {
        selection.onLongPress(conversation)
    }

    fun onSelectAllClicked() {
        selection.selectAll(_uiState.value.conversations)
    }

    fun onBackClicked() {
        navigationHandler.navigateUp()
    }

    companion object {
        const val ARG_WHISTLES = "whistles"
        private const val TAG = "ArchivedChatsViewModel"
    }
}
