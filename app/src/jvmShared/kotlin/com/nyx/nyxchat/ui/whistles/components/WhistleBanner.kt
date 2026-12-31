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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/** Not null over a desktop window, with the room a strip leaves at its sides: the strip is then a centred line with small controls. */
internal val LocalWindowStripGutter = staticCompositionLocalOf<Dp?> { null }

private val WindowStripHeight = 38.dp
private val WindowControlHeight = 28.dp
private val WindowControlShape = RoundedCornerShape(9.dp)
private const val WINDOW_STRIP_ALPHA = 0.05f
private const val WINDOW_LINE_ALPHA = 0.1f
private const val WINDOW_CONTROL_ALPHA = 0.08f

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
    val window = LocalWindowStripGutter.current
    val ink = MaterialTheme.colorScheme.onBackground
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(ink.copy(alpha = if (window == null) WhistleDefaults.NEUTRAL_BANNER_ALPHA else WINDOW_STRIP_ALPHA))
            .then(if (window == null) Modifier else Modifier.lineUnder(ink.copy(alpha = WINDOW_LINE_ALPHA)))
            .defaultMinSize(minHeight = if (window == null) Dimensions.bannerMinHeight else WindowStripHeight)
            .padding(
                horizontal = window ?: Dimensions.bannerHorizontalPadding,
                vertical = if (window == null) Dimensions.spacingSmall else Dimensions.spacingXSmall,
            )
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium, if (window == null) Alignment.Start else Alignment.CenterHorizontally),
    ) {
        Text(
            text = message,
            style = stripText(),
            color = if (window == null) ink.copy(alpha = WhistleDefaults.SECONDARY_ALPHA) else ink,
            modifier = Modifier.weight(1f, fill = window == null),
        )

        action?.invoke(this)
    }
}

@Composable
private fun stripText() = MaterialTheme.typography.bodySmall.let { if (LocalWindowStripGutter.current == null) it else it.copy(fontSize = 13.sp) }

private fun Modifier.lineUnder(color: Color) = drawBehind {
    val width = 1.dp.toPx()
    drawLine(color, Offset(0f, size.height - width / 2), Offset(size.width, size.height - width / 2), width)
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
    val window = LocalWindowStripGutter.current != null
    val ink = MaterialTheme.colorScheme.onBackground
    Box(
        // clickable first so the ripple and the touch area cover the padded minimum, not just
        // the glyphs.
        modifier = modifier
            .then(if (window) Modifier.clip(WindowControlShape).background(ink.copy(alpha = WINDOW_CONTROL_ALPHA)) else Modifier)
            .clickable(
                onClickLabel = label,
                role = Role.Button,
                onClick = onClick,
            )
            .defaultMinSize(minHeight = if (window) WindowControlHeight else Dimensions.minTouchTarget)
            .padding(horizontal = if (window) 10.dp else Dimensions.spacingSmall),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = stripText().let { if (window) it.copy(fontWeight = FontWeight.Medium) else it },
            color = ink,
        )
    }
}

/** The cross that takes a [WhistleBanner] away. */
@Composable
fun WhistleBannerClose(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val icon = @Composable { size: Modifier ->
        NyxIcon(
            glyph = NyxIcons.X,
            contentDescription = stringResource(R.string.update_flexible_dismiss),
            tint = MaterialTheme.colorScheme.onBackground,
            modifier = size,
        )
    }
    if (LocalWindowStripGutter.current == null) {
        IconButton(onClick = onClick, modifier = modifier) { icon(Modifier) }
    } else {
        Box(
            modifier.size(WindowControlHeight).clip(WindowControlShape).clickable(role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { icon(Modifier.size(16.dp)) }
    }
}
