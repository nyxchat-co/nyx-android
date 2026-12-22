package com.nyx.nyxchat.domain.hidden

import com.nyx.nyxchat.domain.auth.AppLockCleanup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the hidden list is open right now. Process memory only: nothing about it is written
 * anywhere. It ends when the chat list is shown again, at the app lock and with the process.
 */
@Singleton
class HiddenReveal @Inject constructor() : AppLockCleanup {
    private val _revealed = MutableStateFlow(false)
    val revealed: StateFlow<Boolean> = _revealed.asStateFlow()

    /** The right code was typed and its row tapped: the hidden list may open. */
    fun reveal() {
        _revealed.value = true
    }

    /** The hidden list must close. */
    fun conceal() {
        _revealed.value = false
    }

    // Before any suspension: the lock does not wait for a cleanup
    override suspend fun onLocked() = conceal()
}
