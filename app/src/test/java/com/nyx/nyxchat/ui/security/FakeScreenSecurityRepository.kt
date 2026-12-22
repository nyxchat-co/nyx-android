package com.nyx.nyxchat.ui.security

import com.nyx.nyxchat.domain.repository.ScreenSecurityRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class FakeScreenSecurityRepository(initial: Boolean = true) : ScreenSecurityRepository {
    private val state = MutableStateFlow(initial)
    override val enabled: StateFlow<Boolean> = state

    override fun setEnabled(enabled: Boolean) {
        state.value = enabled
    }
}
