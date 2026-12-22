package com.nyx.nyxchat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.ui.components.ConnectionStrip
import com.nyx.nyxchat.ui.components.ErrorBanner
import com.nyx.nyxchat.ui.error.resolve

/** The strip at the top of the app: an error when there is one, else the connection strip. */
@Composable
fun AppBanners(viewModel: AppBannersViewModel = hiltViewModel()) {
    val connectionIndicator by viewModel.connectionIndicator.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val errorAction by viewModel.errorAction.collectAsStateWithLifecycle()
    val bannerMessage = errorMessage
    if (bannerMessage != null) {
        val action = errorAction
        ErrorBanner(
            message = bannerMessage.resolve(),
            actionLabel = action?.let { it.label ?: stringResource(R.string.error_action_retry) },
            onAction = action?.let { { viewModel.onErrorActionClicked() } },
        )
    } else if (connectionIndicator != ConnectionIndicator.HIDDEN) {
        ConnectionStrip(connectionIndicator, onOpenTorSettings = viewModel::openTorSettings)
    }
}
