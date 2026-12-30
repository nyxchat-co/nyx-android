package com.nyx.nyxchat.ui.whistles.components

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
import dev.chrisbanes.haze.HazeState

/**
 * Confirms closing a whistle.
 *
 * Closing is not reversible and it tells the other side, which is why it asks rather than acting
 * on the menu tap. Same bottom-sheet shape as `DeleteConfirmationModal`, but drawn entirely from
 * theme tokens: there is no design frame behind this dialog, so there are no exact values to
 * preserve, and inventing literals to imitate a neighbouring screen would be worse than using the
 * palette the screen already has.
 *
 * `dismissOnClickOutside` is off for the same reason it is off on the delete dialog: a stray tap
 * on the scrim should not be able to answer a question this consequential either way.
 */
@Composable
fun CloseWhistleConfirmationModal(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    ModalFrame(onDismiss = onDismiss, modifier = modifier, hazeState = hazeState) {
        val look = LocalModalLook.current
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .confirmationSheet(vertical = Dimensions.paddingXLarge),
            horizontalAlignment = look.alignment,
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
        ) {
            Text(
                text = stringResource(R.string.whistles_close_confirm_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = look.textAlign,
                modifier = Modifier.semantics { heading() },
            )

            Text(
                text = stringResource(R.string.whistles_close_confirm_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(
                    alpha = WhistleDefaults.SECONDARY_ALPHA,
                ),
                textAlign = look.textAlign,
                modifier = Modifier.fillMaxWidth(),
            )

            ConfirmationActions(
                confirm = stringResource(R.string.whistles_close_confirm_confirm),
                onConfirm = onConfirm,
                cancel = stringResource(R.string.whistles_close_confirm_cancel),
                onCancel = onDismiss,
            )
        }
    }
}
