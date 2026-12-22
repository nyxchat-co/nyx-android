package com.nyx.nyxchat.ui.whistles.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * Where a whistle stands, as a small pill on its list row.
 *
 * Renders nothing for `ACTIVE`: an ordinary whistle needs no label, and a chip on every row would
 * make the two that do matter invisible.
 *
 * Not tappable, so it carries no role and no click semantics — the row around it owns the tap.
 * Its text is the label a screen reader reads as part of the row.
 *
 * A group we left is CLOSED as well and wears the same chip, under its own word ([closedLabelRes]).
 * A connection the other person has not accepted is PENDING and says so under its own word
 * ([pendingLabelRes]).
 */
@Composable
fun WhistleStatusChip(
    status: ConversationStatus,
    modifier: Modifier = Modifier,
    @StringRes closedLabelRes: Int = R.string.whistles_status_closed,
    @StringRes pendingLabelRes: Int = R.string.whistles_status_pending,
) {
    val labelRes = when (status) {
        ConversationStatus.PENDING -> pendingLabelRes
        ConversationStatus.CLOSED -> closedLabelRes
        ConversationStatus.ACTIVE -> return
    }

    Box(
        modifier = modifier
            .background(
                color = NyxTheme.colors.content.copy(alpha = WhistleDefaults.STATUS_CHIP_ALPHA),
                shape = RoundedCornerShape(percent = 50),
            )
            .padding(
                horizontal = Dimensions.statusChipHorizontalPadding,
                vertical = Dimensions.statusChipVerticalPadding,
            ),
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            // Two lines, because "Waiting for the organisation" does not fit one on a narrow
            // row at a large font scale, and truncating it to "Waiting for the or..." loses the
            // only part that says who is being waited on.
            maxLines = STATUS_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val STATUS_MAX_LINES = 2
