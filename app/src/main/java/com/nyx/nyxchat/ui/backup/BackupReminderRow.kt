package com.nyx.nyxchat.ui.backup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.backup.BackupReminderInterval
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.storage.Choice
import com.nyx.nyxchat.ui.storage.ChoiceSheet

/** "Remind me to back up: Off, Weekly or Monthly", a row of Settings → Backup. */
@Composable
fun BackupReminderRow(
    modifier: Modifier = Modifier,
    viewModel: BackupReminderViewModel = hiltViewModel(),
) {
    val interval by viewModel.interval.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf(false) }
    val label = stringResource(R.string.backup_reminder_label)

    SettingsRow(
        label = label,
        supportingText = stringResource(R.string.backup_reminder_description),
        value = stringResource(interval.labelRes()),
        onClick = { choosing = true },
        onClickLabel = label,
        modifier = modifier,
    )
    if (choosing) {
        ChoiceSheet(
            title = label,
            choices = BackupReminderInterval.entries.map { Choice(it, stringResource(it.labelRes())) },
            selected = interval,
            onSelect = {
                choosing = false
                viewModel.onIntervalChosen(it)
            },
            onDismiss = { choosing = false },
        )
    }
}

private fun BackupReminderInterval.labelRes(): Int = when (this) {
    BackupReminderInterval.OFF -> R.string.backup_reminder_off
    BackupReminderInterval.WEEKLY -> R.string.backup_reminder_weekly
    BackupReminderInterval.MONTHLY -> R.string.backup_reminder_monthly
}
