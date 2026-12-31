package com.nyx.nyxchat.ui.groupmembers.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.CheckBox
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * One selectable person in the group member picker: avatar, name, and a check indicator.
 *
 * The whole row is the toggle target, so the hit area is the full width and at least
 * [Dimensions.minTouchTarget] tall. Over a desktop window a picking row is smaller and its mark is a square.
 *
 * @param leading replaces the avatar, for a row whose picture is not a person's (the Note to self).
 * @param inviteFailed marks someone whose invite failed on the last attempt.
 * @param alreadyInvited marks someone who already has a pending invite for this group. The row
 *   stays labelled and selectable: confirming sends the same invite again.
 * @param avatar the picture of the person's chat, or null for the seeded gradient.
 * @param seed colours the avatar: the id of the person's chat, never the name.
 * @param alreadyInGroup marks a current member of this group. Inert the same way, labelled as
 *   already in the group; it wins over [alreadyInvited].
 * @param removedByCreator marks someone the group's creator removed, whom only the creator may
 *   invite back. Inert the same way, labelled with why; [alreadyInGroup] wins over it, and it
 *   wins over [alreadyInvited]: the row is selectable exactly when `isPickable` says so.
 * @param showsSelection false for a plain pick (the mention list): the row is a button with no
 *   check mark, and [onToggle] is its click.
 */
@Composable
fun SelectableMemberRow(
    name: String,
    seed: String,
    isSelected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    avatarUrl: String? = null,
    avatar: AvatarRef? = null,
    leading: (@Composable () -> Unit)? = null,
    inviteFailed: Boolean = false,
    alreadyInvited: Boolean = false,
    alreadyInGroup: Boolean = false,
    removedByCreator: Boolean = false,
    showsSelection: Boolean = true,
) {
    val unavailableLabel = when {
        alreadyInGroup -> stringResource(R.string.group_members_picker_already_in_group)
        removedByCreator -> stringResource(R.string.group_members_picker_removed_by_creator)
        alreadyInvited -> stringResource(R.string.group_members_picker_already_invited)
        else -> null
    }
    val selectable = !alreadyInGroup && !removedByCreator
    val selectionLabel = if (isSelected) {
        stringResource(R.string.group_members_picker_deselect, name)
    } else {
        stringResource(R.string.group_members_picker_select, name)
    }
    val selectionState = when {
        unavailableLabel != null && !selectable -> unavailableLabel
        isSelected -> stringResource(R.string.content_desc_member_selected)
        else -> stringResource(R.string.content_desc_member_not_selected)
    }

    // A row of a window's panel; the plain picks above the composer stay as they are
    val inWindow = showsSelection && LocalModalLook.current.isWindow

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimensions.minTouchTarget)
            // Before the click, so that the highlight under the pointer is rounded
            .then(if (inWindow) Modifier.clip(RoundedCornerShape(12.dp)) else Modifier)
            .then(
                if (showsSelection) {
                    Modifier
                        .toggleable(
                            value = isSelected,
                            enabled = selectable,
                            role = Role.Checkbox,
                            onValueChange = { onToggle() },
                        )
                        // Applied after `toggleable` so it relabels the action toggleable installed:
                        // a null action keeps that action and swaps only the spoken label.
                        .semantics {
                            stateDescription = selectionState
                            onClick(label = selectionLabel, action = null)
                        }
                } else {
                    Modifier.clickable(role = Role.Button, onClick = onToggle)
                },
            )
            .background(
                color = if (isSelected && !inWindow) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                } else {
                    Color.Transparent
                },
                shape = RoundedCornerShape(Dimensions.cornerRadiusXLarge),
            )
            .padding(
                horizontal = if (inWindow) 8.dp else Dimensions.contentPaddingHorizontal,
                vertical = if (inWindow) 8.dp else Dimensions.listItemVerticalPadding,
            ),
        horizontalArrangement = Arrangement.spacedBy(if (inWindow) 12.dp else Dimensions.listItemSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
        } else {
            AvatarImage(
                name = name,
                seed = seed,
                imageUrl = avatarUrl,
                avatar = avatar,
                size = if (inWindow) WindowPickAvatarSize else Dimensions.avatarSizeListItem,
                cornerRadius = if (inWindow) WindowPickAvatarCorner else Dimensions.avatarCornerRadiusListItem,
                // The row already announces the person's name.
                contentDescription = null,
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selectable) 1f else 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            when {
                unavailableLabel != null -> Text(
                    text = unavailableLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    // Two lines: the creator-only explanation runs long in some languages
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                inviteFailed -> Text(
                    text = stringResource(R.string.group_members_picker_invite_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = NyxTheme.colors.errorText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (selectable && showsSelection) {
            if (inWindow) CheckBox(isSelected) else SelectionMark(selected = isSelected)
        }
    }
}

internal val WindowPickAvatarSize = 36.dp
internal val WindowPickAvatarCorner = 11.dp
