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
import com.nyx.nyxchat.ui.components.ConfirmationActions
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.confirmationSheet
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import dev.chrisbanes.haze.HazeState

/**
 * Warns before the first voice note in a whistle thread that the voice can identify the sender.
 * Drawn as the export confirmation is: the scrim and Back dismiss, the platform's outside tap
 * does not. "Write instead" is the main button and leaves for the text field; "Record anyway" is
 * the quieter one, and the next hold of the mic records.
 */
@Composable
fun WhistleVoiceWarningModal(
    onWriteInstead: () -> Unit,
    onRecordAnyway: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    ModalFrame(onDismiss = onDismiss, modifier = modifier, hazeState = hazeState) {
        WhistleVoiceWarningContent(
            onWriteInstead = onWriteInstead,
            onRecordAnyway = onRecordAnyway,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** The sheet of the warning without the dialog window: the previewable and testable half. */
@Composable
fun WhistleVoiceWarningContent(
    onWriteInstead: () -> Unit,
    onRecordAnyway: () -> Unit,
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
            text = stringResource(R.string.whistles_voice_warning_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = look.textAlign,
        )
        Text(
            text = stringResource(R.string.whistles_voice_warning_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = look.textAlign,
            modifier = Modifier.fillMaxWidth(),
        )

        ConfirmationActions(
            confirm = stringResource(R.string.whistles_voice_write_instead),
            onConfirm = onWriteInstead,
            cancel = stringResource(R.string.whistles_voice_record_anyway),
            onCancel = onRecordAnyway,
        )
    }
}
