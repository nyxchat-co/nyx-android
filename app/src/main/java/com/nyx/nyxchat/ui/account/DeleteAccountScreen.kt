package com.nyx.nyxchat.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.account.AdminGroup
import com.nyx.nyxchat.ui.backup.BackupActionScaffold
import com.nyx.nyxchat.ui.chat.LinkOpener
import com.nyx.nyxchat.ui.components.CenteredProgress
import com.nyx.nyxchat.ui.components.DeleteConfirmationModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationType
import com.nyx.nyxchat.ui.components.ErrorBanner
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.sitePageUrl
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.rememberPlatformContext

private const val DELETE_ACCOUNT_PAGE = "delete-account"

/** Settings, Delete account. */
@Composable
fun DeleteAccountScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: DeleteAccountViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val handsOver by viewModel.handsOver.collectAsStateWithLifecycle()

    PinStepUpHost(viewModel.stepUp, subtitle = stringResource(R.string.delete_account_step_up_subtitle))

    DeleteConfirmationModal(
        isVisible = state.confirming,
        itemType = DeleteConfirmationType.CHAT,
        onDeleteConfirmed = { viewModel.onConfirmed() },
        onDismiss = viewModel::onConfirmDismissed,
        title = stringResource(R.string.delete_account_confirm_title),
        message = stringResource(R.string.delete_account_confirm_message),
        confirmLabel = stringResource(R.string.delete_account_action),
    )

    BackupActionScaffold(
        modifier = modifier,
        title = stringResource(R.string.settings_delete_account),
        onBack = if (state.working) null else navigationHandler::navigateUp,
        showButton = !state.working,
        button = { buttonModifier -> DeleteAccountActions(state, viewModel, buttonModifier) },
    ) {
        if (state.working) {
            CenteredProgress(
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(vertical = Dimensions.spacingXLarge),
                label = stringResource(R.string.delete_account_progress),
            )
            Text(
                text = stringResource(R.string.delete_account_progress),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        } else {
            DeleteAccountBody(state, handsOver, groups, viewModel)
        }
    }
}

@Composable
private fun ColumnScope.DeleteAccountBody(state: DeleteAccountUiState, handsOver: Boolean, groups: List<AdminGroup>, viewModel: DeleteAccountViewModel) {
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    val siteLanguage = stringResource(R.string.site_language)
    Text(
        text = stringResource(R.string.delete_account_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
    )
    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
        listOf(
            if (handsOver) R.string.delete_account_limit_contacts_handover else R.string.delete_account_limit_contacts,
            R.string.delete_account_limit_subscription,
            R.string.delete_account_limit_backups,
            R.string.delete_account_limit_mailboxes,
        ).forEach { line ->
            Text(
                text = stringResource(line),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
            )
        }
    }
    AdminGroups(groups)
    Text(
        text = stringResource(R.string.delete_account_how_it_works),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        textDecoration = TextDecoration.Underline,
        modifier = Modifier
            .defaultMinSize(minHeight = Dimensions.minTouchTarget)
            .clickable(role = Role.Button) {
                val url = sitePageUrl(siteLanguage, DELETE_ACCOUNT_PAGE)
                if (!LinkOpener.open(context, url)) notifier.show(R.string.chat_link_no_app, NoticeTone.Error)
            },
    )

    if (state.wipeFailed) {
        ErrorBanner(message = stringResource(R.string.delete_account_wipe_failed))
    } else if (state.failed) {
        val message = if (state.groupsLeft) R.string.delete_account_failed_groups_left else R.string.delete_account_failed
        ErrorBanner(message = stringResource(message))
    }
}

/** The groups the account is admin of, each with who gets it. */
@Composable
private fun AdminGroups(groups: List<AdminGroup>) {
    if (groups.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
        Text(
            text = stringResource(R.string.delete_account_groups),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        groups.forEach { group ->
            Column {
                Text(
                    text = group.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = group.successorName?.let { stringResource(R.string.delete_account_group_next, it) } ?: stringResource(R.string.delete_account_group_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                )
            }
        }
    }
}

@Composable
private fun DeleteAccountActions(state: DeleteAccountUiState, viewModel: DeleteAccountViewModel, modifier: Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap)) {
        if (state.wipeFailed) {
            EraseOnlyButton(viewModel)
        } else if (state.failed) {
            GlassButton(
                text = stringResource(R.string.delete_account_retry),
                onClick = viewModel::onRetry,
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
            EraseOnlyButton(viewModel)
        } else {
            GlassButton(
                text = stringResource(R.string.delete_account_action),
                onClick = viewModel::onDeleteClicked,
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }
}

@Composable
private fun EraseOnlyButton(viewModel: DeleteAccountViewModel) {
    FlatButton(
        text = stringResource(R.string.delete_account_erase_only),
        onClick = viewModel::onEraseOnly,
        fillMaxWidth = true,
        size = ButtonSize.Medium,
        fitOneLine = true,
    )
}
