package com.nyx.nyxchat.ui.backup

import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.backup.BackupOutput
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.ShownWhenResumedEffect
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.security.ProtectedSurface
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.components.SettingsToggleRow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions

/** Settings, Backup and transfer, Create backup file. */
@Composable
fun CreateBackupScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: CreateBackupViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val notifier = LocalInAppNotifier.current
    ProtectedSurface()
    // The application context: nothing here keeps an Activity alive.
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) {
            viewModel.onFileChoiceCancelled()
        } else {
            viewModel.onFileChosen(
                object : BackupOutput {
                    override fun open() = resolver.openOutputStream(uri)

                    // A cancelled or failed backup leaves no partial document in the user's folder.
                    override fun discard() {
                        DocumentsContract.deleteDocument(resolver, uri)
                    }
                },
            )
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is CreateBackupEvent.ChooseFile -> picker.launch(event.fileName)
            }
        }
    }

    val phase = uiState.phase
    // A sleeping screen would lock the app and drop the phrase, so it stays on from the phrase to the end of the write;
    // the view model wipes an untouched phrase after a few minutes, which ends the flag with it.
    KeepScreenOn(enabled = phase is CreateBackupPhase.Working || phase is CreateBackupPhase.Phrase || phase is CreateBackupPhase.Confirm)
    // A running backup is left with its own Cancel, not by a stray Back.
    ShownWhenResumedEffect(shown = phase is CreateBackupPhase.Done || phase is CreateBackupPhase.Failed, onShown = viewModel::onOutcomeShown)
    BackHandler(enabled = phase is CreateBackupPhase.Working) { }
    BackHandler(enabled = phase is CreateBackupPhase.Confirm, onBack = viewModel::onBackToPhrase)

    PinStepUpHost(viewModel.stepUp)

    val confirmPositions = (phase as? CreateBackupPhase.Confirm)?.positions
    // Never saved: the words must not outlive the screen in any bundle.
    val fields = remember(confirmPositions) { confirmPositions.orEmpty().map { TextFieldState() } }

    BackupActionScaffold(
        modifier = modifier,
        title = stringResource(R.string.backup_create_title),
        subtitle = stringResource(R.string.backup_create_subtitle),
        onBack = when (phase) {
            is CreateBackupPhase.Working -> null
            is CreateBackupPhase.Confirm -> viewModel::onBackToPhrase
            else -> navigationHandler::navigateUp
        },
        showButton = phase !is CreateBackupPhase.Working,
        button = { buttonModifier ->
            when (phase) {
                is CreateBackupPhase.Form -> BackupBottomActions(
                    primaryText = stringResource(R.string.backup_create_start),
                    onPrimary = viewModel::onStartClicked,
                    modifier = buttonModifier,
                )

                is CreateBackupPhase.Phrase -> BackupBottomActions(
                    primaryText = stringResource(R.string.backup_phrase_saved_action),
                    onPrimary = viewModel::onPhraseSaved,
                    modifier = buttonModifier,
                    secondaryText = stringResource(R.string.backup_phrase_copy),
                    onSecondary = {
                        PhraseClipboard.copy(context, phase.phrase.words)
                        notifier.success(R.string.backup_phrase_copied)
                    },
                )

                is CreateBackupPhase.Confirm -> BackupBottomActions(
                    primaryText = stringResource(R.string.backup_create_action),
                    onPrimary = { viewModel.onConfirmClicked(fields.map { it.toCharArray() }) },
                    modifier = buttonModifier,
                    secondaryText = stringResource(R.string.backup_confirm_back),
                    onSecondary = viewModel::onBackToPhrase,
                )

                is CreateBackupPhase.Done -> BackupBottomActions(
                    primaryText = stringResource(R.string.backup_action_done),
                    onPrimary = navigationHandler::navigateUp,
                    modifier = buttonModifier,
                )

                is CreateBackupPhase.Failed -> BackupBottomActions(
                    primaryText = stringResource(R.string.backup_action_try_again),
                    onPrimary = viewModel::onTryAgain,
                    modifier = buttonModifier,
                )

                is CreateBackupPhase.Working -> Unit
            }
        },
    ) { area ->
        when (phase) {
            is CreateBackupPhase.Form -> {
                SettingsToggleRow(
                    label = stringResource(R.string.backup_create_include_media),
                    supportingText = stringResource(R.string.backup_create_include_media_description),
                    checked = uiState.includeMedia,
                    onCheckedChange = viewModel::onIncludeMediaChanged,
                    onToggleLabel = stringResource(R.string.backup_create_include_media),
                    toggleStateDescription = stringResource(if (uiState.includeMedia) R.string.backup_state_on else R.string.backup_state_off),
                )
            }

            is CreateBackupPhase.Phrase -> {
                Text(
                    text = stringResource(R.string.backup_phrase_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                PhraseGrid(words = phase.phrase.words)
                Text(
                    text = stringResource(R.string.backup_create_no_recovery),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                )
            }

            is CreateBackupPhase.Confirm -> {
                Text(
                    text = stringResource(R.string.backup_confirm_instructions),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                )
                phase.positions.forEachIndexed { n, position ->
                    PhraseTextField(
                        state = fields[n],
                        label = stringResource(R.string.backup_confirm_word_label, position),
                        modifier = with(area) { Modifier.liftedOverButton() },
                        isError = phase.wrong,
                        imeAction = if (n == fields.lastIndex) ImeAction.Done else ImeAction.Next,
                    )
                }
                if (phase.wrong) ErrorLine(stringResource(R.string.backup_confirm_error))
            }

            is CreateBackupPhase.Working -> {
                ProgressPanel(message = stringResource(R.string.backup_create_progress), bytes = phase.bytes)
                FlatButton(
                    text = stringResource(R.string.backup_action_cancel),
                    onClick = viewModel::onCancelClicked,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                )
            }

            is CreateBackupPhase.Done -> {
                Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
                    Text(
                        text = stringResource(R.string.backup_create_done_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (phase.summary.incomplete) ErrorLine(stringResource(R.string.backup_create_done_incomplete))
                    Text(
                        text = stringResource(R.string.backup_create_done_message),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                    )
                }
            }

            is CreateBackupPhase.Failed -> ErrorLine(stringResource(R.string.backup_create_error_io))
        }
    }
}
