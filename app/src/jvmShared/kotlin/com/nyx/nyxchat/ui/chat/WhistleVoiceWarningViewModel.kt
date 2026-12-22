package com.nyx.nyxchat.ui.chat

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.domain.attachment.WhistleVoiceWarningRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * The warning before the first voice note in any whistle thread: "Your voice can identify you".
 * It shows once, the first time the mic is pressed there, and is marked seen as it shows, so
 * leaving it by Back or the scrim does not bring it again.
 */
@HiltViewModel
class WhistleVoiceWarningViewModel @Inject constructor(
    private val repository: WhistleVoiceWarningRepository,
) : ViewModel() {
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    /** Whether the press may go on to record: false when it raised the warning instead. */
    fun onMicPressed(isWhistle: Boolean): Boolean {
        if (!isWhistle || repository.isSeen()) return true
        repository.markSeen()
        _visible.value = true
        return false
    }

    fun onDismissed() {
        _visible.value = false
    }
}
