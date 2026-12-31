package com.nyx.nyxchat.ui.qrscan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.utils.DisplayNameSanitizer

private const val MAX_NOTE = 140

/** Far more than the 18 characters or the longest run of eight words a code takes; what is parsed on the main thread at each keystroke stays small. */
private const val MAX_CODE_CHARS = 256

/**
 * The code-entry sheet of the app's one connect flow ([rememberScanFlowViewModel]), shown while [visible]: the scan
 * tab and the codes tab open the same one. A sent request is announced once and closes the sheet through [onClose].
 */
@Composable
internal fun CodeEntryHost(visible: Boolean, onClose: () -> Unit, viewModel: QrScanViewModel = rememberScanFlowViewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val notifier = LocalInAppNotifier.current
    LaunchedEffect(uiState.codeEntry.sent) {
        if (uiState.codeEntry.sent) {
            notifier.success(R.string.word_code_sent)
            onClose()
            viewModel.onCodeEntryDismissed()
        }
    }
    if (visible) {
        CodeEntrySheet(
            state = uiState.codeEntry,
            preview = viewModel::previewCode,
            onSubmit = viewModel::onCodeSubmitted,
            onDismiss = {
                onClose()
                viewModel.onCodeEntryDismissed()
            },
        )
    }
}

/**
 * Where a one-time word code is typed or pasted (`docs/protocols/word-codes.md`): the code and an optional note.
 * Nothing leaves the device before "Send"; until then the text is only read locally, so a wrong word or a failed check shows at once and costs no network.
 */
@Composable
internal fun CodeEntrySheet(
    state: CodeEntryState,
    preview: (String) -> CodeEntryProblem?,
    onSubmit: (code: String, note: String) -> Unit,
    onDismiss: () -> Unit,
) {
    // Held in memory only, never in saved state: a code is a bearer token
    var code by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    // The refusal of the last send belongs to the text that was sent
    var sentWith by remember { mutableStateOf<String?>(null) }
    val typed = remember(code) { preview(code) }
    val problem = (if (sentWith == code) state.problem else null) ?: typed
    val canSend = !state.isSending && code.isNotBlank() && problem == null

    BottomSheetModal(
        title = stringResource(R.string.word_code_enter),
        onDismiss = { if (!state.isSending || state.isConnecting) onDismiss() },
        scrollable = false,
    ) {
        FloatingSheetActions(
            modifier = Modifier.weight(1f, fill = false),
            buttons = {
                GlassButton(
                    text = stringResource(if (state.isConnecting) R.string.connection_strip_connecting else R.string.word_code_send),
                    onClick = {
                        sentWith = code
                        onSubmit(code, note)
                    },
                    enabled = canSend,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.invite_modal_cancel),
                    onClick = onDismiss,
                    enabled = !state.isSending || state.isConnecting,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            },
        ) {
            NoPersonalizedLearning {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlassTextField(
                        value = code,
                        onValueChange = { code = DisplayNameSanitizer.cut(it, MAX_CODE_CHARS) },
                        label = stringResource(R.string.word_code_field_code),
                        modifier = Modifier.liftedOverButton(),
                        enabled = !state.isSending,
                        isError = problem != null,
                        supportingText = problem?.let { problemText(it) },
                        keyboardOptions = ComposerKeyboard.codeKeyboardOptions(),
                        minLines = 2,
                        maxLines = 4,
                    )
                    GlassTextField(
                        value = note,
                        onValueChange = { note = DisplayNameSanitizer.cut(it, MAX_NOTE) },
                        label = stringResource(R.string.word_code_field_note),
                        modifier = Modifier.liftedOverButton(),
                        enabled = !state.isSending,
                        supportingText = stringResource(R.string.word_code_note_hint),
                        keyboardOptions = ComposerKeyboard.keyboardOptions(asksIncognito = true),
                        minLines = 1,
                        maxLines = 3,
                    )
                }
            }
        }
    }
}

@Composable
private fun problemText(problem: CodeEntryProblem): String = when (problem) {
    is CodeEntryProblem.UnknownWord -> stringResource(R.string.word_code_error_word, problem.position)
    CodeEntryProblem.Checksum -> stringResource(R.string.word_code_error_checksum)
    CodeEntryProblem.Length -> stringResource(R.string.word_code_error_length)
    CodeEntryProblem.Invalid -> stringResource(R.string.word_code_error_invalid)
    is CodeEntryProblem.RateLimited -> stringResource(R.string.word_code_error_rate)
    CodeEntryProblem.NoInternet -> stringResource(R.string.error_no_internet)
    CodeEntryProblem.NoConnection -> stringResource(R.string.error_needs_connection)
    CodeEntryProblem.Failed -> stringResource(R.string.qr_scan_error_invite_send_failed)
    CodeEntryProblem.MainDeviceAway -> stringResource(R.string.word_code_error_main_device)
    CodeEntryProblem.MainDeviceOnly -> stringResource(R.string.maximum_from_main_device)
}
