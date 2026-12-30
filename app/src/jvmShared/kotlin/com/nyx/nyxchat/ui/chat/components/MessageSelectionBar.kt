package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.SensitiveClipboardProvider
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.components.reachNavigationBar
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * The panel at the bottom of the chat in selection mode. It takes the composer's place: one
 * background rounded at the top and flush with the screen bottom, the [reactions] row above a
 * hairline when there is one, and under it one icon-and-label button for each of [actions], in the
 * order given. The navigation bar's inset is inside the panel.
 */
@Composable
internal fun MessageSelectionPanel(
    actions: List<MessageAction>,
    onAction: (MessageAction) -> Unit,
    modifier: Modifier = Modifier,
    reactions: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .reachNavigationBar()
            .glassFill(RoundedCornerShape(topStart = Dimensions.modalCornerRadius, topEnd = Dimensions.modalCornerRadius))
            .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
    ) {
        if (reactions != null) {
            reactions()
            HorizontalDivider(thickness = Dimensions.borderWidthThin, color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.DIVIDER_ALPHA))
        }
        MessageActionBar(actions = actions, onAction = onAction)
    }
}

/** One icon-and-label button for each of [actions], in the order given. */
@Composable
internal fun MessageActionBar(
    actions: List<MessageAction>,
    onAction: (MessageAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall, Alignment.CenterHorizontally),
    ) {
        actions.forEach { action ->
            val label = stringResource(action.labelRes())
            Column(
                modifier = Modifier
                    .defaultMinSize(minWidth = Dimensions.minTouchTarget, minHeight = Dimensions.minTouchTarget)
                    .clickable(onClickLabel = label, role = Role.Button, onClick = { onAction(action) })
                    .padding(horizontal = Dimensions.spacingMedium, vertical = Dimensions.spacingXSmall),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
            ) {
                NyxIcon(
                    glyph = action.icon(),
                    // The label under it names the action
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                    tint = NyxTheme.colors.content,
                )
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontFamily = Inter,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.content,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

internal fun MessageAction.labelRes(): Int = when (this) {
    MessageAction.COPY -> R.string.message_action_copy
    MessageAction.SELECT_TEXT -> R.string.message_action_select_text
    MessageAction.EDIT -> R.string.message_action_edit
    MessageAction.FORWARD -> R.string.message_action_forward
    MessageAction.PIN -> R.string.pin_action_pin
    MessageAction.UNPIN -> R.string.pin_action_unpin
    MessageAction.REMIND -> R.string.reminder_action_remind
    MessageAction.EDIT_REMINDER -> R.string.reminder_action_edit
    MessageAction.REMOVE_REMINDER -> R.string.reminder_action_remove
    MessageAction.DELETE -> R.string.chat_menu_action_delete
}

internal fun MessageAction.icon(): NyxGlyph = when (this) {
    MessageAction.COPY -> NyxIcons.Copy
    MessageAction.SELECT_TEXT -> NyxIcons.CursorText
    MessageAction.EDIT -> NyxIcons.Pencil
    MessageAction.FORWARD -> NyxIcons.Send
    MessageAction.PIN -> NyxIcons.Pin
    MessageAction.UNPIN -> NyxIcons.PinnedOff
    MessageAction.REMIND, MessageAction.EDIT_REMINDER -> NyxIcons.Bell
    MessageAction.REMOVE_REMINDER -> NyxIcons.X
    MessageAction.DELETE -> NyxIcons.Trash
}

/**
 * The full [text] of one message as selectable text, so the system selection handles and Copy take a
 * part of it. The bubbles stay non-selectable, so a long press on one keeps its meaning.
 */
@Composable
internal fun SelectTextSheet(
    text: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.select_text_sheet_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        SensitiveClipboardProvider {
            SelectionContainer(modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.paddingSmall)) {
                Text(text = text, style = MaterialTheme.typography.bodyLarge, color = NyxTheme.colors.content)
            }
        }
    }
}

/**
 * How to delete the selected [count] messages: "Delete for me", and "Delete for everyone"
 * only when [canDeleteForEveryone], the whole selection being ours to ask for. Each action says
 * what it does under its name. Delete for everyone is worded as the request it is: other apps may
 * ignore it and a copy may be saved, so nothing here says the message is gone for good.
 *
 * @param isWhistle the messages are in a whistle thread, where delete for me is the only way and
 *   says that the organization keeps what it received.
 */
@Composable
internal fun DeleteMessagesSheet(
    count: Int,
    canDeleteForEveryone: Boolean,
    isWhistle: Boolean,
    onDeleteForMe: () -> Unit,
    onDeleteForEveryone: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = pluralStringResource(R.plurals.message_delete_title, count, count),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        val isWindow = LocalModalLook.current.isWindow
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.paddingSmall),
            verticalArrangement = Arrangement.spacedBy(if (isWindow) Dimensions.textGap else 0.dp),
        ) {
            DeleteChoice(
                label = stringResource(R.string.message_delete_for_me),
                supporting = stringResource(
                    when {
                        isWhistle -> R.string.message_delete_whistle_supporting
                        isWindow -> R.string.desktop_delete_for_me
                        else -> R.string.message_delete_for_me_supporting
                    },
                ),
                onClick = onDeleteForMe,
            )
            if (canDeleteForEveryone) {
                DeleteChoice(
                    label = stringResource(R.string.message_delete_for_everyone),
                    supporting = stringResource(R.string.message_delete_for_everyone_supporting),
                    onClick = onDeleteForEveryone,
                )
            }
            val cancel = stringResource(R.string.button_cancel)
            if (isWindow) {
                WindowActions(Modifier.padding(top = Dimensions.paragraphGap)) {
                    FlatButton(text = cancel, onClick = onDismiss, size = ButtonSize.Window)
                }
            } else {
                ChatMenuItem(label = cancel, icon = NyxIcons.X, onClick = onDismiss)
            }
        }
    }
}

/** One way to delete, with what it does: a row of the phone's sheet, an outlined box in a window. */
@Composable
private fun DeleteChoice(label: String, supporting: String, onClick: () -> Unit) {
    if (!LocalModalLook.current.isWindow) {
        ChatMenuItem(label = label, icon = NyxIcons.Trash, onClick = onClick, supporting = supporting)
        return
    }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(Dimensions.borderWidthThin, NyxTheme.colors.content.copy(alpha = OUTLINE_ALPHA), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = Dimensions.paragraphGap),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(glyph = NyxIcons.Trash, contentDescription = null, modifier = Modifier.size(Dimensions.iconSizeSmall), tint = NyxTheme.colors.errorText)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = NyxTheme.colors.content)
            Text(text = supporting, style = MaterialTheme.typography.bodySmall, color = NyxTheme.colors.contentSecondary)
        }
    }
}

private const val OUTLINE_ALPHA = 0.15f
