package com.nyx.nyxchat.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.ui.components.InfoModal

/**
 * The desktop is always a linked device, so it never sells: a request for the paywall says that the subscription is the account's,
 * and held by the main device.
 */
@Composable
fun PaywallNotice(requests: PaywallRequests) {
    val reason by requests.pending.collectAsState()
    val pending = reason ?: return
    InfoModal(
        isVisible = true,
        title = stringResource(R.string.paywall_title),
        message = stringResource(R.string.paywall_reason_linked),
        primaryButtonText = stringResource(R.string.verify_link_ok),
        onPrimaryClick = { requests.taken(pending) },
        onDismiss = { requests.taken(pending) },
    )
}
