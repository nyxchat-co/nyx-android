package com.nyx.nyxchat.ui.transfer

import android.graphics.Bitmap
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.di.DefaultDispatcher
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.SendTransferArchiveUseCase
import com.nyx.nyxchat.domain.qr.RenderQrCodeUseCase
import com.nyx.nyxchat.domain.transfer.RetireDeviceUseCase
import com.nyx.nyxchat.domain.transfer.SocketHold
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferSender
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.TransferState
import com.nyx.nyxchat.domain.transfer.TransferTiming
import com.nyx.nyxchat.domain.transfer.usecase.CloseOpenWhistlesUseCase
import com.nyx.nyxchat.ui.common.toBitmap
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** Why the old phone's transfer ended without erasing the phone. */
sealed interface SendFailure {
    data class Transfer(val failure: TransferFailure) : SendFailure

    /** The archive could not be written to the new phone. */
    data object Archive : SendFailure

    /** The new phone never said the import was committed. This phone is untouched. */
    data object NoAcknowledgement : SendFailure

    /** The new phone has the account, but erasing this phone failed. */
    data object RetireFailed : SendFailure
}

sealed interface SendTransferPhase {
    /** The explainer; nothing is listening. */
    data object Explainer : SendTransferPhase

    /** Opening the listener. */
    data object Starting : SendTransferPhase

    /** The QR is up; [secondsLeft] counts down its window. */
    data class ShowingQr(val qr: Bitmap?, val secondsLeft: Int) : SendTransferPhase

    /** Paired: the user types the six digits the new phone shows. */
    data class EnterDigits(val wrongEntries: Int) : SendTransferPhase

    /** The archive is going out. */
    data class Sending(val bytes: Long) : SendTransferPhase

    /** Written; waiting for the new phone's acknowledgement. */
    data object WaitingForNewPhone : SendTransferPhase

    data object ClosingWhistles : SendTransferPhase

    data object Erasing : SendTransferPhase

    /** The phone is erased; the use case has already restarted the app, so this is seen at most for a frame. */
    data object Done : SendTransferPhase

    data class Failed(val failure: SendFailure) : SendTransferPhase

    /** Phases in which the screen stays on and Back is held. */
    val isBusy: Boolean
        get() = this is Starting || this is ShowingQr || this is EnterDigits || this is Sending || this is WaitingForNewPhone || this is ClosingWhistles || this is Erasing
}

data class SendTransferUiState(val phase: SendTransferPhase = SendTransferPhase.Explainer)

/**
 * The state machine of "Transfer to a new phone" on the old phone.
 *
 * It lives in the application scope, not in the screen's view model: the app lock clears the
 * screens at its deadline, and a transfer that was cut off there would leave the new phone
 * activated with no acknowledgement to erase this one. The screen observes [state] and sends
 * the user's taps; leaving the screen, or the lock, ends nothing. The transfer ends in
 * [SendTransferPhase.Done], [SendTransferPhase.Failed] or the user's cancel, and a finished state
 * stays until [acknowledge] so a user who comes back after an unlock still sees it.
 *
 * The order that matters:
 *  1. the user confirms the six digits;
 *  2. the open whistles are closed (they need the mediator socket, and cannot move to the new
 *     phone);
 *  3. the mediator socket goes down and stays down ([SocketHold]), so no message reaches this phone
 *     after the archive was cut: the mediator keeps it queued for the new phone;
 *  4. the archive is sent, and the new phone's acknowledgement awaited;
 *  5. only on that acknowledgement is the phone erased ([RetireDeviceUseCase]).
 *
 * The use cases are [Lazy]: the login screen reads this run's state before the PIN unlock, and
 * building them then would open the encrypted database behind the key gate.
 *
 * Every failure before the acknowledgement cancels the session, lifts the socket hold and
 * reconnects, and leaves the phone as it was (minus the whistles, which closing cannot undo).
 */
@Singleton
class SendTransferRun @Inject constructor(
    private val sessions: Lazy<TransferSessions>,
    private val sendArchive: Lazy<SendTransferArchiveUseCase>,
    private val closeOpenWhistles: Lazy<CloseOpenWhistlesUseCase>,
    private val retireDevice: Lazy<RetireDeviceUseCase>,
    private val renderQr: RenderQrCodeUseCase,
    private val socketHold: SocketHold,
    private val workHold: BackupWorkHold,
    @ApplicationScope private val appScope: CoroutineScope,
    @DefaultDispatcher private val bitmapDispatcher: CoroutineDispatcher,
) {
    private val _state = MutableStateFlow(SendTransferUiState())
    val state: StateFlow<SendTransferUiState> = _state.asStateFlow()

    /** The transfer's coroutines run on the main thread, as the screen's did, so its fields need no lock. */
    private val scope = CoroutineScope(appScope.coroutineContext + Dispatchers.Main.immediate)

    /** Whether there is anything to show a user who comes back: a running transfer, or an outcome nobody has seen. */
    val hasStateToShow: Boolean get() = _state.value.phase !is SendTransferPhase.Explainer

    private var sender: TransferSender? = null
    private var sessionJob: Job? = null
    private var countdownJob: Job? = null
    private var stateJob: Job? = null

    /** The socket is held down; lifted on every way out before the acknowledgement. */
    private var socketHeld = false

    /** The session close after an app lock waits for this transfer ([BackupWorkHold]). */
    private var workHeld = false

    /** The screen has shown the failure the transfer ended in. */
    private var outcomeSeen = false

    init {
        workHold.onStop(::stopAndWait)
    }

    /**
     * Ends a transfer that has not erased this phone yet and waits for its job; for a logout or an
     * erase of the phone. A transfer that is erasing it is the erase, and is left alone.
     */
    private suspend fun stopAndWait() {
        val running = withContext(Dispatchers.Main.immediate) {
            val phase = _state.value.phase
            if (!phase.isBusy || phase is SendTransferPhase.Erasing) return@withContext null
            val job = sessionJob
            sender?.cancel()
            stopWork()
            releaseHolds()
            sender = null
            setPhase(SendTransferPhase.Explainer)
            job
        }
        running?.join()
    }

    /** The user passed the PIN prompt in front of the start: the transfer begins. */
    fun start() {
        if (_state.value.phase !is SendTransferPhase.Explainer) return
        setPhase(SendTransferPhase.Starting)
        acquireWorkHold()
        val session = sessions.get().newSender()
        sender = session
        sessionJob = scope.launch {
            try {
                val qr = session.open()
                val bitmap = try {
                    renderQr(qr, QR_SIZE_PIXELS).toBitmap(bitmapDispatcher)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "QR not rendered: ${e.javaClass.simpleName}")
                    null
                }
                setPhase(SendTransferPhase.ShowingQr(bitmap, TransferTiming.QR_TTL_SECONDS))
                startCountdown()
                observe(session)
                runTransfer(session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TransferException) {
                fail(SendFailure.Transfer(e.failure), session)
            } catch (e: Exception) {
                Logger.w(TAG, "Transfer failed: ${e.javaClass.simpleName}")
                fail(SendFailure.Transfer(TransferFailure.Io), session)
            }
        }
    }

    /**
     * The user typed [digits], the six the new phone shows. A match goes on; a miss counts, and the
     * session ends after the third.
     */
    fun enterDigits(digits: String) {
        val session = sender ?: return
        val phase = _state.value.phase as? SendTransferPhase.EnterDigits ?: return
        if (!session.confirmSas(digits.trim())) {
            // The third miss ends the session: its Failed state arrives through observe().
            setPhase(SendTransferPhase.EnterDigits(phase.wrongEntries + 1))
        }
    }

    /** The user says the digits differ, or leaves: the session ends and the phone stays as it is. */
    fun cancel() {
        val phase = _state.value.phase
        if (phase is SendTransferPhase.Erasing || phase is SendTransferPhase.ClosingWhistles || phase is SendTransferPhase.Done) return
        if (phase is SendTransferPhase.EnterDigits) sender?.rejectSas()
        sender?.cancel()
        stopWork()
        releaseHolds()
        sender = null
        setPhase(SendTransferPhase.Explainer)
    }

    /** After a failure: back to the explainer for a fresh session. */
    fun tryAgain() {
        if (_state.value.phase is SendTransferPhase.Failed) {
            sender = null
            outcomeSeen = false
            setPhase(SendTransferPhase.Explainer)
        }
    }

    /** After the new phone has the account but erasing failed: try the erase again. */
    fun retryErase() {
        if ((_state.value.phase as? SendTransferPhase.Failed)?.failure != SendFailure.RetireFailed) return
        sessionJob = scope.launch { retire() }
    }

    private fun observe(session: TransferSender) {
        stateJob?.cancel()
        stateJob = scope.launch {
            session.state.collect { state ->
                when (state) {
                    is TransferState.Paired -> {
                        countdownJob?.cancel()
                        if (_state.value.phase is SendTransferPhase.ShowingQr) setPhase(SendTransferPhase.EnterDigits(0))
                    }
                    is TransferState.Streaming -> {
                        val phase = _state.value.phase
                        if (phase is SendTransferPhase.Sending || phase is SendTransferPhase.EnterDigits) setPhase(SendTransferPhase.Sending(state.bytes))
                    }
                    is TransferState.Failed -> {
                        val phase = _state.value.phase
                        if (phase.isBusy && phase !is SendTransferPhase.Erasing) {
                            fail(SendFailure.Transfer(state.reason), session)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private suspend fun runTransfer(session: TransferSender) {
        val link = session.awaitChannel()
        // The digits matched. The whistles go first, while the socket still works, then the socket
        // is held down for the whole stream.
        setPhase(SendTransferPhase.ClosingWhistles)
        closeOpenWhistles.get()()
        // A failure while the whistles closed has stopped this job and released nothing, as nothing
        // was held: a hold set below would never be lifted. A close that returns after the stop,
        // rather than throwing, must not go on to it.
        currentCoroutineContext().ensureActive()
        socketHeld = true
        socketHold.holdDown()
        setPhase(SendTransferPhase.Sending(0))
        val result = try {
            sendArchive.get()(link.stream, link.key) { progress ->
                _state.update { s -> if (s.phase is SendTransferPhase.Sending) s.copy(phase = SendTransferPhase.Sending(progress.bytes)) else s }
            }
        } finally {
            link.key.fill(0)
        }
        if (result is BackupResult.Failed) {
            fail(SendFailure.Archive, session)
            return
        }
        setPhase(SendTransferPhase.WaitingForNewPhone)
        if (!session.awaitImported(TransferTiming.IMPORT_ACK_MILLIS)) {
            // No acknowledgement: this phone stays exactly as it is.
            fail(SendFailure.NoAcknowledgement, session)
            return
        }
        // Only now is the account safely on the other phone. The socket stays held: this phone
        // never talks to the mediator again.
        socketHeld = false
        retire()
    }

    private suspend fun retire() {
        setPhase(SendTransferPhase.Erasing)
        try {
            retireDevice.get()()
            setPhase(SendTransferPhase.Done)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Retire failed: ${e.javaClass.simpleName}")
            setPhase(SendTransferPhase.Failed(SendFailure.RetireFailed))
        }
    }

    private fun fail(failure: SendFailure, session: TransferSender) {
        // A failure after the acknowledgement is not one of the transfer.
        if (_state.value.phase is SendTransferPhase.Failed || _state.value.phase is SendTransferPhase.Done) return
        stopWork()
        session.cancel()
        releaseHolds()
        setPhase(SendTransferPhase.Failed(failure))
    }

    private fun startCountdown() {
        countdownJob?.cancel()
        countdownJob = scope.launch {
            var left = TransferTiming.QR_TTL_SECONDS
            while (left > 0) {
                delay(1_000)
                left--
                _state.update { s -> (s.phase as? SendTransferPhase.ShowingQr)?.let { s.copy(phase = it.copy(secondsLeft = left)) } ?: s }
            }
        }
    }

    private fun acquireWorkHold() {
        if (!workHeld) {
            workHeld = true
            workHold.acquire()
        }
    }

    /** Before the acknowledgement: this phone stays, so its socket comes back and the lock may run. */
    private fun releaseHolds() {
        if (socketHeld) {
            socketHeld = false
            socketHold.release(reconnect = true)
        }
        if (workHeld) {
            workHeld = false
            workHold.release()
        }
    }

    private fun stopWork() {
        countdownJob?.cancel()
        stateJob?.cancel()
        // The session job is the caller of fail() on some paths; cancelling it there is harmless.
        sessionJob?.cancel()
    }

    private fun setPhase(phase: SendTransferPhase) {
        _state.value = SendTransferUiState(phase)
    }

    /** The screen showed the user how the transfer ended. */
    fun markSeen() {
        if (_state.value.phase is SendTransferPhase.Failed) outcomeSeen = true
    }

    /**
     * The screen is gone. A failure the user has seen is cleared, so the screen opens on the
     * explainer next time; one they have not (the lock cleared the screen first) stays for the
     * next visit. A running transfer is never touched, and neither is a failed erase, which the
     * user still has to finish.
     */
    fun screenGone() {
        val phase = _state.value.phase
        if (outcomeSeen && phase is SendTransferPhase.Failed && phase.failure != SendFailure.RetireFailed) tryAgain()
    }

    companion object {
        private const val TAG = "SendTransferRun"
        private const val QR_SIZE_PIXELS = 720
    }
}
