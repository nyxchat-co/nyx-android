package com.nyx.nyxchat.ui.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.di.DefaultDispatcher
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
import com.nyx.nyxchat.domain.devices.JoinProblem
import com.nyx.nyxchat.domain.devices.JoinProgress
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.domain.devices.LinkCodec
import com.nyx.nyxchat.domain.devices.LinkRefusal
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.qr.RenderQrCodeUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.common.QrBitmap
import com.nyx.nyxchat.ui.common.toBitmap
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.random.Random

data class LinkJoinUiState(
    val step: JoinStep = JoinStep.IDLE,
    val qr: QrBitmap? = null,
    val codeFailed: Boolean = false,
    val refusal: LinkRefusal? = null,

    /** What the person has to put right on this device before another code is of use. */
    val problem: JoinProblem? = null,

    /** A join ended before it was complete, and the code on show is for the next one. */
    val startedOver: Boolean = false,
    /** Where the messages of the account are, once the join is [JoinStep.DONE]. */
    val history: HistoryState? = null,
) {
    /** Whether the person may go on without the messages: they come by themselves, and a transfer at hand is not cut short. */
    val canGoOn: Boolean get() = history?.stalled == true || history == HistoryState.RECEIVING
}

/** Where the join leads on to; the stack is cleared, so nothing of the setup is left below. */
enum class LinkJoinEvent(val route: String) {
    GoHome(Destinations.HOME),
    GoWelcome(Destinations.WELCOME),
    GoPrivacyLevel(Destinations.PRIVACY_LEVEL_SETUP),
}

/** Onboarding, after the PIN: this device shows the code the main device scans, then waits for the account to arrive. */
@HiltViewModel
class LinkJoinViewModel @Inject constructor(
    private val join: JoinAccountUseCase,
    private val progress: JoinProgress,
    private val renderQr: RenderQrCodeUseCase,
    private val flow: RestoreFlowStore,
    private val authState: AuthenticationStateManager,
    private val owed: OwedHistory,
    @DefaultDispatcher private val bitmapDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private val _uiState = MutableStateFlow(LinkJoinUiState())
    val uiState: StateFlow<LinkJoinUiState> = _uiState.asStateFlow()

    private val _events = Channel<LinkJoinEvent>(Channel.BUFFERED)
    val events: Flow<LinkJoinEvent> = _events.receiveAsFlow()

    /** Open already after a change of the level: the session of the refused try goes on. */
    private var sessionOpened = authState.isAuthenticated.value
    private var cancelling = false
    private var coding: Job? = null
    private var gone = false
    private val shown = MutableStateFlow(false)
    private var renewal: Job? = null

    init {
        // After a restart the login leads here, past the choice on Welcome
        if (flow.mode.value == null) flow.choose(RestoreMode.LinkDevice)
        val found = progress.step.value
        progress.step.onEach { step ->
            val startedOver = step == JoinStep.FAILED || step == JoinStep.STARTING_OVER || _uiState.value.startedOver && !step.arriving
            _uiState.value = _uiState.value.copy(step = step, refusal = progress.refusal.value, problem = progress.problem.value, startedOver = startedOver)
            when (step) {
                JoinStep.DONE -> flow.clear()
                JoinStep.FAILED -> if (!cancelling && progress.problem.value == null) showCode()
                else -> Unit
            }
        }.launchIn(viewModelScope)
        followHistory()
        // A lock and its PIN bring a new screen to a join that went on meanwhile
        if (!found.arriving && found != JoinStep.FAILED && found != JoinStep.DONE) showCode()
    }

    /** The join goes on to the messages by itself, and the app opens once they are here. */
    private fun followHistory() {
        combine(progress.step, owed.state, shown) { step, history, shown ->
            _uiState.value = _uiState.value.copy(history = history.takeIf { step == JoinStep.DONE })
            owed.awaited = shown && step == JoinStep.DONE && !gone
            step == JoinStep.DONE && history == HistoryState.SETTLED
        }.onEach { arrived ->
            if (arrived) goHome()
        }.launchIn(viewModelScope)
    }

    /** The screen came to the front, or left it. */
    fun onShown(isShown: Boolean) {
        shown.value = isShown
    }

    /** The person asks for the messages again, where they do not come by themselves. */
    fun onMessagesClicked() = owed.tryNow()

    /** Into the app without the messages; [OwedHistory] goes on from there. */
    fun onLaterClicked() = goHome()

    private fun goHome() {
        if (gone) return
        gone = true
        owed.awaited = false
        _events.trySend(LinkJoinEvent.GoHome)
    }

    override fun onCleared() {
        owed.awaited = false
    }

    /** A new code: the first, the one after a join that failed, or after a code that lapsed or could not be made. */
    fun showCode() {
        renewal?.cancel()
        coding?.cancel()
        coding = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(qr = null, codeFailed = false)
            val text = try {
                if (!sessionOpened) {
                    authState.onSetupCompleted()
                    sessionOpened = true
                }
                join.showCode()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (text == null) {
                _uiState.value = _uiState.value.copy(codeFailed = progress.step.value != JoinStep.STARTING_OVER)
                return@launch
            }
            renewal = viewModelScope.launch { renewWhenLapsed() }
            _uiState.value = try {
                _uiState.value.copy(qr = renderQr(text, QR_PIXELS).toBitmap(bitmapDispatcher))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value.copy(codeFailed = true)
            }
        }
    }

    /** Asks the age again and again: one long wait would not count the hours a computer slept with the code on its screen. */
    private suspend fun renewWhenLapsed() {
        val lifetime = LinkCodec.RENEW_SECONDS * 1000 - Random.nextLong(RENEW_JITTER_MS)
        while (true) {
            delay(RENEW_CHECK_MS)
            val step = progress.step.value
            if (step != JoinStep.SHOWING_CODE && step != JoinStep.IDLE) return
            val age = join.codeAgeMs()
            if (age == null || age >= lifetime) return showCode()
        }
    }

    fun onCancelClicked() = leave(LinkJoinEvent.GoWelcome)

    /**
     * Back to the choice of a level after a refusal for a lower one. The session stays open: closing it would drop the keys the PIN
     * unlocked, and the level moves the open connection to its own route.
     */
    fun onChangeLevelClicked() = leave(LinkJoinEvent.GoPrivacyLevel)

    private fun leave(event: LinkJoinEvent) {
        // A join that is complete has nothing to cancel; one that is being undone needs the session, and ends in Welcome by itself
        if (cancelling || progress.step.value == JoinStep.DONE || progress.step.value == JoinStep.STARTING_OVER) return
        cancelling = true
        renewal?.cancel()
        coding?.cancel()
        viewModelScope.launch {
            try {
                join.cancel()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.w(TAG, "The join was not cancelled cleanly: ${e.javaClass.simpleName}")
            }
            // The cancel came as the account was being filed, and is an undo now
            if (progress.step.value == JoinStep.STARTING_OVER) {
                cancelling = false
                return@launch
            }
            if (event == LinkJoinEvent.GoWelcome) {
                authState.onSetupAbandoned()
                sessionOpened = false
                flow.clear()
            }
            _events.trySend(event)
            cancelling = false
        }
    }

    private companion object {
        const val TAG = "LinkJoin"
        const val QR_PIXELS = 768
        const val RENEW_JITTER_MS = 60_000L
        const val RENEW_CHECK_MS = 5_000L
    }
}
