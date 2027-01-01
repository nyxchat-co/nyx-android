package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.ConfirmationActions
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.sheetOnPhone
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import dev.chrisbanes.haze.HazeState

/**
 * Confirms removing [memberName] from a group we administer (`docs/protocols/groups.md`, "Leaving and removal").
 *
 * Removing tells every member, the removed one included, and cannot be undone from this device:
 * only a new invite brings the member back. So it asks first, naming the member, and says what
 * ends. Drawn as the leave confirmation is: the scrim dismisses but the platform's outside tap
 * does not, so a stray tap cannot answer it, and keeping the member is the quieter button on the
 * left. The scrim says what a tap on it does, and the sheet is a pane titled by its question. With [missesSomeone], an
 * admin who was handed the group is told that a member on an old version may not learn of the removal.
 */
@Composable
fun RemoveGroupMemberConfirmationModal(
    memberName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    missesSomeone: Boolean = false,
) {
    ModalFrame(
        onDismiss = onDismiss,
        modifier = modifier,
        dismissLabel = stringResource(R.string.group_remove_confirm_cancel),
        hazeState = hazeState,
    ) {
        RemoveGroupMemberConfirmationContent(
            memberName = memberName,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            modifier = Modifier.align(Alignment.BottomCenter),
            missesSomeone = missesSomeone,
        )
    }
}

/**
 * The sheet of the confirmation without the dialog window: the previewable and testable half. The
 * buttons are Cancel and Remove.
 */
@Composable
fun RemoveGroupMemberConfirmationContent(
    memberName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    missesSomeone: Boolean = false,
) {
    val look = LocalModalLook.current
    val sheetShape = RoundedCornerShape(
        topStart = Dimensions.modalCornerRadius,
        topEnd = Dimensions.modalCornerRadius,
    )
    val title = stringResource(R.string.group_remove_confirm_title, memberName)

    Column(
        modifier = modifier
            .sheetOnPhone {
                fillMaxWidth()
                    .semantics { paneTitle = title }
                    .background(color = MaterialTheme.colorScheme.surface, shape = sheetShape)
                    .border(
                        width = Dimensions.borderWidthThin,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                        shape = sheetShape,
                    )
                    .padding(
                        horizontal = Dimensions.contentPaddingHorizontal,
                        vertical = Dimensions.paddingMedium,
                    )
            },
        horizontalAlignment = look.alignment,
        verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = look.textAlign,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = stringResource(R.string.group_remove_confirm_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = look.textAlign,
            modifier = Modifier.fillMaxWidth(),
        )

        if (missesSomeone) {
            Text(
                text = stringResource(R.string.group_remove_confirm_old_members),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                textAlign = look.textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ConfirmationActions(
            confirm = stringResource(R.string.group_remove_confirm_confirm),
            onConfirm = onConfirm,
            cancel = stringResource(R.string.group_remove_confirm_cancel),
            onCancel = onDismiss,
        )
    }
}
