package com.nyx.nyxchat.ui.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupInput
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.PhraseParse
import com.nyx.nyxchat.domain.backup.PhraseProblem
import com.nyx.nyxchat.domain.backup.RecoveryWordlist
import com.nyx.nyxchat.domain.backup.RestoreBackupUseCase
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreNotice
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.security.usecase.HasSecureLockScreenUseCase
import com.nyx.nyxchat.domain.transfer.TransferForeground
import com.nyx.nyxchat.ui.paywall.setupEnd
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

sealed interface RestoreFilePhase {
    /** No file chosen yet. */
    data object PickFile : RestoreFilePhase

    /** A file is chosen; waiting for its recovery phrase. */
    data object Passphrase : RestoreFilePhase

    data class Restoring(val bytes: Long) : RestoreFilePhase
}

data class RestoreFileUiState(
    val phase: RestoreFilePhase = RestoreFilePhase.PickFile,
    /** Set after a phrase that did not open the file; the user may try another. */
    val wrongPassphrase: Boolean = false,
    /** What is wrong with the phrase as typed; it was refused before the file was opened. */
    val problem: PhraseProblem? = null,
    // The phone has no screen lock: this path skips the end of onboarding, so it warns here
    val showNoScreenLockWarning: Boolean = false,
)

sealed interface RestoreFileEvent {
    data object OpenPicker : RestoreFileEvent

    /** The restore finished: the account is on this phone. */
    data class GoOn(val route: String) : RestoreFileEvent

    /** The restore failed for good; Welcome shows why. */
    data object GoWelcome : RestoreFileEvent
}

/**
 * The state machine of "Restore from backup file", reached after PIN setup.
 *
 * A phrase that is not twelve words of the list with a matching checksum is refused before the
 * file is opened. A wrong phrase refuses before anything is written, so the user stays here and
 * tries another. Every other failure has reset onboarding already ([RestoreBackupUseCase]), so the flow
 * ends: Welcome opens with the reason.
 */
@HiltViewModel
class RestoreFileViewModel @Inject constructor(
    private val restoreBackup: RestoreBackupUseCase,
    private val authState: AuthenticationStateManager,
    private val flow: RestoreFlowStore,
    private val foreground: TransferForeground,
    private val wordlist: RecoveryWordlist,
    hasSecureLockScreenUseCase: HasSecureLockScreenUseCase,
    private val gate: dagger.Lazy<PaywallGate>,
) : ViewModel() {
    private val _uiState = MutableStateFlow(RestoreFileUiState(showNoScreenLockWarning = !hasSecureLockScreenUseCase()))
    val uiState: StateFlow<RestoreFileUiState> = _uiState.asStateFlow()

    private val _events = Channel<RestoreFileEvent>(Channel.BUFFERED)
    val events: Flow<RestoreFileEvent> = _events.receiveAsFlow()

    private var input: BackupInput? = null

    fun onChooseFileClicked() {
        _events.trySend(RestoreFileEvent.OpenPicker)
    }

    /** The picker returned [file]; null when it was dismissed. */
    fun onFileChosen(file: BackupInput?) {
        if (file == null) return
        input = file
        _uiState.update { it.copy(phase = RestoreFilePhase.Passphrase, wrongPassphrase = false, problem = null) }
    }

    /** Words that start with [prefix], for the word being typed. */
    fun suggestions(prefix: CharSequence): List<String> = wordlist.startingWith(prefix, SUGGESTIONS)

    /**
     * The user tapped Restore with the [typed] phrase; the array is wiped before this returns.
     * Returns whether the restore started: a phrase that is not valid sets [RestoreFileUiState.problem]
     * and touches neither the file nor the key derivation.
     */
    fun onRestoreClicked(typed: CharArray): Boolean {
        val file = input
        if (file == null || _uiState.value.phase is RestoreFilePhase.Restoring) {
            typed.fill('\u0000')
            return false
        }
        val parsed = wordlist.parse(typed)
        typed.fill('\u0000')
        val phrase = when (parsed) {
            is PhraseParse.Invalid -> {
                _uiState.update { it.copy(problem = parsed.problem) }
                return false
            }
            is PhraseParse.Valid -> parsed.phrase
        }
        val passphrase = phrase.chars()
        _uiState.update { it.copy(phase = RestoreFilePhase.Restoring(0), wrongPassphrase = false, problem = null) }
        viewModelScope.launch {
            // Under the foreground service, so a restore of a large archive outlives the app going to
            // the background. No session exists yet on a fresh install, so no app lock can cut it.
            foreground.start(sending = false)
            try {
                val stream = file.open()
                val result = if (stream == null) {
                    BackupResult.Failed(BackupFailure.Io())
                } else {
                    restoreBackup(stream, passphrase) { progress ->
                        _uiState.update { state ->
                            if (state.phase is RestoreFilePhase.Restoring) state.copy(phase = RestoreFilePhase.Restoring(progress.bytes)) else state
                        }
                    }
                }
                when (result) {
                    is BackupResult.Success -> finish()
                    is BackupResult.Failed -> onFailed(result.failure)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Restore failed: ${e.javaClass.simpleName}")
                onFailed(BackupFailure.Io(e))
            } finally {
                passphrase.fill('\u0000')
                phrase.wipe()
                withContext(NonCancellable) { foreground.stop() }
            }
        }
        return true
    }

    /** The user left the restore: back to Welcome, nothing carried. */
    fun onCancelClicked() {
        flow.clear()
        _events.trySend(RestoreFileEvent.GoWelcome)
    }

    private suspend fun finish() {
        // The same step the onboarding takes at its end: opens the session and Navia.
        authState.onSetupCompleted()
        flow.clear()
        // The screen still shows the restore meanwhile, so nothing is pressed twice
        _events.trySend(RestoreFileEvent.GoOn(gate.get().setupEnd()))
    }

    private fun onFailed(failure: BackupFailure) {
        if (failure is BackupFailure.WrongPassphrase) {
            _uiState.update { it.copy(phase = RestoreFilePhase.Passphrase, wrongPassphrase = true) }
            return
        }
        flow.fail(RestoreNotice.Backup(failure))
        _events.trySend(RestoreFileEvent.GoWelcome)
    }

    private companion object {
        const val TAG = "RestoreFileVM"
        const val SUGGESTIONS = 4
    }
}
