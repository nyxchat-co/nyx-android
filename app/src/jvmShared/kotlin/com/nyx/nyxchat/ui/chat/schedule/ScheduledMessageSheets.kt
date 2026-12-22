package com.nyx.nyxchat.ui.chat.schedule

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.ui.chat.ChatRow
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * The sheets of the scheduled send on the chat screen, drawn from the state of
 * [ScheduledSendViewModel]: the time of the draft in the composer, and the menu of a scheduled
 * message with its text and time. A sheet whose message is no longer scheduled (it was sent, or
 * deleted, while the sheet was open) closes itself.
 *
 * @param rows the chat's rows, where a scheduled message is looked up by its id
 * @param onScheduleDraft the time chosen for the draft in the composer
 * @param asksIncognito whether the text field of an edit asks the keyboard not to learn it, as the composer does
 */
@Composable
internal fun ScheduledSendHost(
    viewModel: ScheduledSendViewModel,
    sheet: ScheduleSheet?,
    rows: List<ChatRow>,
    onScheduleDraft: (Long) -> Unit,
    asksIncognito: Boolean,
    hazeState: HazeState?,
) {
    val sheetState = sheet ?: return
    if (sheetState is ScheduleSheet.Draft) {
        ScheduleTimeSheet(
            onPick = {
                viewModel.dismiss()
                onScheduleDraft(it)
            },
            onDismiss = viewModel::dismiss,
            hazeState = hazeState,
        )
        return
    }
    val id = when (sheetState) {
        is ScheduleSheet.Menu -> sheetState.messageId
        is ScheduleSheet.EditText -> sheetState.messageId
        is ScheduleSheet.ChangeTime -> sheetState.messageId
        ScheduleSheet.Draft -> return
    }
    val row = rows.filterIsInstance<ChatRow.MessageRow>().firstOrNull { it.id == id }
    val at = row?.scheduledAt
    if (row == null || at == null) {
        LaunchedEffect(id) { viewModel.dismiss() }
        return
    }
    when (sheetState) {
        is ScheduleSheet.Menu -> ScheduledMessageMenu(
            at = at,
            // A view-once message takes no caption, so there is no text to edit
            canEditText = row.viewOnce == null,
            onEditText = { viewModel.openEditText(id) },
            onChangeTime = { viewModel.openChangeTime(id) },
            onSendNow = { viewModel.sendNow(id) },
            onDelete = { viewModel.delete(id) },
            onDismiss = viewModel::dismiss,
            hazeState = hazeState,
        )
        is ScheduleSheet.EditText -> ScheduledTextSheet(
            initial = row.content,
            hasAttachments = row.media != null,
            onSave = { viewModel.saveText(id, it, row.media != null, row.viewOnce != null) },
            asksIncognito = asksIncognito,
            onDismiss = viewModel::dismiss,
            hazeState = hazeState,
        )
        is ScheduleSheet.ChangeTime -> ScheduleTimeSheet(
            onPick = { viewModel.changeTime(id, it) },
            onDismiss = viewModel::dismiss,
            hazeState = hazeState,
        )
        ScheduleSheet.Draft -> Unit
    }
}

/** The four things a scheduled message can be given: its text, its time, its send now, its end. */
@Composable
internal fun ScheduledMessageMenu(
    at: Long,
    canEditText: Boolean,
    onEditText: () -> Unit,
    onChangeTime: () -> Unit,
    onSendNow: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.schedule_menu_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        Text(
            text = sendsAtText(at, System.currentTimeMillis()),
            fontFamily = Inter,
            fontSize = 12.sp,
            color = NyxTheme.colors.contentSecondary,
            modifier = Modifier.padding(start = 20.dp, top = 4.dp, end = 20.dp, bottom = Dimensions.textGap),
        )
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.paddingSmall)) {
            if (canEditText) ChatMenuItem(label = stringResource(R.string.schedule_menu_edit), icon = NyxIcons.Pencil, onClick = onEditText)
            ChatMenuItem(label = stringResource(R.string.schedule_menu_change_time), icon = NyxIcons.Clock, onClick = onChangeTime)
            ChatMenuItem(label = stringResource(R.string.schedule_menu_send_now), icon = NyxIcons.Send, onClick = onSendNow)
            ChatMenuItem(label = stringResource(R.string.chat_menu_action_delete), icon = NyxIcons.Trash, onClick = onDelete)
        }
    }
}

/** The text of a scheduled message, to change before it goes. A message with attachments may end up with an empty caption. */
@Composable
internal fun ScheduledTextSheet(
    initial: String,
    hasAttachments: Boolean,
    onSave: (String) -> Unit,
    asksIncognito: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    BottomSheetModal(
        title = stringResource(R.string.schedule_edit_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        FloatingSheetActions(
            modifier = Modifier.weight(1f, fill = false),
            buttons = {
                GlassButton(
                    text = stringResource(R.string.schedule_edit_save),
                    onClick = { onSave(text) },
                    enabled = hasAttachments || MessageText.hasText(text.trim()),
                    fillMaxWidth = true,
                    icon = null,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.button_cancel),
                    onClick = onDismiss,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            },
        ) {
            NoPersonalizedLearning(enabled = asksIncognito) {
                GlassTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = stringResource(R.string.schedule_edit_title),
                    modifier = Modifier.padding(horizontal = 24.dp).liftedOverButton(),
                    keyboardOptions = ComposerKeyboard.keyboardOptions(asksIncognito),
                    maxLines = 6,
                )
            }
        }
    }
}
