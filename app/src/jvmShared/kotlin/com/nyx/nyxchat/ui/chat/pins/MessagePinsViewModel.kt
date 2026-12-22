package com.nyx.nyxchat.ui.chat.pins

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.PinDuration
import com.nyx.nyxchat.domain.chat.usecase.ObservePinsUseCase
import com.nyx.nyxchat.domain.chat.usecase.SetPinUseCase
import com.nyx.nyxchat.domain.model.PinnedMessage
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The pin shown in the banner under the chat header, and which of the chat's pins it is.
 *
 * @property position 1 for the newest pin
 */
data class PinBannerState(val pin: PinnedMessage, val position: Int, val total: Int)

/**
 * The pins of one chat screen: the banner under the header, the sheet that asks how long a pin
 * lasts and the one that offers to take it off.
 *
 * The banner shows the newest pin; a tap on it moves it to the next older one, around to the
 * newest again, and a new pin brings it back to the newest. The write is the repository's, which
 * runs to the end even when this screen goes; a refusal, a message that stopped taking a pin since
 * the tap, is told through [notices].
 */
@HiltViewModel
class MessagePinsViewModel @Inject constructor(
    observePins: ObservePinsUseCase,
    private val setPin: SetPinUseCase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val conversationId: String = savedStateHandle.get<String>("conversationId") ?: ""

    /** The chat's pins that have not ended, newest first. */
    val pins: StateFlow<List<PinnedMessage>> = (if (conversationId.isEmpty()) emptyFlow() else observePins(conversationId))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    // The pin a tap moved the banner to, with the newest pin it moved from: a newer pin brings the banner back to the newest
    private val shown = MutableStateFlow<Pair<String, String>?>(null)

    /** The pin the banner shows, or null when the chat has none. */
    val banner: StateFlow<PinBannerState?> = combine(pins, shown) { pins, shown ->
        val index = if (shown != null && shown.first == pins.firstOrNull()?.messageId) pins.indexOfFirst { it.messageId == shown.second }.coerceAtLeast(0) else 0
        pins.getOrNull(index)?.let { PinBannerState(it, index + 1, pins.size) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    private val _choosingFor = MutableStateFlow<String?>(null)

    /** The local id of the message the duration sheet pins, or null while it is shut. */
    val choosingFor: StateFlow<String?> = _choosingFor.asStateFlow()

    private val _offeringUnpin = MutableStateFlow<String?>(null)

    /** The local id of the message the unpin sheet offers to take off, or null while it is shut. */
    val offeringUnpin: StateFlow<String?> = _offeringUnpin.asStateFlow()

    /** One-shot refusals, as string resources; no replay, so one raised while away is dropped. */
    private val _notices = MutableSharedFlow<Int>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notices: SharedFlow<Int> = _notices.asSharedFlow()

    /** A tap on the banner, after it scrolled to the pin it shows: the next older pin is the one it shows now. */
    fun showNextPin() {
        val pins = pins.value
        val current = banner.value ?: return
        this.shown.value = pins.first().messageId to pins[current.position % pins.size].messageId
    }

    fun askDuration(messageId: String) {
        _choosingFor.value = messageId
    }

    fun dismissDuration() {
        _choosingFor.value = null
    }

    fun offerUnpin(messageId: String) {
        _offeringUnpin.value = messageId
    }

    fun dismissUnpin() {
        _offeringUnpin.value = null
    }

    /** Pins the message the sheet is about for [duration]. */
    fun pin(duration: PinDuration) {
        val messageId = _choosingFor.value ?: return
        dismissDuration()
        set(messageId, duration)
    }

    /** Takes the pin off the message the unpin sheet is about. */
    fun confirmUnpin() {
        val messageId = _offeringUnpin.value ?: return
        dismissUnpin()
        unpin(messageId)
    }

    fun unpin(messageId: String) = set(messageId, null)

    private fun set(messageId: String, duration: PinDuration?) {
        viewModelScope.launch {
            try {
                if (!setPin(messageId, duration)) _notices.tryEmit(R.string.pin_refused)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.e(TAG, "Pin failed: ${e.javaClass.simpleName}")
                _notices.tryEmit(R.string.pin_refused)
            }
        }
    }

    private companion object {
        const val TAG = "MessagePins"
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
