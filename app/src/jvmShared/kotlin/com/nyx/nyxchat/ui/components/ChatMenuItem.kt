package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * Menu item for chat menu modal.
 */
@Composable
fun ChatMenuItem(
    action: ChatMenuAction,
    icon: NyxGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ChatMenuItem(
        label = stringResource(getActionStringRes(action)),
        icon = icon,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * The same row, addressed by its label rather than by a [ChatMenuAction].
 *
 * Menu entries that exist for one conversation type only — closing a whistle — have no place in
 * the shared action enum, which lives in `domain/` and is the vocabulary every conversation
 * speaks. This overload lets the modal render them without widening that enum.
 *
 * The 48.dp target comes out of the numbers exactly: a 24.dp glyph with 12.dp above and
 * below, so no minimum has to be forced on top.
 */
@Composable
fun ChatMenuItem(
    label: String,
    icon: NyxGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(
            glyph = icon,
            // The label beside it already names the action.
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = NyxTheme.colors.content.copy(alpha = if (enabled) 1f else DISABLED_ALPHA),
        )

        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight)) {
            Text(
                text = label,
                fontFamily = Inter,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.content.copy(alpha = if (enabled) 1f else DISABLED_ALPHA),
            )
            if (supporting != null) {
                Text(
                    text = supporting,
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = NyxTheme.colors.content.copy(alpha = SUPPORTING_ALPHA),
                )
            }
        }
        if (selected) {
            Spacer(modifier = Modifier.weight(1f))
            NyxIcon(glyph = NyxIcons.Check, contentDescription = null, modifier = Modifier.size(24.dp), tint = NyxTheme.colors.content)
        }
    }
}

private const val SUPPORTING_ALPHA = 0.75f
private const val DISABLED_ALPHA = 0.4f

/**
 * Get string resource for chat menu action
 */
private fun getActionStringRes(action: ChatMenuAction): Int = when (action) {
    ChatMenuAction.CHAT -> R.string.chat_menu_action_chat
    ChatMenuAction.MUTE -> R.string.chat_menu_action_mute
    ChatMenuAction.UNMUTE -> R.string.chat_menu_action_unmute
    ChatMenuAction.DELETE -> R.string.chat_menu_action_delete
    ChatMenuAction.SEARCH -> R.string.chat_menu_action_search
}
