package com.nyx.nyxchat.ui.chat.selection

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.usecase.DeleteMessagesUseCase
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What the chat shows of its message selection. The ids stay out of [toString].
 *
 * @property selectedIds the selected messages, in the order they were selected
 * @property confirmingDelete the delete sheet is up
 * @property forwarding the forward picker is up
 * @property marked false while one message is picked by its own menu for a sheet, with no selection mode around it
 */
data class MessageSelectionState(
    val selectedIds: Set<String> = emptySet(),
    val confirmingDelete: Boolean = false,
    val forwarding: Boolean = false,
    val marked: Boolean = true,
) {
    /** The chat is in selection mode: checkmarks, the count in the top bar and the action bar. */
    val isSelecting: Boolean get() = marked && selectedIds.isNotEmpty()

    val count: Int get() = selectedIds.size

    override fun toString(): String = "MessageSelectionState(count=$count, confirmingDelete=$confirmingDelete, forwarding=$forwarding)"
}

/**
 * The message selection of one chat screen: a long press starts it, a tap adds or removes a
 * message, and it ends when the last message is deselected, an action is done or the user leaves it.
 *
 * It holds the ids only. What the selection allows depends on the messages, which the screen has,
 * and is decided by [MessageSelectionRules]. Delete runs here: the confirmation is the delete sheet,
 * and a delete for everyone that the repository refuses (a message that stopped being ours to
 * delete since it was selected) says so through [notices].
 */
@HiltViewModel
class MessageSelectionViewModel @Inject constructor(
    private val deleteMessages: DeleteMessagesUseCase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val conversationId: String = savedStateHandle.get<String>("conversationId") ?: ""

    private val _state = MutableStateFlow(MessageSelectionState())
    val state: StateFlow<MessageSelectionState> = _state.asStateFlow()

    /** One-shot refusals, as string resources; no replay, so one raised while away is dropped. */
    private val _notices = MutableSharedFlow<Int>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notices: SharedFlow<Int> = _notices.asSharedFlow()

    /** A long press on [messageId]: selection starts with it, or, once started, it is toggled. */
    fun start(messageId: String) = toggle(messageId)

    /** A tap on [messageId] while selecting. The selection ends when its last message is deselected. */
    fun toggle(messageId: String) = _state.update { state ->
        val ids = if (messageId in state.selectedIds) state.selectedIds - messageId else state.selectedIds + messageId
        if (ids.isEmpty()) MessageSelectionState() else state.copy(selectedIds = ids)
    }

    /** Leaves selection mode and closes whatever it opened. */
    fun clear() {
        _state.value = MessageSelectionState()
    }

    /**
     * Drops what is selected and no longer in [visibleIds]: a message that expired or was deleted
     * by its author while it was selected. The selection ends when nothing is left.
     */
    fun retain(visibleIds: Set<String>) = _state.update { state ->
        if (state.selectedIds.all { it in visibleIds }) {
            state
        } else {
            val kept = state.selectedIds.filterTo(LinkedHashSet()) { it in visibleIds }
            if (kept.isEmpty()) MessageSelectionState() else state.copy(selectedIds = kept)
        }
    }

    /** The "Delete" action: opens the sheet that asks how. [fromMenu] is the message whose own menu asks. */
    fun askDelete(fromMenu: String? = null) = openSheet(fromMenu) { it.copy(confirmingDelete = true) }

    fun dismissDelete() = closeSheet { it.copy(confirmingDelete = false) }

    /** "Delete for me": the selected messages leave this phone only; one that must stay says so through [notices]. */
    fun deleteForMe() {
        val ids = takeSelection() ?: return
        viewModelScope.launch {
            try {
                if (deleteMessages.forMe(conversationId, ids).kept > 0) _notices.tryEmit(R.string.message_delete_kept)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.e(TAG, "Delete for me failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** "Delete for everyone": all of the selection or none of it; a refusal is told through [notices]. */
    fun deleteForEveryone() {
        val ids = takeSelection() ?: return
        viewModelScope.launch {
            try {
                if (deleteMessages.forEveryone(conversationId, ids) == 0) _notices.tryEmit(R.string.message_delete_everyone_refused)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Delete for everyone failed: ${e.javaClass.simpleName}")
                _notices.tryEmit(R.string.message_delete_everyone_refused)
            }
        }
    }

    /** "Forward": opens the picker. [fromMenu] is the message whose own menu asks. */
    fun openForward(fromMenu: String? = null) = openSheet(fromMenu) { it.copy(forwarding = true) }

    fun closeForward() = closeSheet { it.copy(forwarding = false) }

    private fun openSheet(fromMenu: String?, open: (MessageSelectionState) -> MessageSelectionState) = _state.update { state ->
        val picked = fromMenu?.let { MessageSelectionState(setOf(it), marked = false) } ?: state
        if (picked.selectedIds.isEmpty()) picked else open(picked)
    }

    /** A message picked for the sheet alone is let go with it. */
    private fun closeSheet(close: (MessageSelectionState) -> MessageSelectionState) = _state.update {
        if (it.marked) close(it) else MessageSelectionState()
    }

    /** The ids to act on, in selection order, with selection mode ended; null when nothing is selected. */
    private fun takeSelection(): List<String>? {
        val ids = _state.value.selectedIds.toList().takeIf { it.isNotEmpty() } ?: return null
        clear()
        return ids
    }

    private companion object {
        const val TAG = "MessageSelection"
    }
}
