package com.nyx.nyxchat.ui.chat

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.domain.chat.usecase.ObserveDoubleTapUseCase
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** The double tap setting, as the chat screen reads it. */
@HiltViewModel
class DoubleTapViewModel @Inject constructor(observeDoubleTap: ObserveDoubleTapUseCase) : ViewModel() {
    val choice: StateFlow<DoubleTapChoice> = observeDoubleTap()
}
