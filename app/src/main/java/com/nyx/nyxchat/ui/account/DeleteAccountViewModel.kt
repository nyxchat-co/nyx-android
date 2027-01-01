package com.nyx.nyxchat.ui.account

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.account.AdminGroup
import com.nyx.nyxchat.domain.account.DeleteAccountUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider

/** What the delete account screen shows: the question, the work in progress, the failure with its two ways on, or the wipe failure with one. */
data class DeleteAccountUiState(
    val confirming: Boolean = false,
    val working: Boolean = false,
    val failed: Boolean = false,
    /** With [failed]: we are already out of a group that a try handed over. */
    val groupsLeft: Boolean = false,
    /** The server deleted the account but this phone could not be wiped: only "Erase this phone only" is left. */
    val wipeFailed: Boolean = false,
)

/**
 * Drives Settings -> Delete account. The screen reads which groups would go to a next admin ([groups]); nothing is deleted or
 * sent before the confirmation and the PIN step-up
 * ([stepUp]): the button asks, the confirmation moves to the PIN, and only a right PIN starts the
 * delete. The use case comes through a [Provider]: it reaches the database and Navia, which nothing
 * may build before the PIN opens the key gate.
 */
@HiltViewModel
class DeleteAccountViewModel
@Inject
constructor(
    private val deleteAccount: Provider<DeleteAccountUseCase>,
    pinStepUp: PinStepUp,
) : BaseViewModel() {
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    private val _uiState = MutableStateFlow(DeleteAccountUiState())
    val uiState: StateFlow<DeleteAccountUiState> = _uiState.asStateFlow()

    private val _groups = MutableStateFlow(emptyList<AdminGroup>())

    /** The groups the account administers with others in them, without the hidden ones, whose names stay off this screen. */
    val groups: StateFlow<List<AdminGroup>> = _groups.asStateFlow()

    private val _handsOver = MutableStateFlow(true)

    /** Whether the delete hands groups over at all, which at Maximum and on a linked device it does not. */
    val handsOver: StateFlow<Boolean> = _handsOver.asStateFlow()

    /** Stays once a try has handed a group over, whatever the next one does. */
    private var groupsLeft = false

    init {
        loadGroups()
    }

    private fun loadGroups() {
        viewModelScope.launch {
            try {
                _handsOver.value = deleteAccount.get().handsOverGroups()
                _groups.value = deleteAccount.get().adminGroups().filterNot { it.hidden }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The list only tells: the delete goes on without it
                Logger.w(TAG, "Groups not read: ${e.javaClass.simpleName}")
            }
        }
    }

    fun onDeleteClicked() {
        if (_uiState.value.working) return
        _uiState.value = DeleteAccountUiState(confirming = true)
    }

    fun onConfirmDismissed() {
        _uiState.update { it.copy(confirming = false) }
    }

    fun onConfirmed() {
        _uiState.update { it.copy(confirming = false) }
        stepUp.require { runDelete() }
    }

    /** "Try again" after a failure: the person already confirmed and typed the PIN for this screen. */
    fun onRetry() {
        if (_uiState.value.working) return
        runDelete()
    }

    /** "Erase this phone only": the same wipe, with no call to the server. The use case restarts the app. */
    fun onEraseOnly() {
        if (_uiState.value.working) return
        _uiState.value = DeleteAccountUiState(working = true)
        viewModelScope.launch {
            try {
                deleteAccount.get().eraseOnly()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Erase failed: ${e.javaClass.simpleName}")
                _uiState.value = DeleteAccountUiState(wipeFailed = true)
            }
        }
    }

    private fun runDelete() {
        if (_uiState.value.working) return
        _uiState.value = DeleteAccountUiState(working = true)
        viewModelScope.launch {
            val outcome = try {
                deleteAccount.get()()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Delete failed: ${e.javaClass.simpleName}")
                DeleteAccountUseCase.Outcome.Failed
            }
            // Deleted: the use case restarts the app itself, so the screen stays on its progress
            when (outcome) {
                DeleteAccountUseCase.Outcome.Failed, DeleteAccountUseCase.Outcome.FailedHandedOver -> {
                    groupsLeft = groupsLeft || outcome == DeleteAccountUseCase.Outcome.FailedHandedOver
                    _uiState.value = DeleteAccountUiState(failed = true, groupsLeft = groupsLeft)
                    loadGroups()
                }
                DeleteAccountUseCase.Outcome.WipeFailed -> _uiState.value = DeleteAccountUiState(wipeFailed = true)
                DeleteAccountUseCase.Outcome.Deleted -> Unit
            }
        }
    }

    private companion object {
        const val TAG = "DeleteAccountVM"
    }
}
