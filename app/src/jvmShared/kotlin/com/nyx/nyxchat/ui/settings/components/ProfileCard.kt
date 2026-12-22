package com.nyx.nyxchat.ui.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * Avatar plus display name, with the name editable in place.
 *
 * Stateless: the draft, the editing flag and the error all arrive as inputs and every change
 * leaves through a callback, so the ViewModel can mirror the draft into `SavedStateHandle` and
 * a preview can render every combination without a Hilt graph.
 *
 * The only local state is a [FocusRequester], which is pure view plumbing.
 */
@Composable
fun ProfileCard(
    displayName: String,
    avatarUrl: String?,
    avatar: AvatarRef?,
    isEditing: Boolean,
    draft: String,
    isSaving: Boolean,
    avatarContentDescription: String,
    displayNameLabel: String,
    placeholder: String,
    editActionLabel: String,
    saveActionLabel: String,
    cancelActionLabel: String,
    onEditClick: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    errorMessage: String? = null,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // Move focus into the field the moment editing opens, so the keyboard and the caret arrive
    // together rather than costing the user a second tap.
    LaunchedEffect(isEditing) {
        if (isEditing) focusRequester.requestFocus()
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = Dimensions.settingsRowHorizontalPadding,
                vertical = Dimensions.settingsRowVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarImage(
            // Seeded on the name so the generated initials and colour follow a rename.
            seed = displayName,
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

            if (isEditing) {
                NoPersonalizedLearning {
                    GlassTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        label = placeholder,
                        fieldModifier = Modifier.focusRequester(focusRequester),
                        enabled = !isSaving,
                        singleLine = true,
                        keyboardOptions = ComposerKeyboard.nameKeyboardOptions(),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                keyboardController?.hide()
                                onSave()
                            },
                        ),
                    )
                }
            } else {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            errorMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        // The two edit controls sit against the field: a gap there would only narrow it
        if (!isEditing || isSaving) Spacer(modifier = Modifier.width(Dimensions.spacingMedium))

        if (isSaving) {
            CircularProgressIndicator(
                modifier = Modifier.size(Dimensions.iconSizeMedium),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                strokeWidth = Dimensions.borderWidthMedium,
            )
        } else if (isEditing) {
            // One group at the end of the row, so the two sit side by side instead of a row gap
            // apart, and the field takes everything left over. IconButton is 48.dp by default, so
            // both controls already clear the touch target.
            Row {
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.semantics { role = Role.Button },
                ) {
                    NyxIcon(
                        glyph = NyxIcons.X,
                        contentDescription = cancelActionLabel,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                    )
                }
                IconButton(
                    onClick = onSave,
                    modifier = Modifier.semantics { role = Role.Button },
                ) {
                    NyxIcon(
                        glyph = NyxIcons.Check,
                        contentDescription = saveActionLabel,
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        } else {
            IconButton(
                onClick = onEditClick,
                modifier = Modifier.semantics { role = Role.Button },
            ) {
                NyxIcon(
                    glyph = NyxIcons.Pencil,
                    contentDescription = editActionLabel,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                )
            }
        }
    }
}
