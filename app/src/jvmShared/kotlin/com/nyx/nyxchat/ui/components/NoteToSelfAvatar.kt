package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The tile of the note-to-self conversation, where another conversation shows a person's or a
 * group's avatar: the placeholder tile of a direct chat with no avatar, holding a bookmark.
 *
 * The title next to it names the conversation, so the icon carries no spoken label.
 */
@Composable
fun NoteToSelfAvatar(
    size: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
) {
    GlassAvatarFrame(size = size, cornerRadius = cornerRadius, modifier = modifier) {
        NyxIcon(
            glyph = NyxIcons.Bookmark,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            tint = NyxTheme.colors.onContent,
        )
    }
}
