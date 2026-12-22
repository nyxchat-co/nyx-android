package com.nyx.nyxchat.ui.share

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.usecase.FilterShareTargetsUseCase
import com.nyx.nyxchat.domain.share.usecase.ShareTargets
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.ConversationSelection
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What "Share to" shows. */
data class ShareTargetUiState(
    val isLoading: Boolean = true,
    val query: String = "",
    val targets: ShareTargets = ShareTargets(emptyList(), emptyList()),
)

/**
 * The "Share to" screen: the conversations that can take the share, and the pick that hands the
 * share to one of them (`docs/protocols/attachments.md`, "On the device"). Nothing is sent from here; the chat opens with
 * the items in its composer.
 */
@HiltViewModel
class ShareTargetViewModel @Inject constructor(
    private val getConversationsUseCase: GetConversationsUseCase,
    private val filterShareTargetsUseCase: FilterShareTargetsUseCase,
    private val pendingShare: PendingShareStore,
    private val navigationHandler: NavigationHandler,
    private val newConversationRoutes: NewConversationRoutes,
    selectionFactory: ConversationSelectionFactory,
) : BaseViewModel() {

    /** Asks the secret code when the note to self is hidden; its dialogs are drawn by the screen. */
    val selection: ConversationSelection = selectionFactory.create(viewModelScope)

    private val query = MutableStateFlow("")
    private val noteTitle = MutableStateFlow("")

    /** A row was tapped: main thread only. */
    private var hasChosen = false
    private val _uiState = MutableStateFlow(ShareTargetUiState())
    val uiState: StateFlow<ShareTargetUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(getConversationsUseCase(), query, noteTitle) { conversations, text, title ->
                filterShareTargetsUseCase(conversations, text, title)
            }
                .catch { throwable ->
                    Logger.w(TAG, "Failed to load share targets: ${throwable.javaClass.simpleName}")
                    emit(ShareTargets(emptyList(), emptyList()))
                }
                .collect { targets -> _uiState.update { it.copy(isLoading = false, targets = targets) } }
        }
    }

    fun onQueryChanged(text: String) {
        query.value = text
        _uiState.update { it.copy(query = text) }
    }

    /** The localized "Note to self" the search matches the note row by; the screen owns the resources. */
    fun onNoteTitleChanged(title: String) {
        noteTitle.value = title
    }

    /**
     * The user picked the note to self: its conversation is created if this is the first time, and a
     * hidden one opens only once the secret code was right, as from the chat list.
     */
    private fun onNoteClicked() {
        launchWithErrorHandling {
            newConversationRoutes.openNoteToSelf(selection::askCode, openChat = ::onTargetClicked)
        }
    }

    /**
     * The user picked [conversationId]: the chat opens in place of this screen, so Back from the
     * chat leaves for the list, and claims the share for its composer.
     */
    fun onTargetClicked(conversationId: String) {
        if (conversationId == Conversation.NOTE_TO_SELF_STAND_IN_ID) return onNoteClicked()
        // A second tap, on another row say, would pop the chat the first one just opened
        if (hasChosen) return
        hasChosen = true
        if (!pendingShare.chooseTarget(conversationId)) {
            // Nothing waits (a second tap, a share that was replaced): leave
            navigationHandler.navigateUp()
            return
        }
        navigationHandler.navigate(Destinations.chatRoute(conversationId)) {
            popUpTo(Destinations.SHARE_TARGET) { inclusive = true }
        }
    }

    /** Back: the share is dropped and nothing is sent. */
    fun onCancel() {
        pendingShare.cancel()
        navigationHandler.navigateUp()
    }

    private companion object {
        const val TAG = "ShareTargetViewModel"
    }
}
