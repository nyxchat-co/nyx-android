package com.nyx.nyxchat.ui.chat.selection

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.chat.usecase.ForwardMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.ForwardParams
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.OpenNoteToSelfUseCase
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.search.SearchText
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What the forward picker shows.
 *
 * @property candidates the chats a forward can go to, most recently active first, without the note
 * @property note the note to self, listed above them: the stored row, or the stand-in
 *   ([Conversation.noteToSelf]) until its first open creates it
 * @property noteTitle the localized "Note to self", which a search matches the note by
 * @property query what the user is searching the chats for
 * @property selectedIds the chats picked, in the order they were picked
 * @property comment the text that follows the forwarded messages in each chat
 * @property sending a forward is being set going
 * @property errorRes why the forward was refused, as a string resource, or null
 */
data class ForwardPickerState(
    val candidates: List<Conversation> = emptyList(),
    val note: Conversation = Conversation.noteToSelf(),
    val noteTitle: String = "",
    val query: String = "",
    val selectedIds: Set<String> = emptySet(),
    val comment: String = "",
    val sending: Boolean = false,
    val errorRes: Int? = null,
) {
    /** The chats to list: those whose name holds the query, or, with no query, the recent ones first and then all of them by name. */
    val sections: ForwardSections
        get() {
            val needle = query.trim()
            if (needle.isEmpty()) {
                val recent = candidates.take(RECENT_COUNT)
                val rest = candidates.drop(RECENT_COUNT).sortedBy { it.displayName.lowercase() }
                return ForwardSections(recent = recent, others = rest, searching = false, note = note)
            }
            val matches = SearchText.matcherFor(needle)
            val found = candidates.filter { matches(it.displayName) }
            return ForwardSections(recent = emptyList(), others = found, searching = true, note = note.takeIf { matches(noteTitle) })
        }

    val canSend: Boolean get() = selectedIds.isNotEmpty() && !sending

    val atLimit: Boolean get() = selectedIds.size >= ForwardRules.MAX_TARGETS

    // The comment and the query are the user's own words, and the ids name their chats
    override fun toString(): String = "ForwardPickerState(candidates=${candidates.size}, selected=${selectedIds.size}, sending=$sending, errorRes=$errorRes)"

    companion object {
        /** How many chats the "Recent" section lists. */
        const val RECENT_COUNT = 4
    }
}

/** The chats of the picker as it lists them, [note] first. [recent] is empty while [searching]; [note] is null when the search does not match it. */
data class ForwardSections(val recent: List<Conversation>, val others: List<Conversation>, val searching: Boolean, val note: Conversation? = null)

/**
 * The forward picker: the chats a forward can go to, a search over them, the chats picked and
 * the optional comment. Sending hands the forward to [ForwardMessagesUseCase], which does it in the
 * application scope, so the picker closes at once and leaving the screen does not stop it.
 *
 * One instance serves the chat screen for as long as it is open, so [reset] starts every opening
 * from nothing picked.
 */
@HiltViewModel
class ForwardPickerViewModel @Inject constructor(
    private val getConversations: GetConversationsUseCase,
    private val forward: ForwardMessagesUseCase,
    private val openNoteToSelf: OpenNoteToSelfUseCase,
    selectionFactory: ConversationSelectionFactory,
    observeChatSetup: ObserveChatSetupUseCase,
) : ViewModel() {

    /** Asks the secret code when the note to self is hidden; the sheet draws its dialogs. */
    val selection: ConversationSelection = selectionFactory.create(viewModelScope)

    private val _state = MutableStateFlow(ForwardPickerState())
    val state: StateFlow<ForwardPickerState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(getConversations(), observeChatSetup.notReady()) { conversations, notReady -> conversations to notReady }
                .catch { e -> Logger.e(TAG, "Chats not loaded for the picker: ${e.javaClass.simpleName}") }
                .collect { (conversations, notReady) ->
                    val note = conversations.firstOrNull { it.isNoteToSelf } ?: Conversation.noteToSelf()
                    val candidates = conversations.filter { ForwardRules.acceptsForward(it) && !it.isNoteToSelf && it.id !in notReady }.sortedByDescending { it.updatedAt }
                    // A chat that stopped taking forwards while it was picked is no longer picked
                    _state.update {
                        it.copy(
                            candidates = candidates,
                            note = note,
                            selectedIds = it.selectedIds.filterTo(LinkedHashSet()) { id -> id == note.id || candidates.any { c -> c.id == id } },
                        )
                    }
                }
        }
    }

    /** Starts a new opening of the picker: nothing picked, no query, no comment. */
    fun reset() = _state.update { it.copy(query = "", selectedIds = emptySet(), comment = "", sending = false, errorRes = null) }

    /** The localized "Note to self" a search matches the note by; the sheet owns the resources. */
    fun onNoteTitleChange(title: String) = _state.update { it.copy(noteTitle = title) }

    fun onQueryChange(query: String) = _state.update { it.copy(query = query) }

    fun onCommentChange(comment: String) = _state.update { it.copy(comment = comment, errorRes = null) }

    /** A tap on a chat: picks it, or lets it go; a chat past [ForwardRules.MAX_TARGETS] is not picked. */
    fun toggle(conversationId: String) = _state.update { state ->
        when {
            conversationId in state.selectedIds -> state.copy(selectedIds = state.selectedIds - conversationId, errorRes = null)
            state.atLimit -> state
            else -> state.copy(selectedIds = state.selectedIds + conversationId, errorRes = null)
        }
    }

    /**
     * Forwards [messageIds] of [sourceConversationId] to the chats picked. A refusal keeps the picker
     * open and says why; otherwise [onSent] is called, once, with the number of chats it is going to.
     */
    fun send(sourceConversationId: String, messageIds: List<String>, onSent: (Int) -> Unit) = send(sourceConversationId, messageIds, onSent, codeGiven = false)

    private fun send(sourceConversationId: String, messageIds: List<String>, onSent: (Int) -> Unit, codeGiven: Boolean) {
        val state = _state.value
        if (!state.canSend) return
        _state.update { it.copy(sending = true, errorRes = null) }
        viewModelScope.launch {
            try {
                val result = forward(ForwardParams(sourceConversationId, messageIds, resolveTargets(state.selectedIds, codeGiven), state.comment))
                _state.update { it.copy(sending = false) }
                onSent(result.targets)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HiddenNoteException) {
                // Nothing is sent until the right code opens the note, as when the note is opened from the list
                _state.update { it.copy(sending = false) }
                selection.askCode { send(sourceConversationId, messageIds, onSent, codeGiven = true) }
            } catch (e: AppError.ValidationError) {
                _state.update { it.copy(sending = false, errorRes = refusalRes(e.field)) }
            } catch (e: Exception) {
                Logger.e(TAG, "Forward failed: ${e.javaClass.simpleName}")
                _state.update { it.copy(sending = false, errorRes = R.string.forward_refused) }
            }
        }
    }

    /**
     * The picked ids with the stand-in of the note replaced by the real note, which this creates
     * the first time. A hidden note takes nothing until the secret code was right ([codeGiven]).
     */
    private suspend fun resolveTargets(picked: Set<String>, codeGiven: Boolean): List<String> {
        if (Conversation.NOTE_TO_SELF_STAND_IN_ID !in picked) return picked.toList()
        val note = openNoteToSelf()
        if (note.isHidden && !codeGiven) throw HiddenNoteException()
        return picked.map { if (it == Conversation.NOTE_TO_SELF_STAND_IN_ID) note.id else it }
    }

    private fun refusalRes(field: String?): Int = when (field) {
        ForwardMessagesUseCase.FIELD_TARGETS -> R.string.forward_refused_targets
        ForwardMessagesUseCase.FIELD_ITEMS -> R.string.forward_refused_not_here
        else -> R.string.forward_refused
    }

    /** The note to self is hidden, and the secret code has not been asked yet. */
    private class HiddenNoteException : Exception()

    private companion object {
        const val TAG = "ForwardPicker"
    }
}
