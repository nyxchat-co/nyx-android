package com.nyx.nyxchat.ui.presence

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.security.PresenceInterval
import com.nyx.nyxchat.ui.backup.BackupScaffold
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.areNotificationsEnabled
import com.nyx.nyxchat.ui.platform.formatShortDateTime
import com.nyx.nyxchat.ui.platform.isBackgroundRestricted
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.components.SettingsCard
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.components.SettingsSectionTitle
import com.nyx.nyxchat.ui.settings.components.SettingsToggleRow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.rememberPlatformContext

/** Settings, Security, Presence check. */
@Composable
fun PresenceCheckScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: PresenceCheckViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = rememberPlatformContext()
    var backgroundRestricted by remember { mutableStateOf(false) }
    var notificationsOff by remember { mutableStateOf(false) }

    // Both can change in the system settings while this screen waits behind them
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        backgroundRestricted = isBackgroundRestricted(context)
        notificationsOff = !areNotificationsEnabled(context)
        onPauseOrDispose { }
    }

    PinStepUpHost(viewModel.stepUp, subtitle = stringResource(R.string.presence_step_up_subtitle))

    if (state.showEnableDialog) {
        PresenceIntervalSheet(
            selected = state.interval,
            onSelect = viewModel::onIntervalPicked,
            onConfirm = viewModel::onEnableConfirmed,
            onDismiss = viewModel::onEnableDismissed,
        )
    }

    BackupScaffold(
        modifier = modifier,
        title = stringResource(R.string.settings_security_presence),
        onBack = navigationHandler::navigateUp,
    ) {
        Text(
            text = stringResource(R.string.presence_explainer),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
        )

        SettingsCard {
            SettingsToggleRow(
                label = stringResource(R.string.presence_toggle),
                supportingText = state.deadlineWallMs?.let {
                    stringResource(R.string.settings_security_presence_on, stringResource(state.interval.labelRes())) +
                        "\n" + stringResource(R.string.presence_deadline, formatDeadline(it))
                },
                checked = state.enabled,
                onCheckedChange = viewModel::onToggle,
                onToggleLabel = stringResource(R.string.presence_toggle),
                toggleStateDescription = stringResource(if (state.enabled) R.string.backup_state_on else R.string.backup_state_off),
            )
        }

        Text(
            text = stringResource(R.string.presence_unlock_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
        )

        if (state.enabled && backgroundRestricted) Warning(stringResource(R.string.presence_warning_background))
        if (state.enabled && notificationsOff) Warning(stringResource(R.string.presence_warning_notifications))

        Column {
            SettingsSectionTitle(stringResource(R.string.presence_limits_title))
            Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
                listOf(
                    R.string.presence_limit_running,
                    R.string.presence_limit_clock,
                    R.string.presence_limit_pin,
                    R.string.presence_limit_backups,
                ).forEach { line ->
                    Text(
                        text = stringResource(line),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                    )
                }
            }
        }
    }
}

/** The deadline in the phone's own date and time format. */
@Composable
private fun formatDeadline(wallMs: Long): String = formatShortDateTime(rememberPlatformContext(), wallMs)

@Composable
private fun Warning(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PresenceIntervalSheet(
    selected: PresenceInterval,
    onSelect: (PresenceInterval) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    BottomSheetModal(
        title = stringResource(R.string.presence_enable_title),
        onDismiss = onDismiss,
        scrollable = false,
    ) {
        FloatingSheetActions(
            modifier = Modifier.weight(1f, fill = false),
            buttons = {
                GlassButton(
                    text = stringResource(R.string.presence_enable_confirm),
                    onClick = onConfirm,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.invite_modal_cancel),
                    onClick = onDismiss,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.spacingSmall),
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
            ) {
                Text(
                    text = stringResource(R.string.presence_enable_body, stringResource(selected.labelRes())),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                )
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
                ) {
                    PresenceInterval.entries.forEach { interval ->
                        IntervalRow(
                            label = stringResource(interval.labelRes()),
                            selected = interval == selected,
                            onSelect = { onSelect(interval) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IntervalRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    val selectedLabel = stringResource(R.string.settings_lock_timeout_selected)
    val notSelectedLabel = stringResource(R.string.settings_lock_timeout_not_selected)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .semantics { stateDescription = if (selected) selectedLabel else notSelectedLabel }
            .background(
                color = if (selected) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SURFACE_ALPHA)
                } else {
                    Color.Transparent
                },
                shape = RoundedCornerShape(Dimensions.cornerRadiusLarge),
            )
            .defaultMinSize(minHeight = Dimensions.minTouchTarget)
            .padding(horizontal = Dimensions.settingsRowHorizontalPadding),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) SettingsDefaults.LABEL_ALPHA else SettingsDefaults.SECONDARY_ALPHA),
        )
        SelectionMark(selected = selected)
    }
}
