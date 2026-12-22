package com.nyx.nyxchat.ui.storage

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.storage.ChatStorageUsage
import com.nyx.nyxchat.domain.storage.MediaAge
import com.nyx.nyxchat.domain.storage.usecase.ClearChatOnThisPhoneUseCase
import com.nyx.nyxchat.domain.storage.usecase.DeleteOldMediaUseCase
import com.nyx.nyxchat.domain.storage.usecase.GetChatStorageUsageUseCase
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** The confirmation the user has been asked for and not answered yet. */
sealed interface StorageChatConfirmation {
    data class DeleteMedia(val age: MediaAge) : StorageChatConfirmation

    data object ClearChat : StorageChatConfirmation
}

data class StorageChatUiState(
    val isLoading: Boolean = true,
    val usage: ChatStorageUsage? = null,
    val confirmation: StorageChatConfirmation? = null,
    val isWorking: Boolean = false,
    val notice: StorageNotice? = null,
    /** Set once the chat is gone from the list of chats using storage; the screen leaves. */
    val isGone: Boolean = false,
)

/** One chat's storage: its usage, "Delete media older than…" for it, and "Clear this chat on this phone". */
@HiltViewModel
class StorageChatViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val getChatUsage: GetChatStorageUsageUseCase,
    private val deleteOldMedia: DeleteOldMediaUseCase,
    private val clearChat: ClearChatOnThisPhoneUseCase,
) : ViewModel() {
    private val conversationId: String = checkNotNull(savedStateHandle[ARG_CONVERSATION_ID])

    private val _uiState = MutableStateFlow(StorageChatUiState())
    val uiState: StateFlow<StorageChatUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    private fun refresh() {
        viewModelScope.launch {
            try {
                val usage = getChatUsage(conversationId)
                _uiState.update { it.copy(isLoading = false, usage = usage, isGone = usage == null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Chat usage not read: ${e.javaClass.simpleName}")
                _uiState.update { it.copy(isLoading = false, notice = StorageNotice.Failed) }
            }
        }
    }

    fun onDeleteMediaAgeChosen(age: MediaAge) {
        _uiState.update { it.copy(confirmation = StorageChatConfirmation.DeleteMedia(age)) }
    }

    fun onClearChatClicked() {
        _uiState.update { it.copy(confirmation = StorageChatConfirmation.ClearChat) }
    }

    fun onConfirmationDismissed() {
        _uiState.update { it.copy(confirmation = null) }
    }

    fun onConfirmed() {
        val confirmation = _uiState.value.confirmation ?: return
        _uiState.update { it.copy(confirmation = null, isWorking = true, notice = null) }
        viewModelScope.launch {
            val notice = try {
                when (confirmation) {
                    is StorageChatConfirmation.DeleteMedia -> {
                        val removal = deleteOldMedia(confirmation.age, conversationId)
                        if (removal.items == 0) StorageNotice.NothingToRemove else StorageNotice.MediaRemoved(removal.bytes)
                    }
                    StorageChatConfirmation.ClearChat -> {
                        val cleared = clearChat(conversationId)
                        if (cleared.messages == 0) StorageNotice.NothingToRemove else StorageNotice.ChatCleared
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Storage action failed: ${e.javaClass.simpleName}")
                StorageNotice.Failed
            }
            _uiState.update { it.copy(isWorking = false, notice = notice) }
            refresh()
        }
    }

    fun onNoticeShown() {
        _uiState.update { it.copy(notice = null) }
    }

    companion object {
        const val ARG_CONVERSATION_ID = "conversationId"
        private const val TAG = "StorageChatVM"
    }
}
