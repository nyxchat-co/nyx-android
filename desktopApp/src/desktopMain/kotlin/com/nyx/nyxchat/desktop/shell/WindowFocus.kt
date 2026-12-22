package com.nyx.nyxchat.desktop.shell

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the Nyx window has the keyboard focus: the desktop's "in the foreground". */
@Singleton
class WindowFocus @Inject constructor() {
    private val state = MutableStateFlow(false)

    val changes: StateFlow<Boolean> = state.asStateFlow()

    var active: Boolean
        get() = state.value
        set(value) {
            state.value = value
        }
}
