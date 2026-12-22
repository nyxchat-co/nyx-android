package com.nyx.nyxchat.ui.chats.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * Chooser shown by the new-conversation FAB of the Chats tab and of the Whistles tab, the same
 * four choices on both: start a one-to-one chat, start a group, start a whistle, or open the note
 * to self.
 */
@Composable
fun NewChatChooserSheet(
    onDismiss: () -> Unit,
    onNewChatClick: () -> Unit,
    onNewGroupClick: () -> Unit,
    onNewWhistleClick: () -> Unit,
    onNoteToSelfClick: () -> Unit,
    modifier: Modifier = Modifier,
    capabilities: PlatformCapabilities = PlatformCapabilities,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.new_chat_chooser_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        NewChatChooserContent(
            onNewChatClick = onNewChatClick,
            onNewGroupClick = onNewGroupClick,
            onNewWhistleClick = onNewWhistleClick,
            onNoteToSelfClick = onNoteToSelfClick,
            capabilities = capabilities,
        )
    }
}

/** The options, without the sheet chrome — the previewable half of [NewChatChooserSheet]. */
@Composable
fun NewChatChooserContent(
    onNewChatClick: () -> Unit,
    onNewGroupClick: () -> Unit,
    onNewWhistleClick: () -> Unit,
    onNoteToSelfClick: () -> Unit,
    modifier: Modifier = Modifier,
    capabilities: PlatformCapabilities = PlatformCapabilities,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (capabilities.canAddContacts) {
            ChooserRow(
                icon = NyxIcons.MessageCircle,
                title = stringResource(R.string.new_chat_chooser_direct_title),
                subtitle = stringResource(R.string.new_chat_chooser_direct_subtitle),
                onClick = onNewChatClick,
            )
        }

        ChooserRow(
            icon = NyxIcons.Users,
            title = stringResource(R.string.group_new_group),
            subtitle = stringResource(R.string.new_chat_chooser_group_subtitle),
            onClick = onNewGroupClick,
        )

        if (capabilities.canStartWhistles) {
            ChooserRow(
                // The glyph of the Whistles tab in the bottom bar
                icon = NyxIcons.BellSchool,
                title = stringResource(R.string.new_chat_chooser_whistle_title),
                subtitle = stringResource(R.string.new_chat_chooser_whistle_subtitle),
                onClick = onNewWhistleClick,
            )
        }

        ChooserRow(
            icon = NyxIcons.Bookmark,
            title = stringResource(R.string.note_to_self_title),
            subtitle = stringResource(R.string.new_chat_chooser_note_subtitle),
            onClick = onNoteToSelfClick,
        )
    }
}

/**
 * One option in the chooser: icon, title, and a line explaining what it does.
 */
@Composable
private fun ChooserRow(
    icon: NyxGlyph,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimensions.minTouchTarget)
            .clickable(onClickLabel = title, onClick = onClick)
            .semantics { role = Role.Button }
            .padding(
                horizontal = Dimensions.contentPaddingHorizontal,
                vertical = Dimensions.listItemVerticalPadding,
            ),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(
            glyph = icon,
            // The title next to it already names the action for a screen reader.
            contentDescription = null,
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            tint = MaterialTheme.colorScheme.onSurface,
        )

        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
        }
    }
}
