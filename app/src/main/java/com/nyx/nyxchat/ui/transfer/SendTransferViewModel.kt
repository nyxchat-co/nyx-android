package com.nyx.nyxchat.ui.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * The screen's side of "Transfer to a new phone": the PIN prompt in front of the start, and the
 * taps handed on to [SendTransferRun], which owns the transfer and outlives this view model.
 */
@HiltViewModel
class SendTransferViewModel @Inject constructor(
    private val run: SendTransferRun,
    pinStepUp: PinStepUp,
) : ViewModel() {
    val uiState: StateFlow<SendTransferUiState> = run.state

    /** The PIN prompt that stands in front of the start; the screen shows it. */
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    /**
     * The user tapped Start. The transfer hands the new phone every key, so the PIN is asked again
     * first ([stepUp]), however fresh the unlock is; the transfer starts on the right PIN.
     */
    fun onStartClicked() {
        if (uiState.value.phase !is SendTransferPhase.Explainer) return
        stepUp.require { run.start() }
    }

    fun onDigitsEntered(digits: String) = run.enterDigits(digits)

    /** The user says the digits differ, or leaves: the session ends and the phone stays as it is. */
    fun onCancelClicked() = run.cancel()

    fun onTryAgain() = run.tryAgain()

    /** After the new phone has the account but erasing failed: try the erase again. */
    fun onRetryErase() = run.retryErase()

    /** The screen has shown how the transfer ended. */
    fun onOutcomeShown() = run.markSeen()

    override fun onCleared() = run.screenGone()
}
