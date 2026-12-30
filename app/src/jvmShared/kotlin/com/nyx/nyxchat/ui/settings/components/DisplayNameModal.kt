package com.nyx.nyxchat.ui.settings.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.AvatarGradient
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ConfirmationActions
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.settings.PictureDraft
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/** Sheet for your profile: the picture with what can be done to it, the name, Save and Cancel. Save writes both. */
@Composable
fun DisplayNameModal(
    currentName: String,
    draft: String,
    isSaving: Boolean,
    errorMessage: String?,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    avatarUrl: String?,
    picture: AvatarRef?,
    pictureDraft: PictureDraft?,
    onChangePicture: () -> Unit,
    onRemovePicture: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.settings_profile_section),
        onDismiss = onCancel,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        DisplayNameModalContent(
            currentName = currentName,
            draft = draft,
            isSaving = isSaving,
            errorMessage = errorMessage,
            onDraftChange = onDraftChange,
            onSave = onSave,
            onCancel = onCancel,
            avatarUrl = avatarUrl,
            picture = picture,
            pictureDraft = pictureDraft,
            onChangePicture = onChangePicture,
            onRemovePicture = onRemovePicture,
        )
    }
}

/** Whether the profile may be saved: a name within the limit, and either it or the picture differs from now. */
internal fun canSaveProfile(currentName: String, draft: String, pictureChanged: Boolean): Boolean {
    val name = draft.trim()
    return name.isNotEmpty() && name.length <= AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH && (pictureChanged || name != currentName)
}

@Composable
internal fun ColumnScope.DisplayNameModalContent(
    currentName: String,
    draft: String,
    isSaving: Boolean,
    errorMessage: String?,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    avatarUrl: String?,
    picture: AvatarRef?,
    pictureDraft: PictureDraft?,
    onChangePicture: () -> Unit,
    onRemovePicture: () -> Unit,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val tooLong = draft.trim().length > AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH
    val canSave = !isSaving && canSaveProfile(currentName, draft, pictureChanged = pictureDraft != null)
    val message = errorMessage ?: if (tooLong) stringResource(R.string.settings_profile_error_too_long) else null

    FloatingSheetActions(
        modifier = Modifier.weight(1f, fill = false),
        buttons = {
            // A window's panel has its buttons in a row
            if (LocalModalLook.current.isWindow) {
                ConfirmationActions(
                    confirm = stringResource(R.string.settings_profile_save),
                    onConfirm = onSave,
                    cancel = stringResource(R.string.settings_profile_cancel),
                    onCancel = onCancel,
                    confirmEnabled = canSave,
                )
            } else {
                GlassButton(
                    text = stringResource(R.string.settings_profile_save),
                    onClick = onSave,
                    enabled = canSave,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.settings_profile_cancel),
                    onClick = onCancel,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp)) {
            ProfilePicture(
                name = currentName,
                avatarUrl = avatarUrl,
                picture = picture,
                draft = pictureDraft,
                enabled = !isSaving,
                onChange = onChangePicture,
                onRemove = onRemovePicture,
            )
            Spacer(modifier = Modifier.height(Dimensions.sectionGap))
            NoPersonalizedLearning {
                GlassTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    label = stringResource(R.string.settings_profile_display_name_placeholder),
                    modifier = Modifier.liftedOverButton(),
                    enabled = !isSaving,
                    isError = message != null,
                    supportingText = message,
                    singleLine = true,
                    keyboardOptions = ComposerKeyboard.nameKeyboardOptions(),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            keyboardController?.hide()
                            if (canSave) onSave()
                        },
                    ),
                )
            }
        }
    }
}

/** The picture as Save would leave it: a tap picks another, and the button under one takes it away. */
@Composable
private fun ProfilePicture(
    name: String,
    avatarUrl: String?,
    picture: AvatarRef?,
    draft: PictureDraft?,
    enabled: Boolean,
    onChange: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        AvatarImage(
            name = name,
            seed = AvatarGradient.OWN_SEED,
            imageUrl = if (draft is PictureDraft.Chosen) draft.uri else avatarUrl.takeIf { draft == null },
            avatar = picture.takeIf { draft == null },
            size = Dimensions.avatarSizeLarge,
            contentDescription = stringResource(R.string.settings_profile_avatar_description),
            modifier = Modifier
                .clip(RoundedCornerShape(Dimensions.avatarCornerRadiusListItem))
                .clickable(enabled = enabled, onClickLabel = stringResource(R.string.settings_profile_change_picture), role = Role.Button, onClick = onChange),
        )
        if (if (draft == null) picture != null else draft is PictureDraft.Chosen) {
            FlatButton(
                text = stringResource(R.string.settings_profile_remove_picture),
                onClick = onRemove,
                size = ButtonSize.Small,
                enabled = enabled,
            )
        }
    }
}
