package com.nyx.nyxchat.ui.share

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.OpenNoteToSelfUseCase
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.domain.share.usecase.FilterShareTargetsUseCase
import com.nyx.nyxchat.domain.share.usecase.ShareTargets
import com.nyx.nyxchat.domain.share.usecase.ShareToChatsParams
import com.nyx.nyxchat.domain.share.usecase.ShareToChatsUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.selection.ConversationSelection
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What "Share to" shows.
 *
 * @property selectedIds the chats picked to send to, in the order picked, the note to self under
 *   [Conversation.NOTE_TO_SELF_STAND_IN_ID]; empty while a tap opens a chat
 * @property text the text that goes with the share: the shared one until the user edits it
 * @property isSending a send to several chats is being set going
 * @property errorRes why it was refused, as a string resource, or null
 */
data class ShareTargetUiState(
    val isLoading: Boolean = true,
    val query: String = "",
    val targets: ShareTargets = ShareTargets(emptyList(), emptyList()),
    val selectedIds: Set<String> = emptySet(),
    val text: String = "",
    val isSending: Boolean = false,
    val errorRes: Int? = null,
) {
    val isSelecting: Boolean get() = selectedIds.isNotEmpty()

    fun isSelected(conversation: Conversation): Boolean = (if (conversation.isNoteToSelf) Conversation.NOTE_TO_SELF_STAND_IN_ID else conversation.id) in selectedIds

    // The text and the query are the user's own words, and the ids name their chats
    override fun toString(): String = "ShareTargetUiState(selected=${selectedIds.size}, isSending=$isSending, errorRes=$errorRes)"
}

/**
 * The "Share to" screen (`docs/protocols/attachments.md`, "On the device"). A tap hands the share to one chat, which opens
 * with the items in its composer; nothing is sent. A long press starts a selection instead, and its button sends to all the
 * chats picked without opening one, or opens the chat when only one is picked. A send says that it started, and one that
 * went nowhere says so.
 */
@HiltViewModel
class ShareTargetViewModel @Inject constructor(
    private val getConversationsUseCase: GetConversationsUseCase,
    private val filterShareTargetsUseCase: FilterShareTargetsUseCase,
    private val pendingShare: PendingShareStore,
    private val navigationHandler: NavigationHandler,
    private val newConversationRoutes: NewConversationRoutes,
    private val openNoteToSelf: OpenNoteToSelfUseCase,
    private val shareToChats: ShareToChatsUseCase,
    private val notifier: InAppNotifier,
    selectionFactory: ConversationSelectionFactory,
    observeChatSetup: ObserveChatSetupUseCase,
) : BaseViewModel() {

    /** Asks the secret code when the note to self is hidden; its dialogs are drawn by the screen. */
    val selection: ConversationSelection = selectionFactory.create(viewModelScope)

    private val query = MutableStateFlow("")
    private val noteTitle = MutableStateFlow("")

    /** The share was handed on or dropped, and the picker is leaving: main thread only. */
    private var hasChosen = false

    /** The share the picker is for. */
    private var share: SharedContent? = null
    private val _uiState = MutableStateFlow(ShareTargetUiState())
    val uiState: StateFlow<ShareTargetUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(getConversationsUseCase(), query, noteTitle, observeChatSetup.notReady()) { conversations, text, title, notReady ->
                // What can still be picked, whatever the search hides
                val open = filterShareTargetsUseCase(conversations, notReady = notReady).chats.map { it.id }.toSet()
                open to filterShareTargetsUseCase(conversations, text, title, notReady)
            }
                .catch { throwable ->
                    Logger.w(TAG, "Failed to load share targets: ${throwable.javaClass.simpleName}")
                    emit(emptySet<String>() to ShareTargets(emptyList(), emptyList()))
                }
                .collect { (open, targets) ->
                    _uiState.update { state ->
                        state.copy(
                            isLoading = false,
                            targets = targets,
                            selectedIds = state.selectedIds.filterTo(LinkedHashSet()) { it == Conversation.NOTE_TO_SELF_STAND_IN_ID || it in open },
                        )
                    }
                }
        }
        viewModelScope.launch {
            // A share that takes this one's place starts over: chats picked for one thing never get another
            pendingShare.awaitingTarget.filterNotNull().collect { content ->
                // The same one again, after a send that stored nothing: the chats picked for it stay
                if (content == share) return@collect
                share = content
                _uiState.update { it.copy(selectedIds = emptySet(), text = content.text.orEmpty(), errorRes = null) }
            }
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

    fun onTextChanged(text: String) {
        _uiState.update { it.copy(text = text, errorRes = null) }
    }

    /**
     * A short tap: while chats are picked it picks or lets go; otherwise the chat opens in place of this screen, so Back
     * from the chat leaves for the list, and claims the share for its composer.
     */
    fun onTargetClicked(conversationId: String) {
        if (_uiState.value.isSelecting) return onTargetSelected(conversationId)
        if (conversationId == Conversation.NOTE_TO_SELF_STAND_IN_ID) return onNoteClicked()
        open(conversationId)
    }

    /**
     * A long press, a right click or the screen reader's "Select": picks the chat, or lets it go, and sends nothing. A
     * whistle thread is not picked, nor a chat past [ForwardRules.MAX_TARGETS], and a hidden note to self only once the
     * secret code was right.
     */
    fun onTargetSelected(conversationId: String) {
        val state = _uiState.value
        if (hasChosen || state.isSending) return
        val isNote = state.targets.note?.id == conversationId
        val key = if (isNote) Conversation.NOTE_TO_SELF_STAND_IN_ID else conversationId
        if (key in state.selectedIds) return remove(key)
        if (!isNote && state.targets.chats.none { it.id == conversationId }) return
        // A note that is not listed is new or hidden: a hidden one asks its code first
        if (conversationId == Conversation.NOTE_TO_SELF_STAND_IN_ID) {
            launchWithErrorHandling {
                newConversationRoutes.openNoteToSelf(selection::askCode) { add(Conversation.NOTE_TO_SELF_STAND_IN_ID) }
            }
        } else {
            add(key)
        }
    }

    private fun add(key: String) = _uiState.update {
        if (it.selectedIds.size >= ForwardRules.MAX_TARGETS) it else it.copy(selectedIds = it.selectedIds + key, errorRes = null)
    }

    private fun remove(key: String) = _uiState.update {
        val left = it.selectedIds - key
        it.copy(selectedIds = left, text = if (left.isEmpty()) share?.text.orEmpty() else it.text, errorRes = null)
    }

    /** The button under a selection: one chat opens, as by a tap; several are sent the share, and none opens. */
    fun onSend() {
        val state = _uiState.value
        if (hasChosen || state.isSending || !state.isSelecting) return
        // Nothing to send: the process died under the picker, and the sender has to share again
        val content = share ?: return navigationHandler.navigateUp()
        val only = state.selectedIds.singleOrNull()
        if (only != null) {
            // The code of a hidden note was asked when it was picked
            launchWithErrorHandling { open(idOf(only), state.text) }
            return
        }
        _uiState.update { it.copy(isSending = true, errorRes = null) }
        viewModelScope.launch {
            try {
                val sent = shareToChats(ShareToChatsParams(content, state.text, state.selectedIds.map { idOf(it) }))
                if (sent != null) notifier.info(R.string.forward_started)
                // Back during the send has left the picker already
                if (hasChosen) return@launch
                if (sent != null) leave() else leaveWithNothingSent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Share not sent: ${e.javaClass.simpleName}")
                if (hasChosen) return@launch
                // The lock is not the user's to fix: the share waits for the PIN
                _uiState.update { it.copy(isSending = false, errorRes = if (e.isLockRefusal()) null else refusalRes(e)) }
            }
        }
    }

    private fun leave() {
        hasChosen = true
        navigationHandler.navigateUp()
    }

    /** The share did not go: one that took its place keeps the picker; one that is gone is said, and left. */
    private fun leaveWithNothingSent() {
        if (pendingShare.isWaiting()) {
            _uiState.update { it.copy(isSending = false) }
            return
        }
        notifier.error(R.string.share_error_cannot_share)
        leave()
    }

    /** The conversation a picked key stands for: the note to self is created if this is the first time. */
    private suspend fun idOf(key: String): String = if (key == Conversation.NOTE_TO_SELF_STAND_IN_ID) openNoteToSelf().id else key

    private fun refusalRes(failure: Exception): Int = when ((failure as? AppError.ValidationError)?.field) {
        ShareToChatsUseCase.FIELD_TEXT -> R.string.error_message_too_long
        ShareToChatsUseCase.FIELD_TOO_LARGE -> R.string.attachment_error_too_large
        ShareToChatsUseCase.FIELD_TOO_LONG -> R.string.attachment_error_too_long
        else -> R.string.share_error_cannot_share
    }

    /**
     * The user picked the note to self: its conversation is created if this is the first time, and a
     * hidden one opens only once the secret code was right, as from the chat list.
     */
    private fun onNoteClicked() {
        launchWithErrorHandling {
            newConversationRoutes.openNoteToSelf(selection::askCode, openChat = { open(it) })
        }
    }

    /** Hands the share to [conversationId], with [text] in place of the shared one when given, and opens that chat. */
    private fun open(conversationId: String, text: String? = null) {
        // A second tap, on another row say, would pop the chat the first one just opened
        if (hasChosen) return
        val content = share
        if (content == null || !pendingShare.chooseTarget(content, conversationId, text)) return leaveWithNothingSent()
        hasChosen = true
        navigationHandler.navigate(Destinations.chatRoute(conversationId)) {
            popUpTo(Destinations.SHARE_TARGET) { inclusive = true }
        }
    }

    /** Back: leaves the selection first; with none, the share is dropped and nothing is sent. */
    fun onCancel() {
        // Leaving already: a second Back, or one while a chat or the list takes over
        if (hasChosen) return
        val state = _uiState.value
        if (state.isSelecting && !state.isSending) {
            _uiState.update { it.copy(selectedIds = emptySet(), text = share?.text.orEmpty(), errorRes = null) }
            return
        }
        pendingShare.cancel()
        leave()
    }

    private companion object {
        const val TAG = "ShareTargetViewModel"
    }
}
