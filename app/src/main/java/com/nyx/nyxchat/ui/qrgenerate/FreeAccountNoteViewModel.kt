package com.nyx.nyxchat.ui.qrgenerate

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.pay.ObserveSubscriptionUseCase
import com.nyx.nyxchat.domain.pay.PlayStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Whether this account is known to be free, read from its own subscription state only: false until it is known. */
@HiltViewModel
class FreeAccountNoteViewModel @Inject constructor(
    observe: ObserveSubscriptionUseCase,
    store: PlayStore,
) : ViewModel() {
    val knownFree: StateFlow<Boolean> = observe().map { it.isKnownFree(store.sells) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
