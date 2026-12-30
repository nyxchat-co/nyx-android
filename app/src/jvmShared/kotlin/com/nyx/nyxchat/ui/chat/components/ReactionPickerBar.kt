package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The quick reactions of the message menu: the [slots] the person uses most, then a "+" that
 * opens the full picker, at the top of the selection panel while exactly one message is selected, and under the attachment viewer's picture.
 * The emoji we already hold is marked when it is one of them, and tapping it takes it back, as under the bubble.
 *
 * @param held the emoji we hold on the selected message, or null.
 * @param target the size of each choice.
 */
@Composable
internal fun ReactionPickerBar(
    slots: List<String>,
    held: String?,
    onPick: (String) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    target: Dp = Dimensions.minTouchTarget,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingXSmall),
    ) {
        slots.forEach { emoji ->
            val isHeld = emoji == held
            val label = stringResource(if (isHeld) R.string.message_react_remove else R.string.message_react_with, emoji)
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(target)
                        .background(if (isHeld) NyxTheme.colors.content.copy(alpha = HELD_ALPHA) else Color.Transparent, CircleShape)
                        .clickable(onClickLabel = label, role = Role.Button, onClick = { onPick(emoji) })
                        .semantics { selected = isHeld },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = emoji, fontSize = EMOJI_SIZE)
                }
            }
        }
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(target)
                    .clickable(onClickLabel = stringResource(R.string.chat_reaction_more), role = Role.Button, onClick = onMore),
                contentAlignment = Alignment.Center,
            ) {
                NyxIcon(
                    glyph = NyxIcons.Plus,
                    contentDescription = null,
                    tint = NyxTheme.colors.content,
                    modifier = Modifier.size(MORE_ICON_SIZE),
                )
            }
        }
    }
}

private val EMOJI_SIZE = 24.sp
private val MORE_ICON_SIZE = 24.dp
private const val HELD_ALPHA = 0.25f
