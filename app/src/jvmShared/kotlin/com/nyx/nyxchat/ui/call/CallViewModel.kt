package com.nyx.nyxchat.ui.call

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PaywallRequests
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The call screen's door to the call layer: events in, state and the contact's name out. */
@HiltViewModel
class CallViewModel @Inject constructor(
    private val controller: dagger.Lazy<CallController>,
    private val paywall: PaywallRequests,
) : ViewModel() {
    val state get() = controller.get().state
    val controls get() = controller.get().controls

    private val mutableAnsweredSecond = MutableStateFlow<CallId?>(null)

    /** The second caller whose Answer was tapped, until it is asked through. */
    val answeredSecond: StateFlow<CallId?> = mutableAnsweredSecond.asStateFlow()

    /** The PIN pad is up, for the ring or for the second caller. */
    val showsPinPad: Flow<Boolean> get() = combine(state, answeredSecond) { state, answered -> state.showsPinPad || state.asksPinForSecond(answered) }

    private val mutableName = MutableStateFlow<String?>(null)
    val name: StateFlow<String?> = mutableName.asStateFlow()

    private val mutableAvatar = MutableStateFlow<AvatarRef?>(null)
    val avatar: StateFlow<AvatarRef?> = mutableAvatar.asStateFlow()

    private var namedFor: String? = null

    fun setAnsweredSecond(callId: CallId?) {
        mutableAnsweredSecond.value = callId
    }

    fun askPaywall() = paywall.open(PaywallReason.CALL)

    fun onScreenVisible(visible: Boolean) = controller.get().onScreenVisible(visible)

    /** Looks the contact up once per conversation, and only for a named presentation. */
    fun nameFor(conversationId: String?) {
        if (conversationId == null) {
            namedFor = null
            mutableName.value = null
            mutableAvatar.value = null
            return
        }
        if (namedFor == conversationId) return
        namedFor = conversationId
        viewModelScope.launch {
            mutableName.value = unlessLocked(null) { controller.get().peerName(conversationId) }
            mutableAvatar.value = unlessLocked(null) { controller.get().peerAvatar(conversationId) }
        }
    }

    fun send(event: CallEvent) {
        viewModelScope.launch { controller.get().handle(event) }
    }

    fun accept(media: CallMedia, warned: Boolean = false, callId: CallId? = null) = send(CallEvent.Accept(media, warned, callId))

    val video get() = controller.get().video

    fun setCamera(on: Boolean) = send(CallEvent.SetVideo(on))

    fun setScreenShare(sourceId: String?) = send(CallEvent.SetScreenShare(sourceId))

    fun setMuted(muted: Boolean) = controller.get().setMuted(muted)

    fun setRoute(route: CallRoute) = controller.get().setRoute(route)
}

/** The second caller, [answered] on a locked phone: the PIN comes before the answer, as it does for a ring. */
internal fun CallState.asksPinForSecond(answered: CallId?): Boolean = secondCaller?.let { it.callId == answered && it.presentation == CallPresentation.GENERIC } == true
