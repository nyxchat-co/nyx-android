package com.nyx.nyxchat.ui.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.backup.StartStorageWorkUseCase
import com.nyx.nyxchat.domain.message.usecase.RunMessageExpiryUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Held by the signed-in shell: the first time it opens it starts the backup reminder's count and
 * schedules the daily storage work (auto-delete when set, the reminder unless off), and runs the
 * message lifetimes ([RunMessageExpiryUseCase]). Scheduling is
 * idempotent, so every later shell just confirms it. The auto-delete pass that is due waits for the
 * session to open and then runs. The wait lives in the view model's scope, which ends when the shell
 * leaves the composition: after a lock, that is once the activity is next started and the login
 * screen replaces the shell, so the pass re-checks that the session is usable before it touches the
 * database.
 */
@HiltViewModel
class StorageWorkViewModel @Inject constructor(
    startStorageWork: StartStorageWorkUseCase,
    runMessageExpiry: RunMessageExpiryUseCase,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
) : ViewModel() {
    init {
        viewModelScope.launch(ioDispatcher) { startStorageWork() }
        // Disappearing messages and view-once items, for as long as the session is unlocked
        viewModelScope.launch(ioDispatcher) { runMessageExpiry() }
    }
}
