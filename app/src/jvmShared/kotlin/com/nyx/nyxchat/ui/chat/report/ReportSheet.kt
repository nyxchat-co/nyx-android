package com.nyx.nyxchat.ui.chat.report

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.chat.components.RadioChoiceRow
import com.nyx.nyxchat.ui.chat.rememberCopyToClipboard
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.platform.rememberMailOpener
import com.nyx.nyxchat.ui.settings.components.SettingsToggleRow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * The report sheet of a chat: a reason, what happened, and a button that opens the mail app with a
 * message to [ReportMail.ADDRESS] the person sends themselves. [name] is the contact or the group;
 * the switch to block as well is offered when [canBlock], and [onBlock] runs once the mail app has
 * opened, or when none could, in which case the address is shown to copy.
 */
@Composable
fun ReportSheet(
    name: String,
    canBlock: Boolean,
    onBlock: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    var reason by rememberSaveable { mutableStateOf<ReportReason?>(null) }
    var text by rememberSaveable { mutableStateOf("") }
    var alsoBlock by rememberSaveable { mutableStateOf(true) }
    var noMail by rememberSaveable { mutableStateOf(false) }
    val openMail = rememberMailOpener()
    val copy = rememberCopyToClipboard()

    BottomSheetModal(
        title = stringResource(R.string.chat_report_title, name),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        FloatingSheetActions(
            modifier = Modifier.weight(1f, fill = false),
            buttons = {
                GlassButton(
                    text = stringResource(R.string.chat_report_send),
                    onClick = {
                        reason?.let { chosen ->
                            val opened = ReportMail.submit(chosen, text, canBlock && alsoBlock, openMail, onBlock)
                            if (opened) onDismiss() else noMail = true
                        }
                    },
                    enabled = reason != null && !noMail,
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
            Column(modifier = Modifier.selectableGroup()) {
                ReportReason.entries.forEach { option ->
                    RadioChoiceRow(label = stringResource(option.label), selected = option == reason, onClick = { reason = option })
                }
            }
            NoPersonalizedLearning(enabled = true) {
                GlassTextField(
                    value = text,
                    onValueChange = { text = ReportMail.clamp(it) },
                    label = stringResource(R.string.chat_report_hint),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).liftedOverButton(),
                    keyboardOptions = ComposerKeyboard.keyboardOptions(asksIncognito = true),
                    minLines = 4,
                    maxLines = 8,
                )
            }
            if (canBlock) {
                SettingsToggleRow(
                    label = stringResource(R.string.chat_report_also_block, name),
                    checked = alsoBlock,
                    onCheckedChange = { alsoBlock = it },
                    onToggleLabel = stringResource(R.string.chat_report_also_block, name),
                    toggleStateDescription = stringResource(if (alsoBlock) R.string.chat_report_state_on else R.string.chat_report_state_off),
                )
            }
            Text(
                text = stringResource(R.string.chat_report_note),
                fontFamily = Inter,
                fontSize = 12.sp,
                color = NyxTheme.colors.contentSecondary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            )
            if (noMail) {
                Text(
                    text = stringResource(R.string.chat_report_no_mail),
                    fontFamily = Inter,
                    fontSize = 14.sp,
                    color = NyxTheme.colors.content,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                )
                FlatButton(
                    text = stringResource(R.string.chat_report_copy),
                    onClick = { copy(ReportMail.ADDRESS, R.string.chat_report_copied) },
                    size = ButtonSize.Medium,
                    modifier = Modifier.padding(horizontal = 24.dp),
                    fillMaxWidth = true,
                    fitOneLine = true,
                )
            }
        }
    }
}
