package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.rememberModalHaze
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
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
    val modalHaze = rememberModalHaze(hazeState)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        SecureDialogWindow()

        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (modalHaze != null) {
                            Modifier.glassBlur(modalHaze)
                        } else {
                            Modifier
                        },
                    )
                    .background(
                        MaterialTheme.colorScheme.background.copy(alpha = WhistleDefaults.SCRIM_ALPHA),
                    )
                    .clickable(onClick = onDismiss),
            )

            ExportConfirmationContent(
                action = action,
                warning = warning,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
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
    val sheetShape = RoundedCornerShape(
        topStart = Dimensions.modalCornerRadius,
        topEnd = Dimensions.modalCornerRadius,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(color = MaterialTheme.colorScheme.surface, shape = sheetShape)
            .border(
                width = Dimensions.borderWidthThin,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                shape = sheetShape,
            )
            .padding(
                horizontal = Dimensions.contentPaddingHorizontal,
                vertical = Dimensions.paddingMedium,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
    ) {
        Text(
            text = stringResource(
                if (action == ExportAction.SHARE) R.string.attachment_export_confirm_share_title else R.string.attachment_export_confirm_open_title,
            ),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )

        exportConfirmationLines(warning).forEach { lineRes ->
            Text(
                text = stringResource(lineRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(top = Dimensions.sectionGap - Dimensions.textGap),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
        ) {
            GlassButton(
                text = stringResource(R.string.attachment_export_continue),
                onClick = onConfirm,
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            FlatButton(
                text = stringResource(R.string.attachment_export_cancel),
                onClick = onDismiss,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }
}
