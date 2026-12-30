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
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.ui.components.ConfirmationActions
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.confirmationSheet
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import dev.chrisbanes.haze.HazeState

/**
 * Asks before a received file goes to another app for "Open with" or "Share" (`docs/protocols/attachments.md`, "On the device"):
 * the other app may go online and give away the IP address and the moment
 * the file was opened, which the always-relay rule otherwise keeps from peers; an office document
 * adds that it often loads content from the internet.
 *
 * Drawn as the external-link confirmation of the Whistles directory is, which asks the same kind
 * of question: the scrim dismisses but the platform's outside tap does not, so only the button can
 * mean "go ahead", and staying is the quieter button on the left.
 */
@Composable
fun ExportConfirmationModal(
    action: ExportAction,
    warning: ExportWarning,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    ModalFrame(onDismiss = onDismiss, modifier = modifier, hazeState = hazeState) {
        ExportConfirmationContent(
            action = action,
            warning = warning,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/**
 * The sheet of the confirmation without the dialog window: the previewable and testable half. The
 * title names the action, the lines are [exportConfirmationLines] of [warning], and the buttons are
 * Cancel and Continue.
 */
@Composable
fun ExportConfirmationContent(
    action: ExportAction,
    warning: ExportWarning,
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
            text = stringResource(
                if (action == ExportAction.SHARE) R.string.attachment_export_confirm_share_title else R.string.attachment_export_confirm_open_title,
            ),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = look.textAlign,
        )

        exportConfirmationLines(warning).forEach { lineRes ->
            Text(
                text = stringResource(lineRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                textAlign = look.textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ConfirmationActions(
            confirm = stringResource(R.string.attachment_export_continue),
            onConfirm = onConfirm,
            cancel = stringResource(R.string.attachment_export_cancel),
            onCancel = onDismiss,
        )
    }
}
