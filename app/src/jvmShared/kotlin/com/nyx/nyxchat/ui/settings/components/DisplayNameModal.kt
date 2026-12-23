package com.nyx.nyxchat.ui.settings.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.theme.ButtonSize
import dev.chrisbanes.haze.HazeState

/** Sheet for renaming yourself: one full-width field, Save and Cancel. */
@Composable
fun DisplayNameModal(
    currentName: String,
    draft: String,
    isSaving: Boolean,
    errorMessage: String?,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.settings_profile_edit),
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
        )
    }
}

/** Whether [draft] may be saved over [currentName]: a name within the limit that differs from the one now. */
internal fun canSaveDisplayName(currentName: String, draft: String): Boolean {
    val name = draft.trim()
    return name.isNotEmpty() && name.length <= AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH && name != currentName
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
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val tooLong = draft.trim().length > AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH
    val canSave = !isSaving && canSaveDisplayName(currentName, draft)
    val message = errorMessage ?: if (tooLong) stringResource(R.string.settings_profile_error_too_long) else null

    FloatingSheetActions(
        modifier = Modifier.weight(1f, fill = false),
        buttons = {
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
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp)) {
            NoPersonalizedLearning {
                GlassTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    label = stringResource(R.string.settings_profile_display_name_placeholder),
                    modifier = Modifier.liftedOverButton(),
                    fieldModifier = Modifier.focusRequester(focusRequester),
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

    LaunchedEffect(Unit) { focusRequester.requestFocus() }
}
