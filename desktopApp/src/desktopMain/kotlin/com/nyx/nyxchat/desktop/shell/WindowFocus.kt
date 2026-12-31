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

    /** How many times the window came to the front. */
    @Volatile
    var arrivals: Int = 0
        private set

    var active: Boolean
        get() = state.value
        set(value) {
            if (value && !state.value) arrivals++
            state.value = value
        }
}
