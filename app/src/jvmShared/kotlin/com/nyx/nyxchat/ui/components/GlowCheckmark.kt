package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.NyxTheme

/** The white disc of the checkmark. */
internal val GlowCheckmarkDiscSize = 16.dp

/** What the frame adds to the disc's diameter. */
internal val GlowCheckmarkFrameSize = 8.dp

/**
 * Reusable checkmark component with a frosted glass ring
 * Styled to match GlassButton aesthetics but scaled for small checkmarks
 *
 * @param contentDescription defaults to `null` because every caller so far draws this inside a
 * row that already carries `Role.RadioButton` plus a `stateDescription` — labelling the glyph too
 * would make the screen reader say "Selected" twice. Pass a label only for a checkmark that
 * stands on its own.
 */
@Composable
fun GlowCheckmark(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    icon: NyxGlyph = NyxIcons.Check,
    iconSize: Dp = 11.dp,
    containerSize: Dp = GlowCheckmarkDiscSize,
) {
    Box(
        modifier = modifier
            // The ring of GlassButton, so the mark reads as one of the app's buttons on any background
            .glassRing(RoundedCornerShape(50.dp))
            .size(containerSize + GlowCheckmarkFrameSize), // Account for padding like GlassButton
    ) {
        // Inner white button container
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(containerSize)
                .background(
                    NyxTheme.colors.content,
                    RoundedCornerShape(50.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            NyxIcon(
                glyph = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(iconSize),
                tint = NyxTheme.colors.onContent, // The checkmark on the filled pill
            )
        }
    }
}
