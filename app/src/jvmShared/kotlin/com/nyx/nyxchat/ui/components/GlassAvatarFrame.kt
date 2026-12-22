package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.NyxTheme

/** Ring thickness of an avatar at least [LARGE_AVATAR] wide; smaller ones get the thin ring. */
private val RingWidth = 3.dp
private val ThinRingWidth = 2.dp
private val LARGE_AVATAR = 40.dp

/**
 * The tile every avatar and logo sits in: the [glassRing] of a glass button, then a `content`
 * coloured inner tile that [content] draws on. Initials and icons take `onContent`; a photo fills
 * the inner tile. [size] is the outer edge, so swapping a plain tile for this one moves nothing.
 */
@Composable
fun GlassAvatarFrame(
    size: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val ring = if (size >= LARGE_AVATAR) RingWidth else ThinRingWidth
    val inner = RoundedCornerShape((cornerRadius - ring).coerceAtLeast(0.dp))
    Box(
        modifier = modifier
            .size(size)
            .glassRing(RoundedCornerShape(cornerRadius))
            .padding(ring),
    ) {
        Box(
            modifier = Modifier
                .size(size - ring * 2)
                .clip(inner)
                .background(NyxTheme.colors.content),
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}
