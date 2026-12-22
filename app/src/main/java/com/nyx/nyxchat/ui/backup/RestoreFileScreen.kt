package com.nyx.nyxchat.ui.backup

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupInput
import com.nyx.nyxchat.domain.backup.PhraseProblem
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.NoScreenLockCard
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.ProtectedSurface
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.Dimensions

/** Onboarding, after the PIN: pick a backup file, enter its recovery phrase, restore. */
@Composable
fun RestoreFileScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: RestoreFileViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Never saved: the words must not outlive the screen in any bundle.
    val phrase = remember { TextFieldState() }
    ProtectedSurface()
    val resolver = LocalContext.current.applicationContext.contentResolver

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        viewModel.onFileChosen(uri?.let { chosen -> BackupInput { resolver.openInputStream(chosen) } })
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                RestoreFileEvent.OpenPicker -> picker.launch(arrayOf("*/*"))
                is RestoreFileEvent.GoOn -> navigationHandler.navigateAndClearStack(event.route)
                RestoreFileEvent.GoWelcome -> navigationHandler.navigateAndClearStack(Destinations.WELCOME)
            }
        }
    }

    val phase = uiState.phase
    val restoring = phase is RestoreFilePhase.Restoring
    KeepScreenOn(enabled = restoring)
    BackHandler(enabled = !restoring, onBack = viewModel::onCancelClicked)
    BackHandler(enabled = restoring) { }

    BackupActionScaffold(
        modifier = modifier,
        title = stringResource(R.string.backup_restore_title),
        subtitle = stringResource(R.string.backup_restore_subtitle),
        onBack = if (restoring) null else viewModel::onCancelClicked,
        showButton = !restoring,
        button = { buttonModifier ->
            if (phase is RestoreFilePhase.Passphrase) {
                BackupBottomActions(
                    primaryText = stringResource(R.string.backup_restore_action),
                    onPrimary = {
                        // A typo stays in the field to be fixed; only a started restore clears it.
                        if (viewModel.onRestoreClicked(phrase.toCharArray())) phrase.clearText()
                    },
                    modifier = buttonModifier,
                    secondaryText = stringResource(R.string.backup_restore_choose_other_file),
                    onSecondary = viewModel::onChooseFileClicked,
                )
            } else {
                BackupBottomActions(
                    primaryText = stringResource(R.string.backup_restore_choose_file),
                    onPrimary = viewModel::onChooseFileClicked,
                    modifier = buttonModifier,
                )
            }
        },
    ) {
        // A warning, not a gate: the restore goes on
        if (uiState.showNoScreenLockWarning) {
            NoScreenLockCard()
        }
        when (phase) {
            is RestoreFilePhase.PickFile -> Text(
                text = stringResource(R.string.backup_restore_relink_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            )

            is RestoreFilePhase.Passphrase -> {
                Text(
                    text = stringResource(R.string.backup_restore_file_chosen),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                )
                val problem = uiState.problem
                PhraseTextField(
                    state = phrase,
                    label = stringResource(R.string.backup_restore_phrase_label),
                    isError = uiState.wrongPassphrase || problem != null,
                    multiLine = true,
                    imeAction = ImeAction.Default,
                )
                SuggestionRow(phrase, viewModel::suggestions)
                if (uiState.wrongPassphrase) ErrorLine(stringResource(BackupFailure.WrongPassphrase.messageRes()))
                if (problem != null) ErrorLine(stringResource(problem.messageRes(), *problem.messageArgs()))
            }

            is RestoreFilePhase.Restoring -> {
                ProgressPanel(message = stringResource(R.string.backup_restore_progress), bytes = phase.bytes)
            }
        }
    }
}

@StringRes
private fun PhraseProblem.messageRes(): Int = when (this) {
    PhraseProblem.WordCount -> R.string.backup_restore_error_word_count
    is PhraseProblem.UnknownWord -> R.string.backup_restore_error_unknown_word
    PhraseProblem.Checksum -> R.string.backup_restore_error_checksum
}

private fun PhraseProblem.messageArgs(): Array<Any> = if (this is PhraseProblem.UnknownWord) arrayOf(position) else emptyArray()

/** Completions of the word being typed at the end of [state]; a tap puts the word in its place. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestionRow(state: TextFieldState, suggestions: (CharSequence) -> List<String>) {
    val text = state.text
    val tokenStart = (text.length downTo 1).firstOrNull { text[it - 1].isWhitespace() } ?: 0
    val token = text.subSequence(tokenStart, text.length)
    val words = if (token.length >= MIN_PREFIX) suggestions(token) else emptyList()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
        words.forEach { word ->
            SuggestionChip(
                onClick = {
                    state.edit {
                        replace(tokenStart, length, "$word ")
                        placeCursorAtEnd()
                    }
                },
                label = { Text(word) },
            )
        }
    }
}

private const val MIN_PREFIX = 2
