package com.nyx.nyxchat.ui.hidden

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.chats.usecase.GetHiddenConversationsUseCase
import com.nyx.nyxchat.domain.hidden.HiddenReveal
import com.nyx.nyxchat.domain.model.Conversation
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the hidden list shows. */
data class HiddenChatsUiState(
    val conversations: List<Conversation> = emptyList(),
    val isLoading: Boolean = true,
)

/**
 * The hidden chats, open only while [HiddenReveal] says the secret code revealed them. The list
 * reads the hidden conversations only while revealed; the moment the reveal ends (the chat list
 * is shown again, the app locks) the screen closes itself back to the chat list.
 *
 * It offers the selection with reveal ("Unhide") in place of hide.
 */
@HiltViewModel
class HiddenChatsViewModel @Inject constructor(
    private val getHiddenConversations: GetHiddenConversationsUseCase,
    private val hiddenReveal: HiddenReveal,
    private val navigationHandler: NavigationHandler,
    selectionFactory: ConversationSelectionFactory,
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(HiddenChatsUiState())
    val uiState: StateFlow<HiddenChatsUiState> = _uiState.asStateFlow()

    val selection = selectionFactory.create(viewModelScope, inHiddenList = true)

    init {
        viewModelScope.launch {
            hiddenReveal.revealed
                .flatMapLatest { revealed ->
                    if (revealed) getHiddenConversations() else flowOf(emptyList())
                }
                .catch { e ->
                    Logger.w(TAG, "The hidden list failed to load: ${e.javaClass.simpleName}")
                    emit(emptyList())
                }
                .collect { rows ->
                    selection.onRowsChanged(rows)
                    _uiState.update { it.copy(conversations = rows, isLoading = false) }
                }
        }
        viewModelScope.launch {
            // Not revealed (any more): nothing of this screen stays
            hiddenReveal.revealed.collect { revealed ->
                if (!revealed) {
                    selection.exit()
                    _uiState.update { it.copy(conversations = emptyList()) }
                    navigationHandler.popUpTo(Destinations.HIDDEN_CHATS, inclusive = true)
                }
            }
        }
    }

    /** A tap opens the chat, or toggles the row while the list is selecting. */
    fun onConversationClicked(conversationId: String) {
        _uiState.value.conversations.firstOrNull { it.id == conversationId }?.let { if (selection.onRowTap(it)) return }
        navigationHandler.navigate(Destinations.chatRoute(conversationId))
    }

    fun onConversationLongPressed(conversation: Conversation) {
        selection.onLongPress(conversation)
    }

    fun onSelectAllClicked() {
        selection.selectAll(_uiState.value.conversations)
    }

    fun onBackClicked() {
        // Leaving closes the list for good: the next time it is the code again
        hiddenReveal.conceal()
    }

    private companion object {
        const val TAG = "HiddenChatsViewModel"
    }
}
