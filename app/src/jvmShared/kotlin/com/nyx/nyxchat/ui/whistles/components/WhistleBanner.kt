package com.nyx.nyxchat.ui.whistles.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * A thin full-width strip explaining the state of the screen or the conversation beneath it.
 *
 * Same 36.dp minimum height as `NoInternetBanner` and `ErrorBanner`, so the three read as one
 * family. The strip grows past that when a long message wraps, rather than clipping it.
 *
 * Accessibility: a banner appears without the user touching anything, so nothing would otherwise
 * announce it. `LiveRegionMode.Polite` waits for the current utterance to finish, and
 * `mergeDescendants` makes the message and its action land as one announcement.
 *
 * @param action optional trailing control, typically a retry. Give it its own click semantics —
 *   the banner itself is not tappable.
 */
@Composable
fun WhistleBanner(
    message: String,
    modifier: Modifier = Modifier,
    action: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.NEUTRAL_BANNER_ALPHA))
            .defaultMinSize(minHeight = Dimensions.bannerMinHeight)
            .padding(
                horizontal = Dimensions.bannerHorizontalPadding,
                vertical = Dimensions.spacingSmall,
            )
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            modifier = Modifier.weight(1f),
        )

        action?.invoke(this)
    }
}

/**
 * Trailing action inside a [WhistleBanner]: a bare label, since the strip is already only 36.dp
 * tall and a filled button would double that.
 *
 * The 48.dp target is met by the tappable area, which absorbs the strip's own padding.
 */
@Composable
fun WhistleBannerAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        // clickable first so the ripple and the touch area cover the padded minimum, not just
        // the glyphs.
        modifier = modifier
            .clickable(
                onClickLabel = label,
                role = Role.Button,
                onClick = onClick,
            )
            .defaultMinSize(minHeight = Dimensions.minTouchTarget)
            .padding(horizontal = Dimensions.spacingSmall),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}
