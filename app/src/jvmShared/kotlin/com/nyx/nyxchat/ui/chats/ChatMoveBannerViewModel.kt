package com.nyx.nyxchat.ui.chats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.rebind.RebindProgress
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.usecase.GetRebindProgressUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * How far the move of the existing chats to mailboxes has got, for the strip above the chat list:
 * null until a level is chosen, and once every chat has moved, in either direction. The move onto mailboxes is spread over days on
 * purpose (`docs/protocols/mailboxes.md`), so the list says so instead of leaving it to the settings.
 */
@HiltViewModel
class ChatMoveBannerViewModel @Inject constructor(
    private val getRebindProgress: GetRebindProgressUseCase,
    private val mode: MaxAnonymityMode,
) : ViewModel() {

    val progress: StateFlow<RebindProgress?> = flow {
        while (true) {
            emit(read())
            delay(READ_EVERY_MS)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), null)

    private suspend fun read(): RebindProgress? {
        if (!mode.isLevelChosen) return null
        return try {
            getRebindProgress().takeIf { it.total > 0 && it.moved < it.total }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private companion object {
        /** As often as the move itself looks for answers. */
        const val READ_EVERY_MS = 15_000L
        const val STOP_AFTER_MS = 5_000L
    }
}
