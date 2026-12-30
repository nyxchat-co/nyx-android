package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.ConfirmationActions
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.confirmationSheet
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import dev.chrisbanes.haze.HazeState

/**
 * Confirms leaving a group (`docs/protocols/groups.md`, "Leaving and removal").
 *
 * Leaving tells every other member and cannot be undone from this device: only a new invite brings
 * the user back. So it asks first, and says what stays (the history, on this device) and what
 * ends (the group's messages), and to the creator also that nobody takes over what only they can do.
 * Drawn as the close-whistle confirmation is, the other question of
 * this kind: the scrim dismisses but the platform's outside tap does not, so a stray tap cannot
 * answer it, and staying is the quieter button on the left.
 */
@Composable
fun LeaveGroupConfirmationModal(
    isCreator: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    ModalFrame(onDismiss = onDismiss, modifier = modifier, hazeState = hazeState) {
        LeaveGroupConfirmationContent(
            isCreator = isCreator,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/**
 * The sheet of the confirmation without the dialog window: the previewable and testable half. The
 * buttons are Cancel and Leave.
 */
@Composable
fun LeaveGroupConfirmationContent(
    isCreator: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = LocalModalLook.current
    Column(
        modifier = modifier
            .confirmationSheet(),
        horizontalAlignment = look.alignment,
        verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
    ) {
        Text(
            text = stringResource(R.string.group_leave_confirm_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = look.textAlign,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = stringResource(if (isCreator) R.string.group_leave_confirm_body_creator else R.string.group_leave_confirm_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = look.textAlign,
            modifier = Modifier.fillMaxWidth(),
        )

        ConfirmationActions(
            confirm = stringResource(R.string.group_leave_confirm_confirm),
            onConfirm = onConfirm,
            cancel = stringResource(R.string.group_leave_confirm_cancel),
            onCancel = onDismiss,
        )
    }
}
