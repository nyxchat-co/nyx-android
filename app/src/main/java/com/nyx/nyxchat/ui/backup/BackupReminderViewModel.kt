package com.nyx.nyxchat.ui.backup

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.domain.backup.BackupReminderInterval
import com.nyx.nyxchat.domain.backup.GetBackupReminderIntervalUseCase
import com.nyx.nyxchat.domain.backup.SetBackupReminderIntervalUseCase
import com.nyx.nyxchat.domain.backup.StartBackupReminderUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/** The "Remind me to back up" row of Settings → Backup. */
@HiltViewModel
class BackupReminderViewModel @Inject constructor(
    getInterval: GetBackupReminderIntervalUseCase,
    startReminder: StartBackupReminderUseCase,
    private val setInterval: SetBackupReminderIntervalUseCase,
) : ViewModel() {
    private val _interval = MutableStateFlow(getInterval())
    val interval: StateFlow<BackupReminderInterval> = _interval.asStateFlow()

    init {
        // The first look at the Backup section starts the count for a user who never backed up
        startReminder()
    }

    fun onIntervalChosen(interval: BackupReminderInterval) {
        setInterval(interval)
        _interval.value = interval
    }
}
