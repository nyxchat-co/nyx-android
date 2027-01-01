package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.chat.GroupMemberUi
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.rememberImagePicker
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * Member list for a group chat, opened by tapping the chat header.
 *
 * Also the entry point for inviting more people, which is why "Add members" lives at the bottom
 * of the list rather than in the overflow menu. Without [onAddMembersClick] the row is left out:
 * nobody can be invited into a group we left.
 *
 * A member the group's creator can remove ([GroupMemberUi.canRemove]) carries a remove action,
 * which hands the member's group DID to [onRemoveMemberClick] (`docs/protocols/groups.md`, "Leaving and removal"). Nobody
 * else's list carries it. The same holds for the group name row, which edits the name in place and
 * hands the new one to [onRenameGroup]: only the creator's sheet is given it.
 *
 * With [hasNoAdmin] the sheet says that the group has none, and [onNewGroupWithSameMembersClick] offers a new group instead.
 */
@Composable
fun GroupMembersSheet(
    members: List<GroupMemberUi>,
    onDismiss: () -> Unit,
    onAddMembersClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onRemoveMemberClick: ((String) -> Unit)? = null,
    groupName: String = "",
    groupId: String = "",
    onRenameGroup: ((String) -> Unit)? = null,
    groupPicture: AvatarRef? = null,
    onGroupPictureChosen: ((String?) -> Unit)? = null,
    hasNoAdmin: Boolean = false,
    onNewGroupWithSameMembersClick: (() -> Unit)? = null,
    hazeState: HazeState? = null,
) {
    val pickPicture = rememberImagePicker { uri -> uri?.let { onGroupPictureChosen?.invoke(it) } }
    val isWindow = LocalModalLook.current.isWindow
    BottomSheetModal(
        title = stringResource(R.string.group_members_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        if (isWindow && groupName.isNotEmpty()) {
            Text(
                text = stringResource(R.string.desktop_group_subtitle, groupName, pluralStringResource(R.plurals.group_member_count, members.size, members.size)),
                style = MaterialTheme.typography.bodyMedium,
                color = NyxTheme.colors.contentSecondary,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 20.dp),
            )
        }
        GroupMembersSheetContent(
            // Gives up height before "Add members" does: that row is measured first
            modifier = Modifier.weight(1f, fill = false),
            members = members,
            // A window's panel has it as a button beside Done
            onAddMembersClick = onAddMembersClick.takeUnless { isWindow },
            onRemoveMemberClick = onRemoveMemberClick,
            groupName = groupName,
            groupId = groupId,
            onRenameGroup = onRenameGroup,
            groupPicture = groupPicture,
            onChangePicture = onGroupPictureChosen?.let { pickPicture },
            onRemovePicture = onGroupPictureChosen?.let { choose -> { choose(null) } },
            hasNoAdmin = hasNoAdmin,
            onNewGroupWithSameMembersClick = onNewGroupWithSameMembersClick,
        )
        if (isWindow) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 20.dp, end = 8.dp)) {
                onAddMembersClick?.let { FlatButton(text = stringResource(R.string.group_members_add), onClick = it, size = ButtonSize.Window) }
                Spacer(Modifier.weight(1f))
                GlassButton(text = stringResource(R.string.editor_done), onClick = onDismiss, size = ButtonSize.Window, icon = null)
            }
        }
    }
}

/**
 * The list and its footer action, without the sheet chrome — the previewable half.
 */
@Composable
fun GroupMembersSheetContent(
    members: List<GroupMemberUi>,
    onAddMembersClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onRemoveMemberClick: ((String) -> Unit)? = null,
    groupName: String = "",
    groupId: String = "",
    onRenameGroup: ((String) -> Unit)? = null,
    groupPicture: AvatarRef? = null,
    onChangePicture: (() -> Unit)? = null,
    onRemovePicture: (() -> Unit)? = null,
    hasNoAdmin: Boolean = false,
    onNewGroupWithSameMembersClick: (() -> Unit)? = null,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (hasNoAdmin) {
            Text(
                text = stringResource(R.string.group_no_admin),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
            )
        }
        onRenameGroup?.let { GroupNameRow(name = groupName, onRename = it) }
        onChangePicture?.let { GroupPictureRow(groupName = groupName, groupId = groupId, picture = groupPicture, onChange = it, onRemove = onRemovePicture) }

        if (members.isEmpty()) {
            Text(
                text = stringResource(R.string.group_members_sheet_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.padding(
                    horizontal = Dimensions.contentPaddingHorizontal,
                    vertical = Dimensions.listItemVerticalPadding,
                ),
            )
        } else {
            // Capped and scrollable: the sheet itself does not scroll, so a large group would
            // otherwise push the title and "Add members" past the edge of the screen.
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false).heightIn(max = Dimensions.sheetListMaxHeight),
            ) {
                items(
                    items = members,
                    key = { it.groupDid },
                ) { member ->
                    MemberRow(
                        member = member,
                        onRemoveClick = onRemoveMemberClick
                            ?.takeIf { member.canRemove }
                            ?.let { remove -> { remove(member.groupDid) } },
                    )
                }
            }
        }

        onAddMembersClick?.let { ActionRow(label = stringResource(R.string.group_members_add), onClick = it) }
        onNewGroupWithSameMembersClick?.let { ActionRow(label = stringResource(R.string.group_same_members), onClick = it) }
    }
}

/**
 * One member: avatar and name, and the remove action when [onRemoveClick] is given.
 */
@Composable
private fun MemberRow(
    member: GroupMemberUi,
    onRemoveClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val displayName = if (member.isSelf) {
        stringResource(R.string.chat_message_sender_you)
    } else {
        member.name
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimensions.minTouchTarget)
            .padding(
                horizontal = Dimensions.contentPaddingHorizontal,
                vertical = Dimensions.spacingSmall,
            ),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.listItemSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarImage(
            name = member.name.ifBlank { member.groupDid },
            seed = member.seed,
            avatar = member.picture,
            size = Dimensions.avatarSizeChatHeader,
            cornerRadius = Dimensions.cornerRadiusXLarge,
            // The name beside it is the accessible label for this row.
            contentDescription = null,
        )

        Text(
            text = displayName,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        onRemoveClick?.let { remove ->
            // IconButton keeps the 48dp touch target; the label names the member it removes
            IconButton(onClick = remove) {
                NyxIcon(
                    glyph = NyxIcons.UserMinus,
                    contentDescription = stringResource(R.string.group_remove_member_action, displayName),
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** The group's picture beside what the creator can do with it: set another, or take it away. */
@Composable
private fun GroupPictureRow(
    groupName: String,
    groupId: String,
    picture: AvatarRef?,
    onChange: () -> Unit,
    onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.group_edit_picture)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimensions.minTouchTarget)
            .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.listItemSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarImage(
            name = groupName,
            seed = groupId,
            avatar = picture,
            size = Dimensions.avatarSizeChatHeader,
            cornerRadius = Dimensions.cornerRadiusXLarge,
            contentDescription = null,
            modifier = Modifier.clickable(onClickLabel = label, onClick = onChange),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .clickable(onClickLabel = label, onClick = onChange)
                .semantics { role = Role.Button },
        )
        if (picture != null && onRemove != null) {
            val remove = stringResource(R.string.group_remove_picture)
            IconButton(onClick = onRemove) {
                NyxIcon(
                    glyph = NyxIcons.X,
                    contentDescription = remove,
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/**
 * The group's name under its label; a tap turns it into a field, and Done hands a name that is not
 * blank to [onRename].
 */
@Composable
private fun GroupNameRow(
    name: String,
    onRename: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.group_edit_name)
    var editing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf(name) }

    if (editing) {
        GlassTextField(
            value = draft,
            onValueChange = { draft = it },
            label = label,
            modifier = modifier.padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
            singleLine = true,
            keyboardOptions = ComposerKeyboard.nameKeyboardOptions(),
            keyboardActions = KeyboardActions(
                onDone = {
                    editing = false
                    if (draft.isNotBlank()) onRename(draft)
                },
            ),
        )
    } else {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = Dimensions.minTouchTarget)
                .clickable(onClickLabel = label) {
                    draft = name
                    editing = true
                }
                .semantics { role = Role.Button }
                .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A thing to do with the people of the group, under their list. */
@Composable
private fun ActionRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimensions.minTouchTarget)
            .clickable(onClickLabel = label, onClick = onClick)
            .semantics { role = Role.Button }
            .padding(
                horizontal = Dimensions.contentPaddingHorizontal,
                vertical = Dimensions.spacingSmall,
            ),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.listItemSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(
            glyph = NyxIcons.UserPlus,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            tint = MaterialTheme.colorScheme.onSurface,
        )

        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
