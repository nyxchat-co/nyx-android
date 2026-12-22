package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BadgeCount
import com.nyx.nyxchat.ui.components.GlassStill
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The round glass button that takes a chat back to its newest message in one tap, shown once the
 * user has scrolled away from it. [unseenCount] messages that arrived meanwhile sit as a badge, its ring frosted like the
 * button, centred on the button's circle at its top-end point (top-start in RTL), as in other
 * messengers; none, no badge.
 *
 * Its glass blurs the enclosing [com.nyx.nyxchat.ui.components.GlassScene], so it must not be drawn
 * inside that scene's backdrop: Haze records the source's content, the button included, and the
 * glass would then blur a picture of itself, smearing the arrow and tracking the scale animation
 * a frame late. Place it beside the backdrop, not in it.
 *
 * The button is surrounded by [JumpToLatestHalo] of room on every side, so the badge is never
 * clipped and the button stays at the centre of this composable.
 */
@Composable
fun JumpToLatestButton(
    unseenCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.padding(JumpToLatestHalo)) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(BUTTON_SIZE)
                .glassFill(CircleShape),
        ) {
            NyxIcon(
                glyph = NyxIcons.ArrowNarrowDown,
                contentDescription = stringResource(R.string.chat_jump_to_latest),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(Dimensions.iconSizeMedium),
            )
        }
        if (unseenCount > 0) {
            BadgeCount(
                count = unseenCount,
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset(x = BADGE_OFFSET, y = -BADGE_OFFSET),
            )
        }
    }
}

private val BUTTON_SIZE = 44.dp

/** The badge centre's offset from the button centre on each axis: 22dp * cos(45deg). */
private val BADGE_OFFSET = 15.56.dp

/** Room around the button for the badge, which sticks out up to 12dp on the top and end sides. */
val JumpToLatestHalo = 12.dp

/**
 * [JumpToLatestButton] popping in from nothing about its own centre and out to nothing, with no
 * move to either side. The scale is one graphicsLayer around the whole button. Haze places a
 * child's blur from its layout bounds and ignores a parent's scale, so the blur is only on while
 * the button rests; during the pop the glass is painted on its opaque base, which scales with the arrow.
 */
@Composable
fun JumpToLatestOverlay(
    visible: Boolean,
    unseenCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = remember { Animatable(if (visible) 1f else 0f) }
    LaunchedEffect(visible) {
        progress.animateTo(if (visible) 1f else 0f, tween(POP_MILLIS))
    }
    if (progress.value == 0f && !visible) return
    val resting = visible && progress.value == 1f
    Box(
        modifier = modifier.graphicsLayer {
            scaleX = progress.value
            scaleY = progress.value
            alpha = progress.value
            transformOrigin = TransformOrigin.Center
        },
    ) {
        GlassStill(active = !resting) {
            JumpToLatestButton(unseenCount = unseenCount, onClick = onClick)
        }
    }
}

private const val POP_MILLIS = 220
