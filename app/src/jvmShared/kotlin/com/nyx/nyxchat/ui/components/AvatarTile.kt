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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.NyxTheme

private val HairlineWidth = 0.5.dp

/**
 * The tile every avatar and logo sits in: a `content` coloured tile that [content] fills edge to
 * edge. Initials and icons take `onContent`. [size] is the outer edge. With [photo] set, a hairline
 * runs inside the edge, over the picture; initials and icons get none.
 */
@Composable
fun AvatarTile(
    size: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    photo: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(NyxTheme.colors.content),
        contentAlignment = Alignment.Center,
    ) {
        content()
        if (photo) {
            // Drawn after the content so a picture cannot cover it
            Box(Modifier.fillMaxSize().border(HairlineWidth, NyxTheme.colors.photoHairline, shape))
        }
    }
}
