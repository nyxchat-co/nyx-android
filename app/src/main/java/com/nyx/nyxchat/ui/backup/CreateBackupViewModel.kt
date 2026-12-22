package com.nyx.nyxchat.ui.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupOutput
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.RecoveryPhrase
import com.nyx.nyxchat.domain.backup.RecoveryWordlist
import com.nyx.nyxchat.domain.backup.backupFileName
import com.nyx.nyxchat.domain.backup.discardQuietly
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.time.LocalDate
import javax.inject.Inject
import kotlin.time.Duration.Companion.minutes

/** Where the "Create backup file" screen is. */
sealed interface CreateBackupPhase {
    /** Choosing whether to include media. */
    data object Form : CreateBackupPhase

    /** The recovery phrase is on screen to be written down. */
    data class Phrase(val phrase: RecoveryPhrase) : CreateBackupPhase

    /** The user types the words at [positions] (counted from 1) to show the phrase was saved. */
    data class Confirm(val positions: List<Int>, val wrong: Boolean = false) : CreateBackupPhase

    /** Writing the file; [bytes] is how much of the archive is out. */
    data class Working(val bytes: Long) : CreateBackupPhase

    data class Done(val summary: BackupSummary) : CreateBackupPhase

    data class Failed(val failure: BackupFailure) : CreateBackupPhase
}

data class CreateBackupUiState(
    val includeMedia: Boolean = true,
    val phase: CreateBackupPhase = CreateBackupPhase.Form,
)

/** One-shot request to the screen. */
sealed interface CreateBackupEvent {
    /** Open the system "save as" picker with this file name. */
    data class ChooseFile(val fileName: String) : CreateBackupEvent
}

/**
 * The state machine of "Create backup file": Form, PIN, a fresh recovery phrase, a check that the
 * user typed three of its words, the file picker, the write.
 *
 * The phrase is made after the PIN and kept as a [RecoveryPhrase] (word indices, never one
 * `String`) until the backup is saved or the screen is cleared, when it is wiped. It survives a
 * cancelled picker and a failed or cancelled write, because the user has written it down by then.
 * The words the user types arrive as arrays that are wiped here.
 *
 * The phrase does not hold off the app lock: at the lock deadline the screen goes and the phrase is
 * wiped with it. The file write is not this view model's: [BackupWriteRun] owns it and holds the
 * session open, so the lock does not cut it off, and the screen that opens after the unlock shows it
 * again. Five minutes after
 * the phrase last came on screen it is also wiped and the form returns, so a phone left lit shows
 * the words only that long.
 */
@HiltViewModel
class CreateBackupViewModel @Inject constructor(
    private val run: BackupWriteRun,
    private val wordlist: RecoveryWordlist,
    pinStepUp: PinStepUp,
) : ViewModel() {
    private val _uiState = MutableStateFlow(CreateBackupUiState())
    val uiState: StateFlow<CreateBackupUiState> = _uiState.asStateFlow()

    /** The PIN prompt that stands in front of the phrase; the screen shows it. */
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    private val _events = Channel<CreateBackupEvent>(Channel.BUFFERED)
    val events: Flow<CreateBackupEvent> = _events.receiveAsFlow()

    private val random = SecureRandom()
    private var phrase: RecoveryPhrase? = null

    /** The user typed the phrase's words right; a file may be written. */
    private var confirmed = false
    private var phraseGuard: Job? = null

    init {
        viewModelScope.launch { run.state.collect(::onRunState) }
    }

    fun onIncludeMediaChanged(include: Boolean) {
        _uiState.update { it.copy(includeMedia = include) }
    }

    /**
     * The archive carries every key, so the PIN is asked again before a phrase exists, however
     * fresh the unlock is. Closing the prompt leaves the form as it was.
     */
    fun onStartClicked() {
        stepUp.require {
            phrase = wordlist.newPhrase(random)
            confirmed = false
            showPhrase()
        }
    }

    /** The user says the phrase is saved: three of its words are asked for. */
    fun onPhraseSaved() {
        val words = phrase?.words ?: return
        val positions = words.indices.map { it + 1 }.shuffled(random).take(CONFIRM_WORDS).sorted()
        guardPhrase()
        _uiState.update { it.copy(phase = CreateBackupPhase.Confirm(positions)) }
    }

    fun onBackToPhrase() {
        confirmed = false
        showPhrase()
    }

    /**
     * The user typed one word per asked position. The arrays are wiped before this returns. Right
     * words open the file picker; a wrong one keeps the screen and says so.
     */
    fun onConfirmClicked(typed: List<CharArray>, today: LocalDate = LocalDate.now()) {
        val held = phrase
        val asked = (_uiState.value.phase as? CreateBackupPhase.Confirm)?.positions
        val right = held != null && asked != null && asked.zip(typed).all { (position, word) -> held.hasWordAt(position, word) }
        typed.forEach { it.fill('\u0000') }
        if (right) {
            confirmed = true
            _events.trySend(CreateBackupEvent.ChooseFile(backupFileName(today)))
        } else if (asked != null) {
            _uiState.update { it.copy(phase = CreateBackupPhase.Confirm(asked, wrong = true)) }
        }
    }

    /** The picker came back without a file: nothing is written, the phrase stays on screen. */
    fun onFileChoiceCancelled() {
        onBackToPhrase()
    }

    /** The picker returned a file; [output] opens it. */
    fun onFileChosen(output: BackupOutput) {
        val held = phrase
        if (held == null || !confirmed) {
            output.discardQuietly()
            return
        }
        confirmed = false
        phraseGuard?.cancel()
        _uiState.update { it.copy(phase = CreateBackupPhase.Working(0)) }
        run.start(output, held.chars(), _uiState.value.includeMedia)
    }

    /** Stops a running backup; the file is left partial and the phrase comes back. */
    fun onCancelClicked() {
        run.cancel()
    }

    /** Back to the phrase after a failure; picking a file and confirming it start over. */
    fun onTryAgain() {
        run.acknowledge()
        onBackToPhrase()
    }

    /** The screen has shown how the write ended. */
    fun onOutcomeShown() = run.markSeen()

    override fun onCleared() {
        phrase?.wipe()
        phraseGuard?.cancel()
        run.screenGone()
    }

    /** The write's state, as the screen shows it; a screen that returns after the lock finds the write still there. */
    private fun onRunState(state: BackupWriteState) {
        when (state) {
            BackupWriteState.Idle -> if (_uiState.value.phase is CreateBackupPhase.Working) showPhrase()
            is BackupWriteState.Working -> _uiState.update { it.copy(phase = CreateBackupPhase.Working(state.bytes)) }
            is BackupWriteState.Done -> {
                phrase?.wipe()
                phrase = null
                _uiState.update { it.copy(phase = CreateBackupPhase.Done(state.summary)) }
            }
            is BackupWriteState.Failed -> _uiState.update { it.copy(phase = CreateBackupPhase.Failed(state.failure)) }
        }
    }

    private fun showPhrase() {
        val held = phrase
        _uiState.update { it.copy(phase = if (held == null) CreateBackupPhase.Form else CreateBackupPhase.Phrase(held)) }
        if (held != null) guardPhrase()
    }

    /** Starts the clock that wipes the phrase if the screen is left alone. */
    private fun guardPhrase() {
        phraseGuard?.cancel()
        phraseGuard = viewModelScope.launch {
            delay(PHRASE_IDLE)
            phrase?.wipe()
            phrase = null
            confirmed = false
            _uiState.update { it.copy(phase = CreateBackupPhase.Form) }
        }
    }

    private companion object {
        const val TAG = "CreateBackupVM"
        const val CONFIRM_WORDS = 3
        val PHRASE_IDLE = 5.minutes
    }
}
