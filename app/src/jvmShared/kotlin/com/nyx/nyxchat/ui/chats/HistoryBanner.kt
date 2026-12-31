package com.nyx.nyxchat.ui.chats

import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Where the messages of a linked device are, for the strip above the chat list and the settings of the device. */
@HiltViewModel
class HistoryBannerViewModel @Inject constructor(
    private val owed: OwedHistory,
) : ViewModel() {
    val state: StateFlow<HistoryState?> = owed.state

    fun onTryNowClicked() = owed.tryNow()
}

/**
 * Over the chats of a linked device until the messages of the main device are here; [waiting] says when they come, and that a tap tries
 * now, [onTap] that they come only with one, [asking] that the main device has yet to answer it, and [noSpace] that they do not fit.
 */
@Composable
fun HistoryBanner(viewModel: HistoryBannerViewModel, waiting: Int, onTap: Int, asking: Int, noSpace: Int) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message = when (state) {
        HistoryState.RECEIVING -> R.string.linked_history_receiving
        HistoryState.TRYING, HistoryState.WAITING, HistoryState.UNREACHABLE, HistoryState.BLOCKED, HistoryState.FAILED -> waiting
        HistoryState.ON_TAP -> onTap
        HistoryState.ASKING -> asking
        HistoryState.NO_SPACE -> noSpace
        HistoryState.SETTLED, HistoryState.UNSURE, null -> return
    }
    val tries = state != HistoryState.RECEIVING && state != HistoryState.ASKING
    WhistleBanner(
        message = stringResource(message),
        modifier = if (tries) Modifier.clickable(role = Role.Button, onClick = viewModel::onTryNowClicked) else Modifier,
    )
}
