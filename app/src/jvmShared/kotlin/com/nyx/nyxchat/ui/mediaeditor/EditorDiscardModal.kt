package com.nyx.nyxchat.ui.mediaeditor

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

/**
 * Asks whether to throw the edits away, when the editor is closed with some (`docs/protocols/attachments.md`). Drawn as the leave-group confirmation is: the scrim and Back keep editing, a stray tap
 * outside the sheet answers nothing, and keeping the edits is the quieter button.
 */
@Composable
internal fun EditorDiscardModal(
    onDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The phone's editor is not blurred behind this one, a window's content is
    ModalFrame(onDismiss = onKeepEditing, modifier = modifier, blursBehind = LocalModalLook.current.isWindow) {
        val look = LocalModalLook.current
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .confirmationSheet(),
            horizontalAlignment = look.alignment,
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
        ) {
            Text(
                text = stringResource(R.string.editor_discard_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = look.textAlign,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.editor_discard_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                textAlign = look.textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
            ConfirmationActions(
                confirm = stringResource(R.string.editor_discard_confirm),
                onConfirm = onDiscard,
                cancel = stringResource(R.string.editor_discard_keep),
                onCancel = onKeepEditing,
            )
        }
    }
}
