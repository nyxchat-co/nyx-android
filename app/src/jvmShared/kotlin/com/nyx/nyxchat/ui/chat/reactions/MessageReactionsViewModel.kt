package com.nyx.nyxchat.ui.chat.reactions

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.ReactionOutcome
import com.nyx.nyxchat.domain.chat.ReactionUsage
import com.nyx.nyxchat.domain.chat.usecase.ObserveReactionsUseCase
import com.nyx.nyxchat.domain.chat.usecase.ReactToMessageUseCase
import com.nyx.nyxchat.domain.model.MessageReaction
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The reactions of one chat screen: the ones held on its messages, the tap that sets or
 * takes back ours, and the sheet that names who reacted in a group.
 *
 * The write is the repository's, which runs to the end even when this screen goes (the use case
 * flushes the control outbox in the application scope); a refusal, a message that stopped taking
 * reactions since the tap, is told through [notices].
 */
@HiltViewModel
class MessageReactionsViewModel @Inject constructor(
    observeReactions: ObserveReactionsUseCase,
    private val reactToMessage: ReactToMessageUseCase,
    private val usage: ReactionUsage,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val conversationId: String = savedStateHandle.get<String>("conversationId") ?: ""

    /** The reactions on the chat's messages, oldest first. */
    val reactions: StateFlow<List<MessageReaction>> = (if (conversationId.isEmpty()) emptyFlow() else observeReactions(conversationId))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    private val _recent = MutableStateFlow(usage.recent())

    /** The emoji we sent most, for the recent row of the full picker. */
    val recent: StateFlow<List<String>> = _recent.asStateFlow()

    private val _barSlots = MutableStateFlow(usage.slots())

    /** The six emoji of the quick bar, by how much we used them. */
    val barSlots: StateFlow<List<String>> = _barSlots.asStateFlow()

    private val _reactorsOf = MutableStateFlow<String?>(null)

    /** The local id of the message whose reactors the sheet names, or null while it is shut. */
    val reactorsOf: StateFlow<String?> = _reactorsOf.asStateFlow()

    private val _reactorsTab = MutableStateFlow<String?>(null)

    /** The emoji whose tab the sheet opens on, or null for "All". */
    val reactorsTab: StateFlow<String?> = _reactorsTab.asStateFlow()

    /** One-shot refusals, as string resources; no replay, so one raised while away is dropped. */
    private val _notices = MutableSharedFlow<Int>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notices: SharedFlow<Int> = _notices.asSharedFlow()

    /** A tap on [emoji] under, or in the picker of, the message [messageId]: sets our reaction, replaces it, or takes it back when it is the one we hold. */
    fun react(messageId: String, emoji: String) {
        viewModelScope.launch {
            try {
                if (reactToMessage(messageId, emoji) == ReactionOutcome.REFUSED) _notices.tryEmit(R.string.message_react_refused)
                _recent.value = usage.recent()
                _barSlots.value = usage.slots()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.e(TAG, "Reaction failed: ${e.javaClass.simpleName}")
                _notices.tryEmit(R.string.message_react_refused)
            }
        }
    }

    /** Opens the sheet that names who reacted to [messageId], on the tab of [emoji] or on "All" when it is null. */
    fun showReactors(messageId: String, emoji: String? = null) {
        _reactorsTab.value = emoji
        _reactorsOf.value = messageId
    }

    fun dismissReactors() {
        _reactorsOf.value = null
        _reactorsTab.value = null
    }

    private companion object {
        const val TAG = "MessageReactions"
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
