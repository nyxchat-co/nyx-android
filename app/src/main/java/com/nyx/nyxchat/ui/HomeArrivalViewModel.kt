package com.nyx.nyxchat.ui

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.pay.PaywallGate
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * What Home asks of the person when it shows, one thing at a time: the subscription offer, for an account setup could not
 * show it to, and the notification permission once no offer stands over Home.
 */
@HiltViewModel
class HomeArrivalViewModel @Inject constructor(
    private val gate: PaywallGate,
    private val authState: AuthenticationStateManager,
) : ViewModel() {
    /** Run by Home while it shows: leaving it ends the wait for Play, so nothing opens over another screen. */
    suspend fun onShown() {
        val offered = unlessLocked(true) { gate.offerOnArrival() }
        if (!offered) authState.onHomeShown()
    }
}
