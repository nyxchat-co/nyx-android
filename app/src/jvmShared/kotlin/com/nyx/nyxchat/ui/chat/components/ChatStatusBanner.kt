package com.nyx.nyxchat.ui.chat.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.model.PendingConnectionState
import com.nyx.nyxchat.domain.whistle.model.WhistleNotice
import com.nyx.nyxchat.ui.platform.formatTimeOfDay
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction
import com.nyx.nyxchat.utils.rememberPlatformContext

/**
 * What the chat says under its header about a conversation that takes no new messages, or none
 * yet: a whistle still waiting for the organisation, a closed whistle, a group we left or were
 * removed from, a connection the other person has not accepted ([pendingConnection]), waiting
 * or expired, or a chat this linked device cannot write in yet ([chatSetup]). A whistle whose message waits says why ([whistleNotice]): Tor is not ready, or the
 * newsroom is busy and will be asked again at a time. Nothing otherwise.
 *
 * It sits above the messages because it explains the composer below: a pending whistle's and a
 * waiting connection's is disabled, and a closed whistle and a group we left have none at all, so
 * this is the only thing saying why. A group we left reads like a closed whistle, in the quiet neutral tone, and so does a
 * group whose creator removed us, which says that rather than that we left (`docs/protocols/groups.md`,
 * E4.1b).
 */
@Composable
fun ChatStatusBanner(
    isWhistlePending: Boolean,
    isWhistleClosed: Boolean,
    isGroupLeft: Boolean,
    modifier: Modifier = Modifier,
    isGroupRemoved: Boolean = false,
    pendingConnection: PendingConnectionState? = null,
    whistleNotice: WhistleNotice? = null,
    chatSetup: ChatSetup? = null,
    chatSetupOffered: Boolean = false,
    onOpenTorSettings: (() -> Unit)? = null,
) {
    when {
        pendingConnection == PendingConnectionState.WAITING -> WhistleBanner(
            message = stringResource(R.string.connection_waiting_banner),
            modifier = modifier,
        )
        pendingConnection == PendingConnectionState.EXPIRED -> WhistleBanner(
            message = stringResource(R.string.connection_expired_banner),
            modifier = modifier,
        )
        // A busy newsroom or a Tor that is not ready explains why nothing has gone yet, so it
        // comes before the plain "waiting for the organisation" text
        whistleNotice is WhistleNotice.Busy -> WhistleBanner(
            message = stringResource(R.string.whistles_busy_banner, formatTimeOfDay(rememberPlatformContext(), whistleNotice.retryAtMs)),
            modifier = modifier,
        )
        whistleNotice is WhistleNotice.WaitingForTor && !isWhistleClosed -> WhistleBanner(
            message = stringResource(R.string.whistles_waiting_for_tor_banner),
            modifier = modifier,
            // Only a wait that has gone on for minutes offers a way out, and only where it can open
            action = if (whistleNotice.stalled && onOpenTorSettings != null) {
                { WhistleBannerAction(label = stringResource(R.string.tor_banner_action), onClick = onOpenTorSettings) }
            } else {
                null
            },
        )
        isWhistlePending -> WhistleBanner(
            message = stringResource(R.string.whistles_pending_banner),
            modifier = modifier,
        )
        isWhistleClosed -> WhistleBanner(
            message = stringResource(R.string.whistles_closed_banner),
            modifier = modifier,
        )
        isGroupLeft -> WhistleBanner(
            message = stringResource(if (isGroupRemoved) R.string.group_removed_banner else R.string.group_left_banner),
            modifier = modifier,
        )
        chatSetup != null -> WhistleBanner(
            message = stringResource(chatSetup.lineWhere(chatSetupOffered)),
            modifier = modifier,
        )
    }
}

/** The line a chat that is not set up says to a share that cannot land in it. */
internal val ChatSetup.line: Int
    get() = lineWhere(offered = false)

/** The line in place of the composer; with [offered] a chat that nothing is being done for names the way to ask for it. */
internal fun ChatSetup.lineWhere(offered: Boolean): Int = when (this) {
    ChatSetup.NOT_SET_UP -> if (offered) R.string.linked_chat_use_here_line else R.string.linked_chat_not_set_up
    ChatSetup.BEING_SET_UP -> R.string.linked_chat_being_set_up
    ChatSetup.SETTING_UP -> R.string.linked_chat_setting_up
    ChatSetup.WAITING_FOR_MAIN -> R.string.linked_chat_finish_on_phone
}
