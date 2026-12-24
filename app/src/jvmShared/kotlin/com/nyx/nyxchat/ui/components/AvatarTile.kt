package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.NyxTheme

private val HairlineWidth = 0.5.dp

/**
 * The tile every avatar and logo sits in: a `content` coloured tile that [content] fills edge to
 * edge. Initials and icons take `onContent`. [size] is the outer edge. With [photo] set, a hairline
 * runs inside the edge, over the picture; initials and icons get none.
 *
 * With a [gradient] the tile is that gradient of the palette instead, and what [content] draws on
 * it takes `onAvatar`.
 */
@Composable
fun AvatarTile(
    size: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    photo: Boolean = false,
    gradient: AvatarGradient? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val fill = if (gradient == null) {
        Modifier.background(NyxTheme.colors.content)
    } else {
        val edge = with(LocalDensity.current) { size.toPx() }
        Modifier.background(gradient.brush(NyxTheme.colors.avatarPalette, Size(edge, edge)))
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .then(fill),
        contentAlignment = Alignment.Center,
    ) {
        content()
        if (photo) {
            // Drawn after the content so a picture cannot cover it
            Box(Modifier.fillMaxSize().border(HairlineWidth, NyxTheme.colors.photoHairline, shape))
        }
    }
}
