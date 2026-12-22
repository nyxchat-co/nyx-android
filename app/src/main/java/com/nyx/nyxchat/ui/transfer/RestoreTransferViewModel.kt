package com.nyx.nyxchat.ui.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreFromTransferUseCase
import com.nyx.nyxchat.domain.backup.RestoreNotice
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.security.usecase.HasSecureLockScreenUseCase
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferReceiver
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.TransferState
import com.nyx.nyxchat.ui.paywall.setupEnd
import com.nyx.nyxchat.utils.logging.Logger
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
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

sealed interface RestoreTransferPhase {
    /** The camera is looking for the old phone's code. */
    data object Scanning : RestoreTransferPhase

    data object Connecting : RestoreTransferPhase

    /** Paired: the user types [sas] on the old phone. */
    class ShowingDigits(val sas: String) : RestoreTransferPhase {
        override fun toString() = "ShowingDigits"
    }

    /** The old phone confirmed; the archive is arriving and being restored. */
    data class Receiving(val bytes: Long) : RestoreTransferPhase

    /**
     * The account is restored, but the old phone could not be told, so it is not erased and will
     * not erase itself. This phone opens only when the user has read that.
     */
    data object OldPhoneNotTold : RestoreTransferPhase
}

data class RestoreTransferUiState(
    val phase: RestoreTransferPhase = RestoreTransferPhase.Scanning,
    // Why the last attempt failed: shown under the scanner, which is back for another try
    val error: RestoreNotice? = null,
    // The phone has no screen lock: this path skips the end of onboarding, so it warns here
    val showNoScreenLockWarning: Boolean = false,
)

sealed interface RestoreTransferEvent {
    data class GoOn(val route: String) : RestoreTransferEvent

    /** The user left the transfer, or the restored account could not be opened. */
    data object GoWelcome : RestoreTransferEvent
}

/**
 * The state machine of the new phone in a phone-to-phone transfer, reached after PIN setup: scan,
 * connect, show the six digits, receive and restore, then tell the old phone and open Home. The
 * old phone is told for up to 60 seconds; if it cannot be, this phone still opens, after a
 * notice that the old one must be erased by hand. A failed attempt returns to the scanner with
 * the reason, and only a cancel leaves.
 */
@HiltViewModel
class RestoreTransferViewModel @Inject constructor(
    private val sessions: TransferSessions,
    private val restoreFromTransfer: RestoreFromTransferUseCase,
    private val authState: AuthenticationStateManager,
    private val flow: RestoreFlowStore,
    hasSecureLockScreenUseCase: HasSecureLockScreenUseCase,
    private val gate: dagger.Lazy<PaywallGate>,
) : ViewModel() {
    private val _uiState = MutableStateFlow(RestoreTransferUiState(showNoScreenLockWarning = !hasSecureLockScreenUseCase()))
    val uiState: StateFlow<RestoreTransferUiState> = _uiState.asStateFlow()

    private val _events = Channel<RestoreTransferEvent>(Channel.BUFFERED)
    val events: Flow<RestoreTransferEvent> = _events.receiveAsFlow()

    private var receiver: TransferReceiver? = null
    private var job: Job? = null
    private var stateJob: Job? = null
    private var ended = false
    private var attempt = 0

    /** The camera read [code]. Only the first one counts; the text is never logged or kept. */
    fun onQrScanned(code: String) {
        if (receiver != null || ended) return
        val session = sessions.newReceiver()
        receiver = session
        val thisAttempt = ++attempt
        _uiState.update { it.copy(phase = RestoreTransferPhase.Connecting, error = null) }
        observe(session, thisAttempt)
        job = viewModelScope.launch {
            try {
                session.connect(code)
                val link = session.awaitChannel()
                val result = try {
                    restoreFromTransfer(link.stream, link.key) { progress ->
                        _uiState.update { s -> if (s.phase is RestoreTransferPhase.Receiving) s.copy(phase = RestoreTransferPhase.Receiving(progress.bytes)) else s }
                    }
                } finally {
                    link.key.fill(0)
                }
                when (result) {
                    is BackupResult.Success -> finish(session)
                    is BackupResult.Failed -> end(RestoreNotice.Backup(result.failure), session, thisAttempt)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TransferException) {
                end(RestoreNotice.Transfer(e.failure), session, thisAttempt)
            } catch (e: Exception) {
                Logger.w(TAG, "Transfer failed: ${e.javaClass.simpleName}")
                end(RestoreNotice.Transfer(TransferFailure.Io), session, thisAttempt)
            }
        }
    }

    /** The user leaves: the session ends and Welcome opens with nothing carried. */
    fun onCancelClicked() {
        if (ended) return
        ended = true
        receiver?.cancel()
        job?.cancel()
        stateJob?.cancel()
        flow.clear()
        _events.trySend(RestoreTransferEvent.GoWelcome)
    }

    private fun observe(session: TransferReceiver, thisAttempt: Int) {
        stateJob = viewModelScope.launch {
            session.state.collect { state ->
                when (state) {
                    is TransferState.Paired -> setPhase(RestoreTransferPhase.ShowingDigits(state.sas))
                    is TransferState.Confirmed -> setPhase(RestoreTransferPhase.Receiving(0))
                    is TransferState.Streaming -> {
                        _uiState.update { s -> if (s.phase is RestoreTransferPhase.Receiving || s.phase is RestoreTransferPhase.ShowingDigits) s.copy(phase = RestoreTransferPhase.Receiving(state.bytes)) else s }
                    }
                    is TransferState.Failed -> end(RestoreNotice.Transfer(state.reason), session, thisAttempt)
                    else -> Unit
                }
            }
        }
    }

    private suspend fun finish(session: TransferReceiver) {
        if (ended) return
        ended = true
        // The account is on this phone: tell the old phone first. It stops its mediator socket for
        // the whole transfer, and this phone opens its own session (the AUTH with the new epoch)
        // only once the acknowledgement is out, so the two never hold the account's socket at once.
        if (acknowledge(session)) {
            openSession()
        } else {
            // The account is already here, so this phone cannot be refused. The mediator's epoch
            // check stops the old phone from using it, but it keeps the data until it is erased,
            // and only the user can do that now.
            _uiState.update { it.copy(phase = RestoreTransferPhase.OldPhoneNotTold) }
        }
    }

    /** The user has read that the old phone is still full: this phone opens. */
    fun onOldPhoneNoticeRead() {
        if (_uiState.value.phase !is RestoreTransferPhase.OldPhoneNotTold) return
        viewModelScope.launch { openSession() }
    }

    /** Sends the acknowledgement, trying again every [ACK_RETRY_MILLIS] for about a minute while the old phone does not answer. */
    private suspend fun acknowledge(session: TransferReceiver): Boolean {
        repeat(ACK_ATTEMPTS) { attempt ->
            try {
                session.sendImported()
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Acknowledgement not sent: ${e.javaClass.simpleName}")
            }
            if (attempt < ACK_ATTEMPTS - 1) delay(ACK_RETRY_MILLIS)
        }
        return false
    }

    private suspend fun openSession() {
        authState.onSetupCompleted()
        flow.clear()
        _events.trySend(RestoreTransferEvent.GoOn(gate.get().setupEnd()))
    }

    // The attempt failed: the scanner comes back with the reason and the PIN stays. A late report
    // from an attempt already ended is dropped.
    private fun end(notice: RestoreNotice, session: TransferReceiver, thisAttempt: Int) {
        if (ended || thisAttempt != attempt) return
        attempt++
        session.cancel()
        stateJob?.cancel()
        job?.cancel()
        receiver = null
        _uiState.update { it.copy(phase = RestoreTransferPhase.Scanning, error = notice) }
    }

    private fun setPhase(phase: RestoreTransferPhase) {
        if (!ended) _uiState.update { it.copy(phase = phase) }
    }

    override fun onCleared() {
        if (!ended) receiver?.cancel()
    }

    private companion object {
        const val TAG = "RestoreTransferVM"
        const val ACK_ATTEMPTS = 31
        const val ACK_RETRY_MILLIS = 2_000L
    }
}
