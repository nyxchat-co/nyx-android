package com.nyx.nyxchat.ui.contactinfo

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.control.LinkMatch
import com.nyx.nyxchat.domain.control.usecase.ConfirmVerifyLinkUseCase
import com.nyx.nyxchat.domain.control.usecase.ResolveVerifyLinkUseCase
import com.nyx.nyxchat.domain.invite.PendingVerifyLinkStore
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the sheet of an opened verification link shows. */
sealed interface VerifyLinkUiState {
    /** No link waits. */
    data object Idle : VerifyLinkUiState

    /** The link is [contactName]'s for the chat [conversationId]: ask whether to verify it. */
    data class Confirm(val conversationId: String, val contactName: String) : VerifyLinkUiState {
        // The name is the contact's
        override fun toString(): String = "Confirm"
    }

    /** The link is one this device made for a contact. */
    data object Own : VerifyLinkUiState

    /** The link matches no contact's current security code. */
    data object NoMatch : VerifyLinkUiState
}

/**
 * The sheet of a verification link opened from outside Nyx (`PendingVerifyLinkStore`). The link is
 * read, and the chats looked at, only while the sheet's host is collecting [uiState], and that is
 * only past the PIN: a link that arrives while the app is locked waits in the store untouched, and one
 * the lock closed the database under stays there for the next PIN.
 */
@HiltViewModel
class VerifyLinkViewModel @Inject constructor(
    private val store: PendingVerifyLinkStore,
    private val resolveVerifyLink: ResolveVerifyLinkUseCase,
    private val confirmVerifyLink: ConfirmVerifyLinkUseCase,
) : BaseViewModel() {

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<VerifyLinkUiState> = store.awaiting
        .mapLatest { link ->
            if (link == null) {
                VerifyLinkUiState.Idle
            } else {
                when (val match = resolveVerifyLink(link)) {
                    is LinkMatch.Match -> VerifyLinkUiState.Confirm(match.conversationId, match.contactName)
                    LinkMatch.Own -> VerifyLinkUiState.Own
                    LinkMatch.None -> VerifyLinkUiState.NoMatch
                }
            }
        }
        .catch { e ->
            if (e is CancellationException) throw e
            // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds
            Logger.w(TAG, "A verification link could not be looked up: ${e.javaClass.simpleName}")
            if (!e.isLockRefusal()) store.cancel()
            emit(VerifyLinkUiState.Idle)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), VerifyLinkUiState.Idle)

    /** The user confirmed the sheet: [conversationId] is verified and the link is forgotten, unless the lock came first. */
    fun onConfirmed(conversationId: String) {
        viewModelScope.launch {
            try {
                confirmVerifyLink(conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "A verification link could not be applied: ${e.javaClass.simpleName}")
                // Not applied: the sheet asks again after the PIN
                if (e.isLockRefusal()) return@launch
            }
            store.cancel()
        }
    }

    /** The user closed the sheet: the link is forgotten. */
    fun onDismissed() = store.cancel()

    private companion object {
        const val TAG = "VERIFY_LINK"
        const val STOP_TIMEOUT_MS = 0L
    }
}
