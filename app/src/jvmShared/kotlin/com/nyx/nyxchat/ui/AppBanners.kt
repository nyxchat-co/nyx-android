package com.nyx.nyxchat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.ui.components.ConnectionStrip

/** The connection strip at the top of the app. */
@Composable
fun AppBanners(viewModel: AppBannersViewModel = hiltViewModel()) {
    val connectionIndicator by viewModel.connectionIndicator.collectAsStateWithLifecycle()
    if (connectionIndicator != ConnectionIndicator.HIDDEN) {
        ConnectionStrip(connectionIndicator, onOpenTorSettings = viewModel::openTorSettings)
    }
}
