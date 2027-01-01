package com.nyx.nyxchat.ui.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.ui.components.DeleteConfirmationModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationType
import com.nyx.nyxchat.ui.components.MuteSheet
import com.nyx.nyxchat.ui.components.UnreachableDeleteModal
import com.nyx.nyxchat.ui.components.alsoDeleteChoice
import com.nyx.nyxchat.ui.components.getDeleteConfirmationType
import com.nyx.nyxchat.ui.hidden.SecretCodeEntrySheet
import com.nyx.nyxchat.ui.hidden.SecretCodeSheet
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.whistles.components.CloseWhistleConfirmationModal
import dev.chrisbanes.haze.HazeState

/** Whether [state] has a dialog up, which the host screen counts as a modal for its blur. */
val ConversationSelectionState.hasDialog: Boolean
    get() = pendingConfirmation != null || askingMute || awaitingNewCode || awaitingCode || hasUnreachable

/**
 * The dialogs of a list's selection: the sheet that asks how long to mute, the sheet that asks the secret code for a hide (or for a hidden
 * note to self), the PIN step-up and the sheet that sets a code when a hide finds none, and the one
 * confirmation of a delete or a close. Draws nothing while none is up.
 */
@Composable
fun ConversationSelectionDialogs(
    selection: ConversationSelection,
    hazeState: HazeState?,
) {
    val state by selection.state.collectAsStateWithLifecycle()

    PinStepUpHost(selection.stepUp, subtitle = stringResource(R.string.secret_code_step_up_subtitle))

    when (state.pendingConfirmation) {
        ConversationAction.DELETE -> DeleteConfirmationModal(
            isVisible = true,
            itemType = if (state.count == 1) {
                getDeleteConfirmationType(state.soleType, state.soleStatus)
            } else {
                DeleteConfirmationType.SELECTION
            },
            onDeleteConfirmed = selection::onConfirm,
            onDismiss = selection::onDismissConfirm,
            hazeState = hazeState,
            count = state.count,
            alsoDelete = if (state.deleteReachesOtherSide) alsoDeleteChoice(state.count, state.soleType, state.soleName) else null,
            asAdmin = state.asAdmin,
            onSuccessorChosen = selection::onSuccessorChosen,
            passesAdminOn = state.passesAdminOn,
        )
        ConversationAction.CLOSE_WHISTLE -> CloseWhistleConfirmationModal(
            onConfirm = { selection.onConfirm() },
            onDismiss = selection::onDismissConfirm,
            hazeState = hazeState,
        )
        else -> Unit
    }

    if (state.askingMute) {
        MuteSheet(onChoose = selection::onMuteChosen, onDismiss = selection::onDismissMute, hazeState = hazeState)
    }

    state.unreachableName?.let { name ->
        UnreachableDeleteModal(
            name = name,
            onTryAgain = selection::onRetryUnreachable,
            onThisPhoneOnly = selection::onDeleteUnreachableLocally,
            onDismiss = selection::onDismissUnreachable,
            hazeState = hazeState,
        )
    }

    if (state.awaitingCode) {
        SecretCodeEntrySheet(onSubmit = selection::onCode, onDismiss = selection::onCodeDismissed)
    }

    if (state.awaitingNewCode) {
        SecretCodeSheet(
            error = state.newCodeError,
            onSubmit = selection::onNewCode,
            onDismiss = selection::onNewCodeDismissed,
        )
    }
}
