package com.nyx.nyxchat.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.diag.model.DiagPreview
import com.nyx.nyxchat.domain.diag.model.DiagUpload
import com.nyx.nyxchat.domain.diag.usecase.ClearDiagLogUseCase
import com.nyx.nyxchat.domain.diag.usecase.ObserveDiagUploadUseCase
import com.nyx.nyxchat.domain.diag.usecase.PreviewDiagReportUseCase
import com.nyx.nyxchat.domain.diag.usecase.SendDiagReportUseCase
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSectionDivider
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    observeUpload: ObserveDiagUploadUseCase,
    private val previewReport: PreviewDiagReportUseCase,
    private val sendReport: SendDiagReportUseCase,
    private val clearLog: ClearDiagLogUseCase,
) : ViewModel() {
    val upload: StateFlow<DiagUpload> = observeUpload()

    suspend fun preview(): DiagPreview = previewReport()

    fun send() {
        viewModelScope.launch { sendReport() }
    }

    fun clear() {
        viewModelScope.launch { clearLog() }
    }
}

/**
 * The two rows of Settings, About (`diagnostics-2026-12-12.md`, section 4): the report the person may send and the log
 * they may clear. Nothing goes out unless the button of the sheet is pressed.
 */
@Composable
internal fun DiagnosticsRows(viewModel: DiagnosticsViewModel = hiltViewModel()) {
    val notifier = LocalInAppNotifier.current
    val upload by viewModel.upload.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf(false) }

    SettingsSectionDivider()
    SettingsRow(
        label = stringResource(R.string.diag_send_label),
        supportingText = stringResource(R.string.diag_send_description),
        value = (upload as? DiagUpload.Sent)?.code,
        onClick = { sheet = true },
        onClickLabel = stringResource(R.string.diag_send_label),
    )
    SettingsSectionDivider()
    SettingsRow(
        label = stringResource(R.string.diag_clear_label),
        onClick = {
            viewModel.clear()
            notifier.show(R.string.diag_cleared, NoticeTone.Info)
        },
        onClickLabel = stringResource(R.string.diag_clear_label),
        showChevron = false,
    )
    if (sheet) DiagnosticsSheet(viewModel = viewModel, onDismiss = { sheet = false })
}

@Composable
private fun DiagnosticsSheet(viewModel: DiagnosticsViewModel, onDismiss: () -> Unit) {
    val upload by viewModel.upload.collectAsStateWithLifecycle()
    var preview by remember { mutableStateOf<DiagPreview?>(null) }
    LaunchedEffect(upload is DiagUpload.Idle) {
        if (upload is DiagUpload.Idle) preview = viewModel.preview()
    }
    BottomSheetModal(title = stringResource(R.string.diag_sheet_title), onDismiss = onDismiss) {
        DiagnosticsSheetContent(upload = upload, preview = preview, onSend = viewModel::send)
    }
}

@Composable
internal fun DiagnosticsSheetContent(upload: DiagUpload, preview: DiagPreview?, onSend: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge),
    ) {
        when (upload) {
            DiagUpload.Idle -> if (preview != null) Report(preview, onSend)
            is DiagUpload.Queued -> Receipt(upload.code, stringResource(if (upload.waitingForTor) R.string.diag_status_waiting else R.string.diag_status_sending))
            is DiagUpload.Sent -> Receipt(upload.code, stringResource(R.string.diag_status_sent))
        }
    }
}

@Composable
private fun Report(preview: DiagPreview, onSend: () -> Unit) {
    var rawShown by remember { mutableStateOf(false) }
    val count = preview.lines.size
    Text(
        text = if (count == 0) {
            stringResource(R.string.diag_sheet_empty)
        } else {
            val errors = pluralStringResource(R.plurals.diag_sheet_errors, count, count)
            val days = pluralStringResource(R.plurals.diag_sheet_days, preview.days, preview.days)
            stringResource(R.string.diag_sheet_summary, errors, days)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onBackground,
    )
    GlassButton(
        text = stringResource(R.string.diag_send_button),
        onClick = onSend,
        size = ButtonSize.Medium,
        fillMaxWidth = true,
        enabled = count > 0,
        icon = null,
    )
    if (count > 0) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = Dimensions.minTouchTarget)
                .clickable(role = Role.Button) { rawShown = !rawShown },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(if (rawShown) R.string.diag_hide_raw else R.string.diag_show_raw),
                style = MaterialTheme.typography.bodySmall,
                color = NyxTheme.colors.contentSecondary,
                textDecoration = TextDecoration.Underline,
            )
        }
        if (rawShown) {
            SelectionContainer {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = PREVIEW_MAX_HEIGHT).verticalScroll(rememberScrollState())) {
                    Text(
                        text = (listOf(preview.header) + preview.lines).joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        }
    }
}

@Composable
private fun Receipt(code: String, status: String) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium)) {
        Text(text = status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
        SelectionContainer {
            Text(text = code, style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onBackground)
        }
        Text(text = stringResource(R.string.diag_code_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
    }
}

private val PREVIEW_MAX_HEIGHT = 240.dp
