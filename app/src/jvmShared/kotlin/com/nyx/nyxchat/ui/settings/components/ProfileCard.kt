package com.nyx.nyxchat.ui.settings.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.components.AvatarGradient
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * Avatar plus display name; tapping the row asks to rename, which the screen answers with a modal.
 *
 * Stateless: the name arrives as an input and the tap leaves through [onEditClick].
 */
@Composable
fun ProfileCard(
    displayName: String,
    avatarUrl: String?,
    avatar: AvatarRef?,
    avatarContentDescription: String,
    displayNameLabel: String,
    editActionLabel: String,
    onEditClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClickLabel = editActionLabel, role = Role.Button, onClick = onEditClick)
            .padding(
                horizontal = Dimensions.settingsRowHorizontalPadding,
                vertical = Dimensions.settingsRowVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarImage(
            name = displayName,
            seed = AvatarGradient.OWN_SEED,
            imageUrl = avatarUrl,
            avatar = avatar,
            size = Dimensions.settingsProfileAvatarSize,
            contentDescription = avatarContentDescription,
        )

        Spacer(modifier = Modifier.width(Dimensions.spacingMedium))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            Text(
                text = displayNameLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
            )
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(Dimensions.spacingMedium))

        NyxIcon(
            glyph = NyxIcons.Pencil,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
        )
    }
}
