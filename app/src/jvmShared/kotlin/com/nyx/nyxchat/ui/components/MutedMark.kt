package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

@Composable
fun MutedMark(modifier: Modifier = Modifier, contentDescription: String? = stringResource(R.string.chat_muted_label)) {
    NyxIcon(
        glyph = NyxIcons.VolumeOff,
        contentDescription = contentDescription,
        modifier = modifier.size(Dimensions.statusIconSize),
        tint = NyxTheme.colors.contentSecondary,
    )
}
