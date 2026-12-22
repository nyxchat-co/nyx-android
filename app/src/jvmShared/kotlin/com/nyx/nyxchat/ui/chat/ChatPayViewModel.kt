package com.nyx.nyxchat.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.pay.ObserveNeedsSubscriptionUseCase
import com.nyx.nyxchat.domain.pay.PayDevices
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PaywallRequests
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The peers a chat cannot write to yet, for the notice that stands where a failed bubble would. */
@HiltViewModel
class ChatPayViewModel @Inject constructor(observe: ObserveNeedsSubscriptionUseCase, private val paywall: PaywallRequests, private val devices: PayDevices) : ViewModel() {
    val needsSubscription: StateFlow<Set<String>> = observe()

    /** A tap on the notice: "One of you needs a subscription", or on a linked device, which has no purchase of its own, the account's. */
    fun openPaywall() {
        viewModelScope.launch { unlessLocked(Unit) { paywall.open(if (devices.isMain()) PaywallReason.FIRST_CONTACT else PaywallReason.LINKED) } }
    }
}
