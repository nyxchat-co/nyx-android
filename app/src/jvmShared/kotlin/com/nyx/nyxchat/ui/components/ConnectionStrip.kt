package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction

/**
 * The quiet strip at the top of the app while the mediator cannot be reached: "Waiting for
 * network…" when the system reports no network, "Connecting…" otherwise. Chats, search and the
 * media already on the phone work under it, and what was written meanwhile waits in the outbox,
 * so it says no more than that. While all chats go through Tor it says so, and once the wait for
 * Tor is long ([ConnectionIndicator.TOR_STALLED]) it offers the Tor settings through
 * [onOpenTorSettings]. [ConnectionIndicator.HIDDEN] shows nothing.
 */
@Composable
fun ConnectionStrip(indicator: ConnectionIndicator, onOpenTorSettings: () -> Unit, modifier: Modifier = Modifier) {
    val message = when (indicator) {
        ConnectionIndicator.HIDDEN -> return
        ConnectionIndicator.WAITING_FOR_NETWORK -> stringResource(R.string.connection_strip_waiting_for_network)
        ConnectionIndicator.CONNECTING -> stringResource(R.string.connection_strip_connecting)
        ConnectionIndicator.CONNECTING_THROUGH_TOR -> stringResource(R.string.main_tor_banner_connecting)
        ConnectionIndicator.TOR_BRIDGING -> stringResource(R.string.main_tor_banner_bridging)
        ConnectionIndicator.TOR_STALLED -> stringResource(R.string.main_tor_banner_stalled)
    }
    WhistleBanner(
        message = message,
        modifier = modifier,
        action = if (indicator == ConnectionIndicator.TOR_STALLED) {
            { WhistleBannerAction(label = stringResource(R.string.tor_for_all_banner_action), onClick = onOpenTorSettings) }
        } else {
            null
        },
    )
}
