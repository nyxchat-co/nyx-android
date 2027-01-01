package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.LeaveAsAdmin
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
 * ends (the group's messages). The admin is also asked who takes over ("Handing the group over"): [asAdmin] lists who can,
 * or says that nobody can. On a linked device it says to leave on the main device, and offers nothing but closing.
 * Drawn as the close-whistle confirmation is, the other question of
 * this kind: the scrim dismisses but the platform's outside tap does not, so a stray tap cannot
 * answer it, and staying is the quieter button on the left.
 */
@Composable
fun LeaveGroupConfirmationModal(
    asAdmin: LeaveAsAdmin?,
    onSuccessorChosen: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    ModalFrame(onDismiss = onDismiss, modifier = modifier, hazeState = hazeState) {
        LeaveGroupConfirmationContent(
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            modifier = Modifier.align(Alignment.BottomCenter),
            asAdmin = asAdmin,
            onSuccessorChosen = onSuccessorChosen,
        )
    }
}

/**
 * The sheet of the confirmation without the dialog window: the previewable and testable half. The
 * buttons are Cancel and Leave, or Close alone where this device does not leave the group.
 */
@Composable
fun LeaveGroupConfirmationContent(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    asAdmin: LeaveAsAdmin? = null,
    onSuccessorChosen: (String) -> Unit = {},
) {
    val look = LocalModalLook.current
    val onMainDevice = asAdmin is LeaveAsAdmin.OnMainDevice
    val choose = asAdmin as? LeaveAsAdmin.Choose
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

        SheetText(stringResource(if (onMainDevice) R.string.group_leave_on_main else R.string.group_leave_confirm_body))

        if (choose != null) {
            // A long list gives up height before the buttons do; a window's panel scrolls as a whole, so there it only stops growing
            SuccessorChooser(choose, onSuccessorChosen, listModifier = if (look.isWindow) Modifier else Modifier.weight(1f, fill = false))
        }

        ConfirmationActions(
            confirm = stringResource(if (onMainDevice) R.string.button_close else R.string.group_leave_confirm_confirm),
            onConfirm = if (onMainDevice) onDismiss else onConfirm,
            cancel = if (onMainDevice) null else stringResource(R.string.group_leave_confirm_cancel),
            onCancel = onDismiss,
        )
    }
}

/**
 * Who takes over the group ("Handing the group over"): the members who can, one of them picked, or the word that nobody can.
 * It draws into the column it is called in; [listModifier] sizes the list there.
 */
@Composable
internal fun SuccessorChooser(choose: LeaveAsAdmin.Choose, onSuccessorChosen: (String) -> Unit, listModifier: Modifier = Modifier) {
    if (choose.candidates.isEmpty()) {
        SheetText(stringResource(R.string.group_admin_nobody))
        return
    }
    val isWindow = LocalModalLook.current.isWindow
    SheetText(stringResource(R.string.group_admin_choose))
    Column(
        modifier = listModifier
            .heightIn(max = Dimensions.sheetListMaxHeight)
            .verticalScroll(rememberScrollState())
            .selectableGroup(),
    ) {
        choose.candidates.forEach { candidate ->
            val selected = candidate.groupDid == choose.chosen
            if (isWindow) {
                CheckedChoiceRow(label = candidate.name, selected = selected, onClick = { onSuccessorChosen(candidate.groupDid) })
            } else {
                RadioChoiceRow(label = candidate.name, selected = selected, onClick = { onSuccessorChosen(candidate.groupDid) })
            }
        }
    }
    if (choose.someNotListed) SheetText(stringResource(R.string.group_admin_unlisted))
}

@Composable
private fun SheetText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
        textAlign = LocalModalLook.current.textAlign,
        modifier = Modifier.fillMaxWidth(),
    )
}
