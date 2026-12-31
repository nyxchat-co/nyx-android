package com.nyx.nyxchat.ui.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.di.DefaultDispatcher
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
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

    /** Where the messages of the account are, once the join is [JoinStep.DONE]. */
    val history: HistoryState? = null,
) {
    /** Whether the person may go on without the messages: they come by themselves, and a transfer at hand is not cut short. */
    val canGoOn: Boolean get() = history == HistoryState.WAITING || history == HistoryState.RECEIVING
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
    private var gone = false
    private var renewal: Job? = null

    init {
        progress.step.onEach { step ->
            _uiState.value = _uiState.value.copy(step = step, refusal = progress.refusal.value)
            if (step == JoinStep.DONE) flow.clear()
        }.launchIn(viewModelScope)
        followHistory()
        showCode()
    }

    /** The join goes on to the messages by itself, and the app opens once they are here. */
    private fun followHistory() {
        combine(progress.step, owed.state) { step, history -> history.takeIf { step == JoinStep.DONE } to step }.onEach { (history, step) ->
            _uiState.value = _uiState.value.copy(history = history)
            owed.awaited = step == JoinStep.DONE && !gone
            if (history == HistoryState.SETTLED) goHome()
        }.launchIn(viewModelScope)
    }

    /** Into the app without the messages; [OwedHistory] goes on by itself. */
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

    /** A new code, after a failed join or a code that could not be made. */
    fun showCode() {
        renewal?.cancel()
        viewModelScope.launch {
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
                _uiState.value = _uiState.value.copy(codeFailed = true)
                return@launch
            }
            renewal = viewModelScope.launch {
                delay(LinkCodec.RENEW_SECONDS * 1000 - Random.nextLong(RENEW_JITTER_MS))
                if (progress.step.value == JoinStep.SHOWING_CODE) showCode()
            }
            _uiState.value = try {
                _uiState.value.copy(qr = renderQr(text, QR_PIXELS).toBitmap(bitmapDispatcher))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value.copy(codeFailed = true)
            }
        }
    }

    fun onCancelClicked() = leave(LinkJoinEvent.GoWelcome)

    /**
     * Back to the choice of a level after a refusal for a lower one. The session stays open: closing it would drop the keys the PIN
     * unlocked, and the level moves the open connection to its own route.
     */
    fun onChangeLevelClicked() = leave(LinkJoinEvent.GoPrivacyLevel)

    private fun leave(event: LinkJoinEvent) {
        if (cancelling || progress.step.value == JoinStep.DONE) return
        cancelling = true
        renewal?.cancel()
        viewModelScope.launch {
            try {
                join.cancel()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.w(TAG, "The join was not cancelled cleanly: ${e.javaClass.simpleName}")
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
    }
}
