package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.text
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.SystemLineText
import com.nyx.nyxchat.ui.chat.ViewOnceStage
import com.nyx.nyxchat.ui.chat.ViewOnceUi
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.DurationWidth
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.chatMessageBody

// The small marks and bodies of a message bubble: the timer, the edit, pin and delete marks, view-once
// and the failed state.

/** The timer icon and the message's lifetime in its narrow form ("5m", "1d"), before the time of a disappearing message. */
@Composable
internal fun TimedMark(secs: Int, tint: Color) {
    val locale = currentLocale()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing / 2),
    ) {
        NyxIcon(
            glyph = NyxIcons.Clock,
            contentDescription = stringResource(R.string.chat_message_timed_desc),
            tint = tint,
            modifier = Modifier.size(Dimensions.statusIconSize),
        )
        Text(
            text = SystemLineText.duration(locale, secs, DurationWidth.NARROW),
            style = MaterialTheme.typography.bodySmall,
            color = tint,
            maxLines = 1,
        )
    }
}

/** The "Edited" mark before the time of a message whose author changed its text. */
@Composable
internal fun EditedMark(tint: Color) {
    Text(
        text = stringResource(R.string.chat_message_edited),
        style = MaterialTheme.typography.bodySmall,
        color = tint,
    )
}

/** The pin before the time of a message that is pinned in the chat. */
@Composable
internal fun PinnedMark(tint: Color) {
    NyxIcon(
        glyph = NyxIcons.Pin,
        contentDescription = stringResource(R.string.pin_bubble_description),
        tint = tint,
        modifier = Modifier.size(Dimensions.statusIconSize),
    )
}

/**
 * What a view-once photo or video is in the list: a line saying what it is and, for a received one
 * that has not been opened, a tap that opens the viewer. The picture itself is never drawn here.
 * The time line [meta] stands at the end of the same line.
 */
@Composable
internal fun ViewOnceBubble(viewOnce: ViewOnceUi, onBubble: Color, onClick: () -> Unit, meta: @Composable () -> Unit) {
    val label = stringResource(
        when (viewOnce.stage) {
            ViewOnceStage.TO_OPEN -> R.string.view_once_to_open
            ViewOnceStage.OPENED -> R.string.view_once_opened
            ViewOnceStage.SENT -> R.string.view_once_sent
        },
    )
    Row(
        modifier = Modifier
            .then(
                if (viewOnce.stage == ViewOnceStage.TO_OPEN) {
                    Modifier.clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .sizeIn(minHeight = Dimensions.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        NyxIcon(
            glyph = if (viewOnce.stage == ViewOnceStage.OPENED) NyxIcons.Eye else NyxIcons.EyeOff,
            contentDescription = null,
            tint = onBubble,
            modifier = Modifier.size(Dimensions.iconSizeMedium),
        )
        Text(text = label, style = chatMessageBody(), color = onBubble, modifier = Modifier.weight(1f, fill = false))
        meta()
    }
}

@Composable
internal fun FailedStatusIcon(modifier: Modifier = Modifier) {
    NyxIcon(
        glyph = NyxIcons.AlertTriangle,
        contentDescription = stringResource(R.string.chat_message_status_failed),
        tint = NyxTheme.colors.errorText,
        modifier = modifier.size(Dimensions.statusIconSize),
    )
}

/**
 * The "tap to retry" line under a message that failed to send.
 *
 * A named control rather than a tap anywhere on the bubble: a resend hidden behind a long body of
 * text announces nothing, and a screen reader would have to guess that the message is even
 * actionable. Sized to the minimum touch target even though the label is small.
 */
@Composable
internal fun RetryAffordance(
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val retryLabel = stringResource(R.string.chat_message_retry)
    val retryAction = stringResource(R.string.chat_message_retry_action)

    Row(
        modifier = modifier
            .clickable(onClickLabel = retryAction, role = Role.Button, onClick = onRetryClick)
            .sizeIn(minWidth = Dimensions.minTouchTarget, minHeight = Dimensions.minTouchTarget)
            .padding(horizontal = Dimensions.spacingXSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        NyxIcon(
            glyph = NyxIcons.AlertTriangle,
            // The label beside it already names the action.
            contentDescription = null,
            tint = NyxTheme.colors.errorText,
            modifier = Modifier.size(Dimensions.statusIconSize),
        )

        Text(
            text = retryLabel,
            style = MaterialTheme.typography.bodySmall,
            color = NyxTheme.colors.errorText,
        )
    }
}
