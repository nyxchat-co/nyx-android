package com.nyx.nyxchat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.ui.components.ConnectionStrip
import com.nyx.nyxchat.ui.components.GlassStill
import com.nyx.nyxchat.ui.inapp.NoticeCard

/** The top of the app, over whatever screen is open: the connection strip and the notice of a Navia that could not open. */
@Composable
fun AppBanners(viewModel: AppBannersViewModel = hiltViewModel()) {
    val connectionIndicator by viewModel.connectionIndicator.collectAsStateWithLifecycle()
    if (connectionIndicator != ConnectionIndicator.HIDDEN) {
        ConnectionStrip(connectionIndicator, onOpenTorSettings = viewModel::openTorSettings)
    }
    val sessionFailure by viewModel.sessionFailure.collectAsStateWithLifecycle()
    // Above the screen and not over it: it stays until Navia opens, and the header under it is needed
    sessionFailure?.let { GlassStill { NoticeCard(it) } }
}
