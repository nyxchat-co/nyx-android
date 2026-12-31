package com.nyx.nyxchat.ui.chats

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Where the messages of a linked device are, for the strip above the chat list. */
@HiltViewModel
class HistoryBannerViewModel @Inject constructor(
    owed: OwedHistory,
) : ViewModel() {
    val state: StateFlow<HistoryState?> = owed.state
}

/** Over the chats of a linked device until the messages of the main device are here; [waiting] says when they come. */
@Composable
fun HistoryBanner(viewModel: HistoryBannerViewModel, waiting: Int) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    when (state) {
        HistoryState.RECEIVING -> WhistleBanner(message = stringResource(R.string.linked_history_receiving))
        HistoryState.TRYING, HistoryState.WAITING -> WhistleBanner(message = stringResource(waiting))
        HistoryState.SETTLED, null -> Unit
    }
}
