package com.nyx.nyxchat.ui.storage

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.ChatStorageUsage
import com.nyx.nyxchat.domain.storage.MediaAge
import com.nyx.nyxchat.domain.storage.StorageTotals
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.backup.BackupScaffold
import com.nyx.nyxchat.ui.components.DeleteConfirmationModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationType
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSection
import com.nyx.nyxchat.ui.settings.components.SettingsSectionDivider
import com.nyx.nyxchat.ui.theme.Dimensions

/** Settings → Storage: what Nyx uses on this phone, per chat, and how to free it. */
@Composable
fun StorageScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: StorageViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var choosingAge by remember { mutableStateOf(false) }
    var choosingAutoDelete by remember { mutableStateOf(false) }

    // Coming back from a chat's detail: its numbers changed
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    BackupScaffold(
        modifier = modifier,
        title = stringResource(R.string.storage_title),
        subtitle = stringResource(R.string.storage_subtitle),
        onBack = navigationHandler::navigateUp,
    ) {
        StorageNoticeEffect(state.notice, onShown = viewModel::onNoticeShown)

        val usage = state.usage
        if (usage == null) {
            if (state.isLoading) {
                val loading = stringResource(R.string.storage_loading)
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .semantics { contentDescription = loading },
                )
            }
        } else {
            TotalsSection(usage.totals)

            SettingsSection(title = stringResource(R.string.storage_actions_title)) {
                SettingsRow(
                    label = stringResource(R.string.storage_delete_media),
                    supportingText = stringResource(R.string.storage_delete_media_description),
                    onClick = { choosingAge = true },
                    onClickLabel = stringResource(R.string.storage_delete_media),
                    enabled = !state.isWorking,
                )
                SettingsSectionDivider()
                SettingsRow(
                    label = stringResource(R.string.storage_auto_delete_title),
                    supportingText = stringResource(R.string.storage_auto_delete_description),
                    value = stringResource(state.autoDelete.labelRes()),
                    onClick = { choosingAutoDelete = true },
                    onClickLabel = stringResource(R.string.storage_auto_delete_title),
                )
            }
            Text(
                text = stringResource(R.string.storage_auto_delete_footnote),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
            )

            ChatsSection(
                chats = usage.chats,
                onChatClick = { navigationHandler.navigate(Destinations.storageChatRoute(it.conversationId)) { launchSingleTop = true } },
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
    if (choosingAutoDelete) {
        ChoiceSheet(
            title = stringResource(R.string.storage_auto_delete_sheet_title),
            choices = AutoDeletePeriod.entries.map { Choice(it, stringResource(it.labelRes())) },
            selected = state.autoDelete,
            onSelect = {
                choosingAutoDelete = false
                viewModel.onAutoDeleteChosen(it)
            },
            onDismiss = { choosingAutoDelete = false },
        )
    }
    state.pendingAutoDelete?.let { period ->
        DeleteConfirmationModal(
            isVisible = true,
            itemType = DeleteConfirmationType.CHAT,
            title = stringResource(R.string.storage_auto_delete_confirm_title, stringResource(period.labelRes())),
            message = stringResource(R.string.storage_auto_delete_confirm_body, stringResource(period.labelRes())),
            confirmLabel = stringResource(R.string.storage_auto_delete_confirm_action),
            onDeleteConfirmed = { viewModel.onAutoDeleteConfirmed() },
            onDismiss = viewModel::onAutoDeleteDismissed,
        )
    }
    state.pendingMediaAge?.let { age ->
        StorageConfirmSheet(
            title = stringResource(R.string.storage_confirm_media_title),
            message = mediaConfirmMessage(age),
            confirmLabel = stringResource(R.string.storage_confirm_delete),
            onConfirm = viewModel::onDeleteMediaConfirmed,
            onDismiss = viewModel::onDeleteMediaDismissed,
        )
    }
}

@Composable
private fun TotalsSection(totals: StorageTotals) {
    val total = formatBytes(totals.totalBytes)
    SettingsSection(title = stringResource(R.string.storage_usage_title)) {
        Text(
            text = stringResource(R.string.storage_total, total),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Start,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.settingsRowHorizontalPadding, vertical = Dimensions.settingsRowVerticalPadding),
        )
        UsageLine(stringResource(R.string.storage_messages), formatBytes(totals.messagesBytes))
        UsageLine(stringResource(R.string.storage_media), formatBytes(totals.mediaBytes))
        UsageLine(stringResource(R.string.storage_cache), formatBytes(totals.cacheBytes))
    }
}

@Composable
private fun ChatsSection(chats: List<ChatStorageUsage>, onChatClick: (ChatStorageUsage) -> Unit) {
    SettingsSection(title = stringResource(R.string.storage_chats_title)) {
        if (chats.isEmpty()) {
            Text(
                text = stringResource(R.string.storage_chats_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                modifier = Modifier.padding(Dimensions.settingsRowHorizontalPadding),
            )
        }
        chats.forEachIndexed { index, chat ->
            if (index > 0) SettingsSectionDivider()
            val name = chat.shownName()
            SettingsRow(
                label = name,
                supportingText = pluralStringResource(R.plurals.storage_message_count, chat.messageCount, chat.messageCount),
                value = formatBytes(chat.mediaBytes),
                onClick = { onChatClick(chat) },
                onClickLabel = stringResource(R.string.storage_chat_open, name),
            )
        }
    }
}

/** The chat's name as the Storage screens show it: the note to self has none of its own, so it is named in the user's language. */
@Composable
internal fun ChatStorageUsage.shownName(): String = if (type == ConversationType.NOTE_TO_SELF) stringResource(R.string.note_to_self_title) else name
