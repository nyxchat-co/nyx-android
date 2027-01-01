package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.chat.LeaveAsAdmin
import com.nyx.nyxchat.ui.chat.components.SuccessorChooser
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * The choice to also delete on the other side: a [label] for the unticked checkbox, and a [note]
 * under it, shown while it is ticked, that says what the request can and cannot do.
 */
class AlsoDeleteChoice(val label: String, val note: String)

/**
 * Delete confirmation modal. With [alsoDelete] it offers one unticked checkbox, and
 * [onDeleteConfirmed] is told whether it was ticked. With [asAdmin], for the chat of a group we are the admin of, it asks who
 * takes over, as leaving does.
 */
@Composable
fun DeleteConfirmationModal(
    isVisible: Boolean,
    itemType: DeleteConfirmationType,
    onDeleteConfirmed: (alsoOnOtherSide: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    /** How many conversations the answer covers; read for [DeleteConfirmationType.SELECTION] only. */
    count: Int = 1,
    /** A heading above the question. */
    title: String? = null,
    /** Replaces the text of [itemType]'s question. */
    message: String? = null,
    /** Replaces the label of the confirming button. */
    confirmLabel: String? = null,
    alsoDelete: AlsoDeleteChoice? = null,
    /** A second, quieter action under the buttons, such as deleting on this phone only. */
    secondaryLabel: String? = null,
    onSecondary: () -> Unit = {},
    asAdmin: LeaveAsAdmin.Choose? = null,
    onSuccessorChosen: (String) -> Unit = {},
    /** Says that groups we are the admin of go to somebody else, for several conversations at once. */
    passesAdminOn: Boolean = false,
) {
    if (!isVisible) return

    var alsoChecked by rememberSaveable { mutableStateOf(false) }

    val adminNote = if (passesAdminOn) stringResource(R.string.group_admin_automatic) else null
    val question = message ?: when (itemType) {
        DeleteConfirmationType.CHAT -> stringResource(R.string.delete_confirmation_chat)
        DeleteConfirmationType.GROUP -> stringResource(R.string.delete_confirmation_group)
        DeleteConfirmationType.ACTIVE_GROUP -> stringResource(R.string.delete_confirmation_active_group)
        DeleteConfirmationType.CONTACT -> stringResource(R.string.delete_confirmation_contact)
        DeleteConfirmationType.SELECTION -> stringResource(R.string.delete_confirmation_selection, count)
    }

    val text = listOfNotNull(question, adminNote).joinToString("\n\n")

    val confirm = confirmLabel ?: stringResource(R.string.delete_confirmation_delete)
    val cancel = stringResource(R.string.delete_confirmation_cancel)
    val onConfirm = {
        onDeleteConfirmed(alsoDelete != null && alsoChecked)
        onDismiss()
    }
    val onSecondaryChosen = {
        onSecondary()
        onDismiss()
    }

    ModalFrame(onDismiss = onDismiss, modifier = modifier, scrim = NyxTheme.colors.scrim, hazeState = hazeState) {
        if (LocalModalLook.current.isWindow) {
            WindowNotice(
                title = title,
                message = text,
                extra = {
                    asAdmin?.let { SuccessorChooser(it, onSuccessorChosen) }
                    alsoDelete?.let { AlsoDeleteRow(it, checked = alsoChecked, onCheckedChange = { alsoChecked = it }) }
                },
            ) {
                secondaryLabel?.let { FlatButton(text = it, onClick = onSecondaryChosen, size = ButtonSize.Window) }
                FlatButton(text = cancel, onClick = onDismiss, size = ButtonSize.Window)
                GlassButton(text = confirm, onClick = onConfirm, size = ButtonSize.Window, icon = null)
            }
        } else {
            // Bottom modal
            Box(
                modifier = Modifier
                    .widthIn(max = Dimensions.contentMaxWidth)
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(
                        color = NyxTheme.colors.sheetGlassStrong,
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 40.dp, vertical = 40.dp)
                    .padding(bottom = 20.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Dimensions.sectionGap),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    // Warning triangle icon
                    NyxIcon(
                        glyph = NyxIcons.AlertTriangle,
                        contentDescription = stringResource(R.string.content_desc_delete_warning),
                        modifier = Modifier.size(40.dp),
                        tint = NyxTheme.colors.errorText,
                    )

                    if (title != null) {
                        Text(
                            text = title,
                            fontFamily = BricolageGrotesque,
                            fontWeight = FontWeight.Medium,
                            fontSize = 20.sp,
                            color = NyxTheme.colors.content,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    // Confirmation message
                    Text(
                        text = text,
                        fontFamily = Inter,
                        fontWeight = FontWeight.Normal, // Inter Regular
                        fontSize = 16.sp,
                        color = NyxTheme.colors.content,
                        textAlign = TextAlign.Center,
                        lineHeight = 24.sp,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (asAdmin != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.textGap), modifier = Modifier.fillMaxWidth()) {
                            SuccessorChooser(asAdmin, onSuccessorChosen)
                        }
                    }

                    if (alsoDelete != null) {
                        AlsoDeleteRow(alsoDelete, checked = alsoChecked, onCheckedChange = { alsoChecked = it })
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap)) {
                        GlassButton(
                            text = confirm,
                            onClick = onConfirm,
                            fillMaxWidth = true,
                            icon = null,
                            size = ButtonSize.Medium,
                        )
                        FlatButton(
                            text = cancel,
                            onClick = onDismiss,
                            fillMaxWidth = true,
                            size = ButtonSize.Medium,
                        )
                    }

                    if (secondaryLabel != null) {
                        Text(
                            text = secondaryLabel,
                            fontFamily = Inter,
                            fontWeight = FontWeight.Medium,
                            fontSize = 16.sp,
                            color = NyxTheme.colors.content,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button, onClick = onSecondaryChosen)
                                .padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The "also delete on the other side" choice for [count] conversations: of one [type] named [name],
 * or, for several, the general one. Null for a type that has no other side.
 */
@Composable
fun alsoDeleteChoice(count: Int, type: ConversationType?, name: String?): AlsoDeleteChoice? {
    val shown = name.orEmpty()
    return when {
        count > 1 -> AlsoDeleteChoice(stringResource(R.string.delete_also_many), stringResource(R.string.delete_also_many_note))
        type == ConversationType.DIRECT -> AlsoDeleteChoice(stringResource(R.string.delete_also_direct, shown), stringResource(R.string.delete_also_direct_note, shown))
        type == ConversationType.GROUP -> AlsoDeleteChoice(stringResource(R.string.delete_also_group), stringResource(R.string.delete_also_group_note))
        type == ConversationType.WHISTLE -> AlsoDeleteChoice(stringResource(R.string.delete_also_whistle, shown), stringResource(R.string.delete_also_whistle_note, shown))
        else -> null
    }
}

/**
 * What a delete for everyone of a whistle says when its organisation could not be asked: nothing
 * was deleted anywhere, and the person tries again, deletes on this phone only, or cancels.
 */
@Composable
fun UnreachableDeleteModal(
    name: String,
    onTryAgain: () -> Unit,
    onThisPhoneOnly: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    DeleteConfirmationModal(
        isVisible = true,
        itemType = DeleteConfirmationType.CHAT,
        onDeleteConfirmed = { onTryAgain() },
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        title = stringResource(R.string.delete_unreachable_title, name),
        message = stringResource(R.string.delete_unreachable_message),
        confirmLabel = stringResource(R.string.delete_unreachable_retry),
        secondaryLabel = stringResource(R.string.delete_unreachable_phone_only),
        onSecondary = onThisPhoneOnly,
    )
}

/** The unticked checkbox of [choice], with its note under it while it is ticked. */
@Composable
private fun AlsoDeleteRow(choice: AlsoDeleteChoice, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange),
        ) {
            SelectionMark(selected = checked)
            Text(
                text = choice.label,
                fontFamily = Inter,
                fontWeight = FontWeight.Medium,
                fontSize = 16.sp,
                color = NyxTheme.colors.content,
                modifier = Modifier.weight(1f),
            )
        }
        if (checked) {
            Text(
                text = choice.note,
                fontFamily = Inter,
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = NyxTheme.colors.contentHint,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Enum to determine what type of item is being deleted
 */
enum class DeleteConfirmationType {
    CHAT,

    /** A group we no longer take part in: deleting it removes only the copy on this device. */
    GROUP,

    /**
     * An ACTIVE group: deleting it leaves the group first, and tells its members
     * (`docs/protocols/groups.md`, "Leaving and removal").
     */
    ACTIVE_GROUP,
    CONTACT,

    /** Several conversations at once, of any type: one answer for all of them. */
    SELECTION,
}

/**
 * Helper function to determine delete confirmation type from conversation. [status] tells an
 * ACTIVE group, which the delete leaves first, from one we already left.
 */
fun getDeleteConfirmationType(
    conversationType: ConversationType?,
    status: ConversationStatus? = null,
): DeleteConfirmationType = when (conversationType) {
    ConversationType.GROUP -> if (status == ConversationStatus.ACTIVE) DeleteConfirmationType.ACTIVE_GROUP else DeleteConfirmationType.GROUP
    ConversationType.DIRECT -> DeleteConfirmationType.CHAT
    ConversationType.WHISTLE -> DeleteConfirmationType.CHAT
    ConversationType.NOTE_TO_SELF -> DeleteConfirmationType.CHAT
    null -> DeleteConfirmationType.CONTACT
}
