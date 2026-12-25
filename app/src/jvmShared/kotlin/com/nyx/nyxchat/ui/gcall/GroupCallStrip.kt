package com.nyx.nyxchat.ui.gcall

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ComposerGlassShape
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The strip under a group chat's header while a call of the group is live: a tap joins it, or returns to it when this device is [inIt].
 * With no [onClick] it says that a tap on a call button is being answered: the rooms are still asked whether a call is on.
 */
@Composable
fun GroupCallStrip(inIt: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val join = stringResource(if (inIt) R.string.gcall_return else R.string.gcall_join)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingXSmall)
            .glassFill(ComposerGlassShape)
            .then(if (onClick == null) Modifier else Modifier.clickable(onClickLabel = join, role = Role.Button, onClick = onClick))
            .padding(horizontal = Dimensions.contentPaddingHorizontal)
            .sizeIn(minHeight = Dimensions.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        NyxIcon(glyph = NyxIcons.Users, contentDescription = null, modifier = Modifier.size(20.dp), tint = NyxTheme.colors.content)
        Text(
            text = stringResource(if (onClick == null) R.string.call_connecting else R.string.gcall_strip_title),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = NyxTheme.colors.content,
            modifier = Modifier.weight(1f),
        )
        if (onClick != null) Text(text = join, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = NyxTheme.colors.accent)
    }
}
