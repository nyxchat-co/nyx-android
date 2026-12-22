package com.nyx.nyxchat.ui.storage

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.storage.MediaAge
import com.nyx.nyxchat.ui.backup.BackupScaffold
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSection
import com.nyx.nyxchat.ui.settings.components.SettingsSectionDivider

/** Settings → Storage → one chat: its usage and the two actions that act on it alone. */
@Composable
fun StorageChatScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: StorageChatViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var choosingAge by remember { mutableStateOf(false) }

    LaunchedEffect(state.isGone) {
        if (state.isGone) navigationHandler.navigateUp()
    }

    val usage = state.usage
    BackupScaffold(
        modifier = modifier,
        title = usage?.shownName() ?: stringResource(R.string.storage_title),
        subtitle = stringResource(R.string.storage_chat_subtitle),
        onBack = navigationHandler::navigateUp,
    ) {
        StorageNoticeEffect(state.notice, onShown = viewModel::onNoticeShown)
        if (usage != null) {
            SettingsSection(title = stringResource(R.string.storage_usage_title)) {
                UsageLine(
                    label = stringResource(R.string.storage_messages),
                    size = pluralStringResource(R.plurals.storage_message_count, usage.messageCount, usage.messageCount),
                )
                UsageLine(label = stringResource(R.string.storage_media), size = formatBytes(usage.mediaBytes))
            }
            SettingsSection(title = stringResource(R.string.storage_actions_title)) {
                SettingsRow(
                    label = stringResource(R.string.storage_delete_media),
                    supportingText = stringResource(R.string.storage_delete_media_chat_description),
                    onClick = { choosingAge = true },
                    onClickLabel = stringResource(R.string.storage_delete_media),
                    enabled = !state.isWorking,
                )
                SettingsSectionDivider()
                SettingsRow(
                    label = stringResource(R.string.storage_clear_chat),
                    supportingText = stringResource(R.string.storage_clear_chat_description),
                    onClick = viewModel::onClearChatClicked,
                    onClickLabel = stringResource(R.string.storage_clear_chat),
                    enabled = !state.isWorking,
                )
            }
            Text(
                text = stringResource(R.string.storage_confirm_only_here),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
            )
        }
    }

    if (choosingAge) {
        ChoiceSheet(
            title = stringResource(R.string.storage_delete_media),
            choices = MediaAge.entries.map { Choice(it, stringResource(it.labelRes())) },
            selected = null,
            onSelect = {
                choosingAge = false
                viewModel.onDeleteMediaAgeChosen(it)
            },
            onDismiss = { choosingAge = false },
        )
    }
    when (val confirmation = state.confirmation) {
        is StorageChatConfirmation.DeleteMedia -> StorageConfirmSheet(
            title = stringResource(R.string.storage_confirm_media_title),
            message = mediaConfirmMessage(confirmation.age),
            confirmLabel = stringResource(R.string.storage_confirm_delete),
            onConfirm = viewModel::onConfirmed,
            onDismiss = viewModel::onConfirmationDismissed,
        )
        StorageChatConfirmation.ClearChat -> StorageConfirmSheet(
            title = stringResource(R.string.storage_confirm_clear_title),
            message = stringResource(R.string.storage_confirm_clear_body, usage?.shownName().orEmpty()),
            confirmLabel = stringResource(R.string.storage_confirm_clear_action),
            onConfirm = viewModel::onConfirmed,
            onDismiss = viewModel::onConfirmationDismissed,
        )
        null -> Unit
    }
}
