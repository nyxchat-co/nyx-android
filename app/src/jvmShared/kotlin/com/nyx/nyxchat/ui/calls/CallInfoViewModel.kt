package com.nyx.nyxchat.ui.calls

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.usecase.DeleteCallsUseCase
import com.nyx.nyxchat.domain.call.usecase.ObserveConversationCallsUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.canBeCalled
import com.nyx.nyxchat.domain.model.isLiveDirect
import com.nyx.nyxchat.ui.base.BaseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject

@HiltViewModel
class CallInfoViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    observeCalls: ObserveConversationCallsUseCase,
    getConversation: GetConversationByIdUseCase,
    private val deleteCalls: DeleteCallsUseCase,
    observeChatSetup: ObserveChatSetupUseCase,
) : BaseViewModel() {
    val conversationId: String = checkNotNull(savedStateHandle[ARG_CONVERSATION_ID])

    private val confirmingDelete = MutableStateFlow(false)

    val uiState: StateFlow<CallInfoUiState> = combine(
        observeCalls(conversationId),
        flow { emitAll(getConversation(conversationId)) },
        confirmingDelete,
        observeChatSetup(conversationId),
        observeChatSetup.noCall(),
    ) { calls, contact, confirming, setup, noCall ->
        CallInfoUiState(calls = calls, contact = contact, isLoaded = true, confirmingDelete = confirming, isSetUp = setup == null && conversationId !in noCall)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CallInfoUiState())

    fun onDeleteLogClicked() = confirmingDelete.update { true }

    fun onDeleteLogDismissed() = confirmingDelete.update { false }

    fun onDeleteLogConfirmed() {
        confirmingDelete.update { false }
        launchWithErrorHandling { deleteCalls.forContact(conversationId) }
    }

    companion object {
        const val ARG_CONVERSATION_ID = "conversationId"
    }
}

data class CallInfoUiState(
    val calls: List<CallLogRow> = emptyList(),
    val contact: Conversation? = null,
    val isLoaded: Boolean = false,
    val confirmingDelete: Boolean = false,
    /** False in a chat this linked device cannot write in yet or may not call from. */
    val isSetUp: Boolean = true,
) {
    val canCall: Boolean get() = isSetUp && contact?.canBeCalled() == true

    /** Every call is gone, here or by a clear in the tab: the screen leaves. */
    val isEmpty: Boolean get() = isLoaded && calls.isEmpty()

    val blocked: Boolean get() = contact?.blocked == true

    /** A live one-to-one chat: calls and block apply to it, whether or not it is blocked now. */
    val isLiveContact: Boolean get() = contact?.isLiveDirect() == true
}
