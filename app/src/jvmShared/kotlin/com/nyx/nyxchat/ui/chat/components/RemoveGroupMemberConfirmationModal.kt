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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nyx.nyxchat.R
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
 * Confirms removing [memberName] from a group we created (`docs/protocols/groups.md`, "Leaving and removal").
 *
 * Removing tells every member, the removed one included, and cannot be undone from this device:
 * only a new invite brings the member back. So it asks first, naming the member, and says what
 * ends. Drawn as the leave confirmation is: the scrim dismisses but the platform's outside tap
 * does not, so a stray tap cannot answer it, and keeping the member is the quieter button on the
 * left. The scrim says what a tap on it does, and the sheet is a pane titled by its question.
 */
@Composable
fun RemoveGroupMemberConfirmationModal(
    memberName: String,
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
                    .clickable(
                        onClickLabel = stringResource(R.string.group_remove_confirm_cancel),
                        onClick = onDismiss,
                    ),
            )

            RemoveGroupMemberConfirmationContent(
                memberName = memberName,
                onConfirm = onConfirm,
                onDismiss = onDismiss,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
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
) {
    val sheetShape = RoundedCornerShape(
        topStart = Dimensions.modalCornerRadius,
        topEnd = Dimensions.modalCornerRadius,
    )
    val title = stringResource(R.string.group_remove_confirm_title, memberName)

    Column(
        modifier = modifier
            .fillMaxWidth()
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
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = stringResource(R.string.group_remove_confirm_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        Column(
            modifier = Modifier.fillMaxWidth().padding(top = Dimensions.sectionGap - Dimensions.textGap),
            verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
        ) {
            GlassButton(
                text = stringResource(R.string.group_remove_confirm_confirm),
                onClick = onConfirm,
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            FlatButton(
                text = stringResource(R.string.group_remove_confirm_cancel),
                onClick = onDismiss,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }
}
